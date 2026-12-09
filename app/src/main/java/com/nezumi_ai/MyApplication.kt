package com.nezumi_ai

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.ActivityManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.work.Configuration
import androidx.work.WorkManager
import com.nezumi_ai.data.database.NezumiAiDatabase
import com.nezumi_ai.data.inference.CacheManager
import com.nezumi_ai.data.inference.ModelDownloadWorker
import com.nezumi_ai.data.inference.cloud.CloudModelSync
import com.nezumi_ai.data.inference.cloud.refreshAllForContext
import com.nezumi_ai.data.media.MessageMediaStore
import com.nezumi_ai.data.repository.PresetRepository
import com.nezumi_ai.speech.NeuralTtsManager
import com.nezumi_ai.utils.LocaleHelper
import com.nezumi_ai.utils.PreferencesHelper
import com.nezumi_ai.voicevox.VoicevoxManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/**
 * Custom Application class for manual WorkManager initialization
 * to reduce Binder thread load (Binder スレッド負荷軽減)
 */
class MyApplication : Application() {
    private val applicationScope = CoroutineScope(Dispatchers.Default)
    private lateinit var voicevoxManager: VoicevoxManager
    private val neuralTtsManagerInstance by lazy { NeuralTtsManager(this) }

    // i18n: Application の Context にもロケールを適用しておくと、
    // applicationContext 経由で getString() された場合も選択した言語で
    // リソースが引けるようになる。
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleHelper.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        // GGUF チャットテンプレートの全走査結果をプロセスをまたいで再利用する。
        com.nezumi_ai.utils.GgufMetadataReader.setPersistentCacheDir(
            java.io.File(cacheDir, "gguf-chat-template")
        )

        // 推論エンジンのプロセス分離 (dual-engine-process-isolation-plan) に伴い、
        // :gguf / :litert の各ワーカープロセスでも MyApplication.onCreate() が走る。
        // これらのプロセスで UI/ダウンロード/メディア掃除等の重い初期化を行うと
        // 余計なメモリを食う上、WorkManager の二重起動などの副作用があるため、
        // メインプロセス以外ではスキップする。
        //   各ワーカープロセスで必要な初期化 (Chaquopy / Room 等) は
        //   サービス内で必要になった時点で遅延的に行われる。
        if (!isMainProcess()) {
            Log.i(TAG, "onCreate: skipping main-process initialization in ${currentProcessName()} (pid=${android.os.Process.myPid()})")
            return
        }

        // テレメトリ門番にコンテキストを渡す。ここではまだ Sentry を起動しない。
        //   実際の起動は「クラウド or オンデバイスいずれかの推論が使われ、かつ
        //   ユーザーが同意している」タイミングで TelemetryGate.onCloudInferenceUsed() /
        //   onLocalInferenceUsed() のどちらかが呼ばれたときのみ。
        //   （推論機能を一度も使わない限り、SDKは一切初期化されない）
        com.nezumi_ai.utils.TelemetryGate.initHooks(this)
        // メインから llama_bridge を載せず、メモリ見積もりを :gguf に回す。
        com.nezumi_ai.data.inference.MemoryEstimateRemote.install(this)


        // 未捕捉例外ハンドラは最早期に登録しておく。
        //   以降の初期化コードを含め、プロセス内のあらゆるクラッシュを
        //   ファイルに保存し、次回起動時に MainActivity がモーダルで提示する。
        //   Sentry がアクティブな場合は、ローカル保存に加えて Sentry にも転送する
        //   （CrashReporter 内部で TelemetryGate.isActive() をチェックするため、
        //   オフライン利用時は従来通りファイル保存のみで完結する）。
        com.nezumi_ai.utils.CrashReporter.install(this)

        PreferencesHelper.applyThemeMode(this)

        // クラウドモデル一覧の変更時に PresetModelCatalog のキャッシュを無効化する。
        // shared モジュールは app 側クラスを直接参照できない (逆方向依存) ため、
        // commonMain 側のコールバックに実体を登録する形で橋渡しする。
        com.nezumi_ai.data.inference.cloud.CloudUserModelRegistry.onModelListChanged = {
            com.nezumi_ai.data.preset.PresetModelCatalog.invalidateCache()
        }

        // web_fetch (JS描画版) が WebView をオフスクリーンで安全にアタッチできるよう、
        // 現在フォアグラウンドにある Activity への弱参照を追跡しておく。
        // WebView は真にウィンドウの View 階層にアタッチされていないと、
        // evaluateJavascript のコールバックがコンポジタのフレーム生成待ちで
        // 永遠に返らないことがあるため (Chromium の既知の制約)、
        // applicationContext だけで WebView を生成する方式は使えない。
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {
                CurrentActivityHolder.set(activity)
            }
            override fun onActivityResumed(activity: Activity) {
                CurrentActivityHolder.set(activity)
            }
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {
                CurrentActivityHolder.clearIfCurrent(activity)
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {
                CurrentActivityHolder.clearIfCurrent(activity)
            }
        })

        // Chaquopy (Python-on-Android) ランタイムを起動。
        // PDF/Word/Excel → Markdown 変換 (MarkItDown) で使用する。
        // start() は同一プロセス内で何度呼んでも安全 (isStarted チェック済み)。
        if (!com.chaquo.python.Python.isStarted()) {
            com.chaquo.python.Python.start(
                com.chaquo.python.android.AndroidPlatform(this)
            )
        }

        // 設定画面のログタブでの事後閲覧用に、自プロセスの logcat を常時バックグラウンド収集する。
        //   サイズローテーションで古いログから自動的に消えていくため、
        //   ディスクを圧迫し続けることはない（詳細は LogcatRecorder 参照）。
        //   リリースビルドでもログタブを利用できるよう常時起動する。
        com.nezumi_ai.utils.LogcatRecorder.start(this)

 // 起動直後フリーズ対策: Room DB インスタンスと SharedPreferences を
        //   バックグラウンド (IO) で先に warmup する。
        //   これにより ChatFragment.onViewCreated がメインスレッドで呼ぶ
        //   NezumiAiDatabase.getInstance() の synchronized(this) 内の
        //   Room.databaseBuilder().build() や、SharedPreferences の初回
        //   ディスク読み込みが UI スレッドを止めるのを防止する。
        //   fire-and-forget: 失敗しても既存の遅延初期化パスで復旧できる。
        warmupStorageAsync()
        warmupFontsAsync()
        
        // Initialize VOICEVOX (フラグが false の場合はスタブが返るだけで何もしない)
        voicevoxManager = VoicevoxManager(this)
        if (com.nezumi_ai.voicevox.VoicevoxFeatureFlag.ENABLED) {
            // ダウンロード完了ブロードキャストを受けて自動初期化するレシーバーを常駐させる
            registerVoicevoxModelReadyReceiver()
            initializeVoicevox()
        } else {
            Log.i(TAG, "VOICEVOX is disabled (VoicevoxFeatureFlag.ENABLED=false). Skipping initialization.")
        }
        
        // CacheManager を初期化（前回ロードしたモデル名の復元）
        CacheManager.initialize(this)

        // ローカル OpenAI / llama.cpp 互換 API サーバー（設定で有効時のみ）
        com.nezumi_ai.data.inference.localapi.LocalApiServerController.startIfEnabled(this)
        
        // Manual WorkManager initialization to avoid default initialization
        if (!WorkManager.isInitialized()) {
            val config = Configuration.Builder()
                .setMinimumLoggingLevel(android.util.Log.INFO)
                .build()
            WorkManager.initialize(this, config)
        }
        
        // Phase 14: アプリ起動時にメディアクリーンアップを実行
        // 無効な URI や孤立したメディアファイルをクリーンアップ
        cleanupMediaOnStartup()

        // Initialize embedding backend detection (ONNX model presence) in background
        applicationScope.launch(Dispatchers.IO) {
            try {
                com.nezumi_ai.data.memory.MemoryTextEmbedder.initializeAsync(this@MyApplication)
                Log.d(TAG, "MemoryTextEmbedder initialized (background)")
            } catch (e: Exception) {
                Log.w(TAG, "MemoryTextEmbedder initialization failed", e)
            }
        }

        // Skills are scanned once per process start; conversations only use this cached result.
        applicationScope.launch(Dispatchers.IO) {
            com.nezumi_ai.data.skill.SkillRepository(this@MyApplication).scan(force = true)
        }

        // クラウドとローカルサーバーのモデル一覧を起動時に同期する。
        // 送信時にも取り直す。失敗した接続先は前回の一覧を残す。
        applicationScope.launch(Dispatchers.IO) {
            runCatching {
                CloudModelSync.refreshAllForContext(this@MyApplication)
            }.onFailure { Log.w(TAG, "cloud model list refresh failed", it) }
        }

        initializePresetDefaults()
    }
    
    /**
     * 現在のプロセスがメインプロセス (パッケージ名と同名) かどうかを判定する。
     * :gguf / :litert 等のサフィックス付きプロセスでは false を返す。
     */
    private fun isMainProcess(): Boolean = currentProcessName() == packageName

    private fun currentProcessName(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return getProcessName()
        }
        @Suppress("DEPRECATION")
        val pid = android.os.Process.myPid()
        @Suppress("DEPRECATION")
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return packageName
        @Suppress("DEPRECATION")
        return am.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName ?: packageName
    }

    /**
     * アプリ起動時のメディアクリーンアップ処理
     * - 古いメディアファイルの自動削除
     * - メディアディレクトリの初期化
     * 
     * Background スレッドで実行（UI ブロッキング防止）
     */
    private fun cleanupMediaOnStartup() {
        applicationScope.launch {
            try {
                val mediaDir = MessageMediaStore.getMediaDir(this@MyApplication)
                val maxAgeMillis = 7L * 24 * 60 * 60 * 1000  // 7日以上古いファイルを削除
                val currentTime = System.currentTimeMillis()
                
                if (mediaDir.exists()) {
                    val files = mediaDir.listFiles() ?: emptyArray<File>()
                    var deletedCount = 0
                    var totalSize = 0L
                    
                    for (file in files) {
                        if (file.isFile) {
                            val age = currentTime - file.lastModified()
                            
                            // 7日以上古いファイルを削除
                            if (age > maxAgeMillis) {
                                totalSize += file.length()
                                if (file.delete()) {
                                    deletedCount++
                                    Log.d(TAG, "Deleted old media file: ${file.name} (age: ${age / 1000 / 60} minutes)")
                                }
                            }
                        }
                    }
                    
                    if (deletedCount > 0) {
                        Log.i(TAG, "STARTUP_CLEANUP: Deleted $deletedCount old media files (${totalSize / 1024} KB)")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error during media cleanup on startup", e)
            }
        }
    }

    private fun initializeVoicevox() {
        applicationScope.launch {
            // ファイルが揃っていない場合は自動初期化しない。
            // ファイル未取得のまま initialize() を呼ぶと、以前はここで同期ダウンロードが走り、
                //   UI 側のワーカー DL と並走して releaseInternal() と open が交错し、
                //   "Null pointer in rust value from Java" (VoiceModelFile.rsDrop) でクラッシュしていた。
            if (!voicevoxManager.isModelFileReady() || !voicevoxManager.isDictionaryReady()) {
                Log.i(TAG, "initializeVoicevox: files not ready; will initialize after Worker download completes")
                return@launch
            }
            val success = voicevoxManager.initialize()
            if (success) {
                Log.i(TAG, "VOICEVOX initialized successfully")
            } else {
                Log.e(TAG, "Failed to initialize VOICEVOX")
            }
        }
    }

    private fun initializePresetDefaults() {
        applicationScope.launch {
            try {
                val database = NezumiAiDatabase.getInstance(this@MyApplication)
                PresetRepository(database.presetDao(), this@MyApplication)
                    .initializeDefaultsIfNeeded()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize preset defaults", e)
            }
        }
    }

    /**
     * Room DB と SharedPreferences を IO スレッドで事前 warmup する。
     * これにより UI スレッドから初めて触る際のブロッキングを回避する。
     */
    /**
     * パフォーマンス修正: Noto Sans JP の各 TTF (約 5.3MB) は Compose の既定 (Blocking) では
     * 「そのウェイトが初めて描画される瞬間」にメインスレッドで読み込まれ、初回の画面遷移や
     * スクロールがカクつく原因になる。FontFamily.Resolver.preload はグローバルの
     * TypefaceRequestCache を事前に温めるため、バックグラウンドで先に読み込んでおく。
     * (AndroidAssetFont は path 等で equals 判定されるので、UI 側で別インスタンスの
     *  FontFamily を作ってもキャッシュに当たる。)
     * fire-and-forget: 失敗しても通常の遅延ロードに戻るだけ。
     */
    private fun warmupFontsAsync() {
        applicationScope.launch(Dispatchers.Default) {
            runCatching {
                createFontFamilyResolver(this@MyApplication)
                    .preload(
                        com.nezumi_ai.presentation.ui.theme.createNotoSansJpFontFamily(assets)
                    )
            }.onFailure { Log.w(TAG, "warmupFontsAsync failed", it) }
        }
    }

    private fun warmupStorageAsync() {
        applicationScope.launch(Dispatchers.IO) {
            try {
                // Room の getInstance() は synchronized(this) 内で
                // databaseBuilder().build() を実行するため、
                // メインスレッドで走ると数十〜数百 ms 止まりうる。
                NezumiAiDatabase.getInstance(this@MyApplication)

                // よく使う SharedPreferences をあらかじめ読み込ませる。
                // getString/getBoolean の初回は該当ファイルの load 完了まで
                // ブロックするため、ここで一度触っておく。
                PreferencesHelper.getCurrentPresetId(this@MyApplication)
                PreferencesHelper.isStopKeyboardLearningEnabled(this@MyApplication)
                PreferencesHelper.isInitialSetupCompleted(this@MyApplication)
                // MCP: レジストリを初期ロードし、アクティブなプリセットの MCP サーバーに先行接続しておく。
                //   これにより初回ターンから tools/list が利用でき、 SSE 契約も開始される。
                runCatching {
                    val toolPrefs = com.nezumi_ai.data.inference.ToolPreferences(this@MyApplication)
                    val ids = toolPrefs.getActiveMcpServerIds()
                    if (ids.isNotEmpty()) {
                        com.nezumi_ai.data.mcp.McpToolRegistry
                            .get(this@MyApplication)
                            .refresh(ids, force = true)
                    }
                }.onFailure { Log.w(TAG, "MCP registry warmup failed (non-fatal)", it) }
                Log.d(TAG, "Storage warmup completed on IO thread")
            } catch (e: Exception) {
                Log.w(TAG, "Storage warmup failed (non-fatal)", e)
            }
        }
    }
    
    fun getVoicevoxManager(): VoicevoxManager = voicevoxManager
    fun getNeuralTtsManager(): NeuralTtsManager = neuralTtsManagerInstance

    /**
     * 任意の styleId への切替をアプリ全体に適用する。
     *
     * - styleId の保存
     * - 必要であれば .vvm の切替 (自動ダウンロード)
     * - 既に目的 .vvm がインストール済みならその場で自動初期化
     *
     * UI 側はこの API だけ呼べばよい（旧 setSelectedStyleId + 手動 initialize 両方を呼ぶ必要なし）。
     */
    /**
     * このスタイルに切り替えた場合に、新規ダウンロード（.vvm または辞書）が発生するかどうかを判定する。
     * 副作用なし。UI 側でダウンロード前ライセンス確認ダイアログを出すべきか判断するために使う。
     */
    fun willDownloadForVoicevoxStyle(styleId: Int): Boolean {
        if (!com.nezumi_ai.voicevox.VoicevoxFeatureFlag.ENABLED) return false
        val hostEntry = VoicevoxManager.catalogEntryForStyle(styleId) ?: return false
        val needsDictionary = !voicevoxManager.isDictionaryReady()
        val needsModel = !voicevoxManager.isModelInstalled(hostEntry.fileName)
        return needsModel || needsDictionary
    }

    fun selectVoicevoxStyle(styleId: Int) {
        if (!com.nezumi_ai.voicevox.VoicevoxFeatureFlag.ENABLED) return
        val hostEntry = VoicevoxManager.catalogEntryForStyle(styleId)
            ?: run {
                Log.w(TAG, "selectVoicevoxStyle: unknown styleId=$styleId")
                return
            }
        val previousModel = voicevoxManager.getSelectedModelFileName()
        val sameModel = hostEntry.fileName == previousModel
        val needsDictionary = !voicevoxManager.isDictionaryReady()
        val needsModel = !voicevoxManager.isModelInstalled(hostEntry.fileName)

        // 別の .vvm へ切替える場合は setSelectedStyleId 内で releaseInternal() が走るので
        // 先に DL 必要性を確定させる。
        voicevoxManager.setSelectedStyleId(styleId)

        if (needsModel || needsDictionary) {
            // ダウンロードをキューし、自動初期化は Worker 完了後のブロードキャストに一本化する。
            //   ここで initialize() を先行させないのが重要: DL並走で rust の
            //   VoiceModelFile がごつごつになるのを防ぐ。
            val enqueued = ModelDownloadWorker.enqueueVoicevoxModel(
                context = this,
                fileName = hostEntry.fileName,
                url = hostEntry.url,
                displayName = hostEntry.displayName,
                needsDictionary = needsDictionary
            )
            Log.i(TAG, "selectVoicevoxStyle: enqueued=$enqueued fileName=${hostEntry.fileName} needsDictionary=$needsDictionary")
            return
        }

        // ボイスファイルも辞書も完備しているケースのみ、その場で初期化する。
        applicationScope.launch {
            voicevoxManager.initialize()
        }
    }

    private fun registerVoicevoxModelReadyReceiver() {
        val filter = IntentFilter(ModelDownloadWorker.ACTION_VOICEVOX_MODEL_READY)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != ModelDownloadWorker.ACTION_VOICEVOX_MODEL_READY) return
                Log.i(TAG, "VOICEVOX model ready broadcast received. Auto-initializing.")
                applicationScope.launch {
                    // ダウンロード完了を受けた後の自動初期化。
                    // ファイルが本当に完成していることを確認してから呼ぶ。
                    if (!voicevoxManager.isModelFileReady() || !voicevoxManager.isDictionaryReady()) {
                        Log.w(TAG, "MODEL_READY 受信したがファイルが揃っていないため initialize をスキップ")
                        return@launch
                    }
                    // クリーンな状態から新しい .vvm をロードするため、一度 release してから initialize()
                    voicevoxManager.release()
                    voicevoxManager.initialize()
                }
            }
        }
        // Android 14+ は RECEIVER_EXPORTED / RECEIVER_NOT_EXPORTED の明示が必要
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
        }
    }

    companion object {
        private const val TAG = "MyApplication"
    }
}
