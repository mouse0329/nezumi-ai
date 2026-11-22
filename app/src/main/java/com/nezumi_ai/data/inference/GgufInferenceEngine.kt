package com.nezumi_ai.data.inference

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.ai.edge.litertlm.ToolCall
import com.nezumi_ai.data.database.NezumiAiDatabase
import com.nezumi_ai.data.memory.MemoryTextEmbedder
import com.nezumi_ai.data.repository.MemoryRepository
import com.nezumi_ai.utils.GgufMetadataReader
import com.nezumi_ai.utils.ImportedModelCapabilityStore
import com.nezumi_ai.utils.PreferencesHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * llama.cpp (GGUF) 推論エンジン。
 *
 * [AIInferenceEngine] を実装し、LiteRtLmEngine と差し替え可能。
 * 出力フォーマットは [InferenceStreamProtocol] に準拠するため、
 * 上位レイヤー（ViewModel / Repository）はエンジン種別を意識しない。
 *
 * ## セッション管理
 * - 同一 sessionId の間は KV キャッシュを保持し、ターン間の速度を向上させる。
 * - sessionId が変わった場合は llamaClearKvCache() を呼んでリセットする。
 *
 * ## スレッドモデル
 * - [loadModel] / [unloadModel] は [modelMutex] で直列化
 * - [inference] は [inferenceMutex] で直列化（同時推論1本のみ）
 * - JNI 呼び出しは Dispatchers.IO で実行
 *
 * ## キャンセル
 * - [cancelInference] で [cancelFlag] を立てるだけ
 * - 推論ループが毎トークン後にフラグを確認して脱出する
 * - LiteRT 側の cancelProcess() 相当
 */
class GgufInferenceEngine(
    private val appContext: Context
) : AIInferenceEngine {

    companion object {
        private const val TAG = "GgufInferenceEngine"

        internal data class NativeGenerationSettings(
            val batchSize: Int,
            val ubatchSize: Int,
            val flashAttentionEnabled: Boolean,
            val contextShiftEnabled: Boolean,
            val maxTokensCap: Int
        )

        internal fun tryClearKvCacheWithInferenceLock(
            inferenceMutex: Mutex,
            action: () -> Unit
        ): Boolean {
            if (!inferenceMutex.tryLock()) {
                logDebug("Skipping KV cache clear because inference is active")
                return false
            }
            return try {
                action()
                true
            } finally {
                inferenceMutex.unlock()
            }
        }

        private fun logDebug(message: String) {
            runCatching { Log.d(TAG, message) }
        }

        // llama.cpp デフォルト値
        private const val DEFAULT_REPEAT_PENALTY = 1.1f
        private const val MAX_NEW_TOKENS = 4096
        private const val CHUNK_SIZE = 8  // トークンをチャンク単位で送信

        // ロールプレイループ・自己対話を防ぐ停止シーケンス
        internal val DEFAULT_STOP_SEQUENCES = listOf(
            "<|im_end|>",
            "<|im_start|>",
            "<end_of_turn>",
            "<start_of_turn>",
            "User:",
            "User：",
            "\nUser:",
            " User:",
            "Assistant:",
            "Assistant：",
            "\nAssistant:",
            " Assistant:",
            "ユーザー:",
            "ユーザー：",
            "\nユーザー:",
            " ユーザー:",
            "アシスタント:",
            "アシスタント：",
            "\nアシスタント:",
            " アシスタント:"
        )

        /**
         * Gemma4 GGUF 対策の追加 stop。
         *
         * llama.cpp の Gemma4 テンプレ / パーサーには F16 GGUF で
         * Thinking ON 時に `<unused49>` トークンをコンテキスト上限まで連打してしまうバグがある
         * (ggml-org/llama.cpp#21338・#24170)。このケースには client 側 stop でブレークする。
         * 入れすぎると本文を誤って打ち切ってしまうより、実際にバグレポートされた `<unused49>` と、
         * Gemma トークナイザ仕様上隣接している ±2 本だけに限定してその他トークンストリームへの影響を最小化する。
         */
        internal val GEMMA4_UNUSED_STOP_SEQUENCES: List<String> = listOf(
            "<unused47>",
            "<unused48>",
            "<unused49>",
            "<unused50>",
            "<unused51>"
        )

        private fun effectiveStopSequences(config: InferenceConfig): List<String> {
            val custom = config.customStopTokens.map { it.trim() }.filter { it.isNotEmpty() }
            return DEFAULT_STOP_SEQUENCES + GEMMA4_UNUSED_STOP_SEQUENCES + custom
        }

        /**
         * デバイスのCPUコア数に基づいて最適なスレッド数を計算
         */
        private fun getOptimalThreadCount(): Int {
            val cores = Runtime.getRuntime().availableProcessors()
            // 物理コア数の推定（ハイパースレッディング考慮）
            // Android の big.LITTLE 構成では availableProcessors が実行可能な
            // CPU 数を返すため、固定値 4 より端末に合わせた方が prompt/decode が速い。
            return (cores - 1).coerceAtLeast(2).coerceAtMost(8)
        }

        internal fun resolveNativeGenerationSettings(
            modelPath: String,
            config: InferenceConfig,
            appContext: android.content.Context? = null
        ): NativeGenerationSettings {
            // Bug fix(#42): ユーザーがテンプレートを明示選択している場合は GPT-2 専用の
            // 保守的ネイティブ設定 (batch=32 / flashAttn=off) を抑制する。
            val isGpt2Model = GgufFormatResolver.isPlainCompletionModel(modelPath, appContext)
            return if (isGpt2Model) {
                NativeGenerationSettings(
                    batchSize = 32,
                    ubatchSize = 32,
                    flashAttentionEnabled = false,
                    contextShiftEnabled = false,
                    maxTokensCap = 512
                )
            } else {
                NativeGenerationSettings(
                    // Bug fix: ユーザーが InferenceConfig で指定した値を尊重する。
                    // 以前は .coerceAtMost(512) で上限を強制していたため、
                    // ユーザーが 1024/2048 などを設定してもネイティブに 512 として渡り
                    // 「設定が反映されない」バグの原因になっていた。
                    // 上下限は InferenceConfig.normalized() で MIN/MAX_BATCH_SIZE により丸め済み。
                    batchSize = config.llamaCppBatchSize,
                    ubatchSize = config.llamaCppUBatchSize,
                    flashAttentionEnabled = config.flashAttentionEnabled,
                    contextShiftEnabled = config.contextShiftEnabled,
                    maxTokensCap = MAX_NEW_TOKENS
                )
            }
        }

        // チャットテンプレート（Gemma / ChatML 等に応じて変更）
        private const val ROLE_USER = "user"
        private const val ROLE_MODEL = "model"

        /**
         * InferenceConfig の backendType を GPU オフロード層数に変換する。
         * llama.cpp は層数ベースで GPU オフロードを制御する。
         * "GPU" → 全層オフロード (999)、それ以外 → 0 (CPU)
         */
        private fun nGpuLayersForBackend(backendType: String): Int = when (backendType.uppercase()) {
            "GPU" -> 999  // 全層 GPU オフロード
            "AUTO" -> -1  // 自動判定（llama.cppが最適値を選択）
            else -> 0
        }

        /**
         * メモリ使用量に基づいてGPU層数を動的に調整
         */
        private fun getAdaptiveGpuLayers(backendType: String): Int {
            if (backendType.uppercase() != "GPU") return 0

            val runtime = Runtime.getRuntime()
            val maxMemory = runtime.maxMemory()
            val usedMemory = runtime.totalMemory() - runtime.freeMemory()
            val availableMemory = maxMemory - usedMemory

            // 利用可能メモリに応じてGPU層数を調整
            return when {
                availableMemory > 6L * 1024 * 1024 * 1024 -> 999  // 6GB以上: 全層
                availableMemory > 4L * 1024 * 1024 * 1024 -> 35   // 4-6GB: 大部分
                availableMemory > 2L * 1024 * 1024 * 1024 -> 20   // 2-4GB: 半分
                else -> 0  // 2GB未満: CPU
            }
        }
    }

    // ─── 状態 ────────────────────────────────────────────────────

    private val modelMutex = Mutex()
    private val inferenceMutex = Mutex()
    private val inferenceMutexHeld = AtomicBoolean(false)

    /** Direct vendor/llama.cpp context. */
    @Volatile private var llamaCppCtx: LlamaCppContext? = null

    /**
     * 直近の loadModel() で要求したGPUバックエンドが端末で利用できず、
     * CPUへ静かにフォールバックしたかどうか。
     *
     * これまでは logcat の警告としてのみ残り、ユーザーには一切通知されなかった。
     * UI 側（ChatViewModel）は loadModel 成功直後にこれを確認し、
     * true の場合は「要求通りに動作しなかった」旨をダイアログでユーザーに提示し、
     * 続行するか選択させること。ユーザーの同意なくCPUフォールバックのまま
     * 黙って推論を続けるべきではない。
     */
    val gpuBackendFallbackOccurred: Boolean
        get() = llamaCppCtx?.gpuBackendFallbackOccurred == true

    /** 直近ロードで実際に使われたバックエンド（要求値ではない）。 */
    val actualGpuBackend: String
        get() = llamaCppCtx?.actualGpuBackend ?: LlamaCppGpuBackend.CPU

    @Volatile private var loadedModelPath: String? = null
    @Volatile private var loadedConfig: InferenceConfig? = null

    /** セッション変更検出用 */
    @Volatile private var lastSessionId: Long? = null

    /** 推論ループへのキャンセルシグナル */
    private val cancelFlag = AtomicBoolean(false)

    /**
 * 「次回推論開始前に KV を強制クリアする」フラグ。
     *
     * GGUF では、ユーザーが生成途中で停止ボタンを押すと、その時点で
     * `nativeInterrupt()` が出ても、ネイティブの KV キャッシュには
     * 途中までの assistant トークンが残っている。チャットテンプレート上の
     * `<end_of_turn>` / `<|im_end|>` などの終端トークンが記録されず「漏れたターン」
     * として残るため、次回推論でそのごみが prompt prefix として使われて
     * 「2.0.0 …」 のような壊れた出力を引き起こすケースがある。
     *
     * そのため、停止時 / 取り消し時にこのフラグを立てておき、
     * 次回の [inferenceWithMedia] 開始直後に一度だけ KV をクリアしてから
     * 生成を始める。
     */
    private val forceClearBeforeNextInference = AtomicBoolean(false)

    private val alarmDao by lazy { NezumiAiDatabase.getInstance(appContext).alarmDao() }
    private val memoryRepository by lazy {
        MemoryRepository(NezumiAiDatabase.getInstance(appContext).memoryDao())
    }
    private val toolExecutor by lazy {
        NezumiLiteRtToolExecutor(appContext, alarmDao, memoryRepository, MemoryTextEmbedder)
    }

    // ─── ロード / アンロード ──────────────────────────────────────

    override suspend fun loadModel(modelName: String, config: InferenceConfig): Result<Unit> {
        return modelMutex.withLock {
            var inferenceLockAcquired = false
            try {
                // 推論中にモデル切り替え / release が走ると native context が壊れうるため、
                // ロード前に推論 mutex を確保しておく。これにより unload / clearKvCache との競合を抑える。
                inferenceLockAcquired = withContext(Dispatchers.IO) {
                    runCatching { inferenceMutex.tryLock() }.getOrDefault(false)
                }
                if (!inferenceLockAcquired) {
                    Log.w(TAG, "loadModel deferred because inference is active")
                    return@withLock Result.failure(IllegalStateException("Inference is active; try again later"))
                }

                val normalized = config.normalized()
                val modelFile = resolveModelFile(modelName)
                    ?: return@withLock Result.failure(
                        IllegalStateException("GGUF model file not found: $modelName")
                    )

                val modelPath = modelFile.absolutePath
                if (llamaCppCtx != null &&
                    llamaCppCtx!!.isValid &&
                    loadedModelPath == modelPath &&
                    loadedConfig == normalized
                ) {
                    Log.d(TAG, "Model already loaded: $modelPath")
                    return@withLock Result.success(Unit)
                }

                // 既存コンテキストを解放
                freeNativeCtx()

                // Bug fix: ユーザーが InferenceConfig.llamaCppThreads / llamaCppGpuLayers で
                // 明示指定した値をエンジンに反映する。以前は毎回 getOptimalThreadCount() /
                // getAdaptiveGpuLayers(backendType) で上書きしていたため、ユーザーが設定画面から
                // スレッド数や GPU レイヤ数を変えても llama.cpp に届かないバグがあった。
                //
                // - スレッド数: 0 以下（未設定扱い）の場合のみ自動検出値にフォールバック
                // - GPU レイヤ数: backendType が "CPU" のときは 0 で強制、
                //   "GPU" のときは config.llamaCppGpuLayers を尊重し、0 の場合のみ従来の
                //   getAdaptiveGpuLayers() で自動判定する。
                val optimalThreads = if (normalized.llamaCppThreads > 0) {
                    // スレッド数は端末の論理コア数を上限とする。
                    normalized.llamaCppThreads.coerceIn(
                        InferenceConfig.MIN_THREADS,
                        InferenceConfig.getMaxThreadCount()
                    )
                } else {
                    getOptimalThreadCount()
                }
                val gpuBackend = LlamaCppGpuBackend.normalize(normalized.llamaCppGpuBackend)
                // Bug fix: ファイル存在チェックだけでは「ライブラリはあるがICD/ドライバが
                // 機能しない」端末を見抜けず、n_gpu_layers>0 を渡した挙句に llamaInit 内部で
                // 静かにCPUへフォールバックしていた。実デバイス問い合わせ
                // (nativeProbeGpuBackendAvailable) で事前に判定する。
                val gpuLayers = when {
                    !LlamaCppGpuBackend.isGpu(gpuBackend) -> 0
                    !LlamaBridge.isLibraryLoaded() -> 0
                    gpuBackend == LlamaCppGpuBackend.OPENCL &&
                        !runCatching { LlamaBridge.nativeProbeGpuBackendAvailable(LlamaCppGpuBackend.OPENCL) }.getOrDefault(false) -> 0
                    gpuBackend == LlamaCppGpuBackend.VULKAN &&
                        !runCatching { LlamaBridge.nativeProbeGpuBackendAvailable(LlamaCppGpuBackend.VULKAN) }.getOrDefault(false) -> 0
                    normalized.llamaCppGpuLayers > 0 -> normalized.llamaCppGpuLayers.coerceIn(0, 128)
                    else -> 0
                }
                val nativeSettings = resolveNativeGenerationSettings(modelPath, normalized, appContext)
                val llamaPrefs = appContext
                // prefill 用バッチスレッド: 未設定時は decode スレッドより少し多め（上限 6）
                val threadsBatch = PreferencesHelper.getLlamaCppThreadsBatch(llamaPrefs).let {
                    if (it > 0) it else (optimalThreads + 2).coerceAtMost(6).coerceAtLeast(optimalThreads)
                }
                val seed = PreferencesHelper.getLlamaCppSeed(llamaPrefs)
                val repeatLastN = PreferencesHelper.getLlamaCppRepeatLastN(llamaPrefs)
                val useMmap = PreferencesHelper.getLlamaCppUseMmap(llamaPrefs)
                val useMlock = PreferencesHelper.getLlamaCppUseMlock(llamaPrefs)
                val offloadKqv = PreferencesHelper.getLlamaCppOffloadKqv(llamaPrefs)
                val cacheTypeK = PreferencesHelper.getLlamaCppCacheTypeK(llamaPrefs)
                val requestedCacheTypeV = PreferencesHelper.getLlamaCppCacheTypeV(llamaPrefs)
                val quantizedV = requestedCacheTypeV.lowercase() in setOf("q8_0", "q4_0", "q5_0")
                val cacheTypeV = if (!nativeSettings.flashAttentionEnabled && quantizedV) {
                    Log.w(TAG, "Disabling quantized V cache ($requestedCacheTypeV) because flash attention is off")
                    "f16"
                } else {
                    requestedCacheTypeV
                }
                if (nativeSettings.batchSize <= 0 || nativeSettings.ubatchSize <= 0) {
                    return@withLock Result.failure(IllegalStateException("Invalid GGUF batch size configuration"))
                }

                if (!LlamaBridge.isLibraryLoaded()) {
                    return@withLock Result.failure(
                        IllegalStateException("LlamaBridge library not loaded: libllama_bridge.so unavailable")
                    )
                }

                if (GgufFormatResolver.isPlainCompletionModel(modelPath, appContext)) {
                    Log.w(TAG, "Using conservative native settings for GPT-2 model: batch=${nativeSettings.batchSize}, ubatch=${nativeSettings.ubatchSize}, flashAttention=${nativeSettings.flashAttentionEnabled}, ctxShift=${nativeSettings.contextShiftEnabled}")
                }
                Log.i(
                    TAG,
                    "Loading GGUF model: $modelPath backend=${normalized.backendType} " +
                        "llamaGpuBackend=$gpuBackend " +
                        "threads=$optimalThreads gpuLayers=$gpuLayers " +
                        "nBatch=${nativeSettings.batchSize} nUbatch=${nativeSettings.ubatchSize} " +
                        "ropeFreqBase=${normalized.llamaCppRopeFreqBase} " +
                        "ropeFreqScale=${normalized.llamaCppRopeFreqScale} " +
                        "flashAttention=${nativeSettings.flashAttentionEnabled} " +
                        "ctxShift=${nativeSettings.contextShiftEnabled} " +
                        "kvUnified=${normalized.llamaCppKvUnified} " +
                        "mtpEnabled=${normalized.mtpEnabled} mtpDraft=${normalized.mtpDraftTokens}"
                )
                if (gpuLayers == 0) {
                    Log.w(TAG, "GGUF direct llama.cpp is running without GPU offload; backend=${normalized.backendType}")
                }

                if (modelFile.extension.equals("gguf", ignoreCase = true) && !hasGgufMagicHeader(modelFile)) {
                    return@withLock Result.failure(
                        IllegalStateException("Invalid GGUF model file: magic header not found")
                    )
                }

                // mmprojパスを取得
                val mmprojPath = ImportedModelCapabilityStore.get(appContext, modelPath).mmprojPath
                if (mmprojPath != null) {
                    Log.i(TAG, "Using mmproj: $mmprojPath")
                }

                val ctx = withContext(Dispatchers.IO) {
                    LlamaCppContext(
                        modelPath = modelPath,
                        nCtx = normalized.contextWindow,
                        nBatch = nativeSettings.batchSize,
                        nUbatch = nativeSettings.ubatchSize,
                        nThreads = optimalThreads,
                        nThreadsBatch = threadsBatch,
                        nGpuLayers = gpuLayers,
                        mmprojPath = mmprojPath,
                        flashAttentionEnabled = nativeSettings.flashAttentionEnabled,
                        contextShiftEnabled = nativeSettings.contextShiftEnabled,
                        // Bug fix: RoPE 周波数と MTP / KV 最適化のユーザー設定を
                        // ネイティブ側にきちんと渡す。従来はコンストラクタに渡していなかったため
                        // 常にデフォルト値 (base=0f / scale=1f, mtp=off) で動いていた。
                        ropeFreqBase = normalized.llamaCppRopeFreqBase,
                        ropeFreqScale = normalized.llamaCppRopeFreqScale,
                        kvUnified = normalized.llamaCppKvUnified,
                        gpuBackend = gpuBackend,
                        // マルチモーダル (mtmd) の 1 画像あたり最大トークン数。
                        // ユーザー設定 (0 = デフォルトの 256) をそのままネイティブへ渡す。
                        imageMaxTokens = com.nezumi_ai.utils.PreferencesHelper
                            .getLlamaCppImageMaxTokens(appContext),
                        // プロジェクターを CPU に固定すると UI との GPU 競合を避けられる。
                        projectorUseGpu = com.nezumi_ai.utils.PreferencesHelper
                            .getLlamaCppProjectorUseGpu(appContext),
                        visionThreads = com.nezumi_ai.utils.PreferencesHelper
                            .getLlamaCppVisionThreads(appContext),
                        seed = seed,
                        repeatLastN = repeatLastN,
                        offloadKqv = offloadKqv,
                        cacheTypeK = cacheTypeK,
                        cacheTypeV = cacheTypeV,
                        useMmap = useMmap,
                        useMlock = useMlock,
                    )
                }

                if (!ctx.isValid) {
                    val loadError = ctx.lastLoadError.trim()
                    val normalizedLoadError = loadError.lowercase()
                    val architectureUnsupported = listOf(
                        "unsupported model architecture",
                        "unknown model architecture",
                        "unknown architecture"
                    ).any(normalizedLoadError::contains)
                    val flashAttnRequired = normalizedLoadError.contains("flash_attn") ||
                        normalizedLoadError.contains("flash attention")
                    val memoryAllocationFailure = listOf(
                        "out of memory",
                        "cannot allocate",
                        "failed to allocate",
                        "allocation failed"
                    ).any(normalizedLoadError::contains)
                    val failureMessage = when {
                        architectureUnsupported ->
                            "このモデルのアーキテクチャは現在サポートされていません。" +
                                if (loadError.isNotEmpty()) " ($loadError)" else ""
                        flashAttnRequired ->
                            "このモデル設定ではコンテキストを初期化できません。" +
                                " KV キャッシュの量子化には Flash Attention が必要です。" +
                                if (loadError.isNotEmpty()) " ($loadError)" else ""
                        memoryAllocationFailure ->
                            "GGUFモデルのロードに失敗しました。メモリ不足の可能性があります。"
                        loadError.isNotEmpty() ->
                            "モデルの初期化に失敗しました。llama.cpp: $loadError"
                        else ->
                            "モデルの初期化に失敗しました。ファイルが壊れているか、設定がこのモデルと互換性がありません。"
                    }
                    if (loadError.isNotEmpty()) {
                        Log.e(TAG, "GGUF model load failed: $loadError")
                    }
                    return@withLock Result.failure(
                        IllegalStateException(failureMessage)
                    )
                }

                llamaCppCtx = ctx
                loadedModelPath = modelPath
                loadedConfig = normalized
                lastSessionId = null  // セッションリセット
                if (ctx.gpuBackendFallbackOccurred) {
                    Log.w(
                        TAG,
                        "GGUF model loaded: $modelPath — requested backend=$gpuBackend " +
                            "was NOT available; running on CPU instead. UI must inform the user."
                    )
                } else {
                    Log.i(TAG, "GGUF model loaded: $modelPath using direct llama.cpp backend (${ctx.actualGpuBackend})")
                }
                maybeAutoEnableCapabilitiesFromChatTemplate(modelPath)
                Result.success(Unit)
            } catch (t: Throwable) {
                Log.e(TAG, "loadModel failed", t)
                Result.failure(if (t is Exception) t else RuntimeException(t))
            } finally {
                if (inferenceLockAcquired) {
                    inferenceMutex.unlock()
                }
            }
        }
    }

    override suspend fun unloadModel(): Result<Unit> {
        cancelFlag.set(true)
        // モデル/エンジン切り替え時の強制停止:
        //   nativeComplete / nativeCompleteWithMedia は JNI レベルで blocking なため、
        //   Kotlin 側の cancelFlag だけだとネイティブループは止まらず、
        //   inferenceMutex を取れずに unloadModel が永遠にブロックしてしまう。
        //   ctx.interrupt() (= nativeInterrupt) を先に呼んでネイティブの
        //   is_interrupted フラグを立てることで、生成ループを即座に脱出させる。
        //   その後 freeNativeCtx() で LLM 本体とマルチモーダルプロジェクター (mmproj)
        //   を含む llama.cpp コンテキストを完全に解放する。
        runCatching { llamaCppCtx?.interrupt() }
            .onFailure { Log.w(TAG, "interrupt() before unload failed", it) }
        return try {
            inferenceMutex.withLock {
                modelMutex.withLock {
                    try {
                        freeNativeCtx()
                        lastSessionId = null
                        Log.i(TAG, "GGUF model unloaded (LLM + multimodal projector forced stop)")
                        Result.success(Unit)
                    } catch (t: Throwable) {
                        Result.failure(if (t is Exception) t else RuntimeException(t))
                    } finally {
                        cancelFlag.set(false)
                    }
                }
            }
        } catch (t: Throwable) {
            cancelFlag.set(false)
            Result.failure(if (t is Exception) t else RuntimeException(t))
        }
    }

    /**
     * LLM コンテキストとマルチモーダルプロジェクターを強制解放する。
     * nativeReleaseContext 経由で mmproj を含む全リソースを破棄する。
     */
    private fun freeNativeCtx() {
        llamaCppCtx?.release()
        llamaCppCtx = null
        loadedModelPath = null
        loadedConfig = null
    }

    /**
 * 外部から KV キャッシュを強制クリアするための公開 API。
     * Thinking トグルやセッション切り替え時に前コンテキストが残って交互動作が崩れるのを防ぐ。
     */
    fun clearKvCacheIfLoaded() {
        val ctx = llamaCppCtx ?: return
        if (!ctx.isValid) return
        val didClear = tryClearKvCacheWithInferenceLock(inferenceMutex) {
            runCatching { ctx.clearKvCache() }
                .onFailure { Log.w(TAG, "clearKvCacheIfLoaded failed", it) }
        }
        if (didClear) {
            lastSessionId = null
        }
    }

    /**
     * 現在の KV キャッシュ使用量 (n_past)。画像・音声を含む実測値。
     * コンテキストメーター正確化用。未ロード時は null。
     */
    fun getPastTokenCount(): Int? {
        val ctx = llamaCppCtx ?: return null
        if (!ctx.isValid) return null
        return ctx.getPastTokenCount().takeIf { it >= 0 }
    }

    /** 直近リクエストのプロンプトトークン (合計, うちメディア)。未推論時は null。 */
    fun getLastPromptTokenInfo(): Pair<Int, Int>? {
        val ctx = llamaCppCtx ?: return null
        if (!ctx.isValid) return null
        return ctx.getLastPromptTokenInfo()
    }

    /**
     * 直近 prefill の KV 再利用情報。
     * @return Triple(reusedTokens, reused, path)
     */
    fun getLastKvCacheInfo(): Triple<Int, Boolean, String>? {
        val ctx = llamaCppCtx ?: return null
        if (!ctx.isValid) return null
        return ctx.getLastKvCacheInfo()
    }

    /**
     * テキストを実トークナイザでトークナイズしてトークン数だけを返す。
     * メーター更新 (送信前の推定) 用。未ロード時は null。
     */
    fun countPromptTokens(text: String): Int? {
        val ctx = llamaCppCtx ?: return null
        if (!ctx.isValid || text.isEmpty()) return null
        return ctx.countPromptTokens(text).takeIf { it >= 0 }
    }

    /**
 * 「次回推論開始前に KV を強制クリア」フラグを立てる。
     *
     * ユーザー停止 / revoke 直後の「壊れた状態」に備えてコンテキストを一旦リセットさせる。
     * 次回 [inferenceWithMedia] の入り口でこのフラグを見て、立っていたら
     * `lastSessionId` を含めて KV を全クリアしてから生成を始める。
     */
    fun requestForceClearBeforeNextInference() {
        forceClearBeforeNextInference.set(true)
    }

    // ─── キャンセル ───────────────────────────────────────────────

    override suspend fun cancelInference() {
        Log.d(TAG, "cancelInference: setting cancelFlag and interrupting native completion")
        cancelFlag.set(true)
        // 「止めるボタン」 / モデル切り替えが効かなくなっていたバグ修正:
        //   nativeComplete / nativeCompleteWithMedia は JNI レベルで blocking なため、
        //   Kotlin 側の cancelFlag をいくら立てても、ネイティブの生成ループ
        //   (NezumiRnLlamaJni.cpp) はそれを見ていない。ネイティブは
        //   completion->is_interrupted だけをチェックしているため、
        //   ctx.interrupt() (= nativeInterrupt) を呼ばないと生成が自然
        //   終了するまで止まらず、ストップボタンもモデル切り替えも
        //   体感上効かなく見える。
        runCatching { llamaCppCtx?.interrupt() }
            .onFailure { Log.w(TAG, "interrupt() failed", it) }
 // v5.1 fix: ここで forceClearBeforeNextInference を自動セットしてしまうと、
        //   ユーザー停止だけでなく、モデル切替や unload、推論コードパス内部での
        //   cancelInference() も含めて「本来意図しないケース」で KV がクリアされ、
        //   Thinking やターン間のコンテキスト保持が壊れて
        //   「GGUF で Thinking が出ない」不具合につながる。
        //   force-clear は、ユーザー停止パス (ChatViewModel.stopGenerationInternal) から
        //   明示的に requestForceClearBeforeNextInference() を呼んでもらうパスに限定する。
    }

    /**
     * モデルロード時の thinking / ツールコール自動有効化 (要望D 関連)。
     *
     * GGUF の `tokenizer.chat_template` を読み、テンプレート内で `enable_thinking`
     * (または `<|think|>` 制御トークン) を参照していれば thinking 対応モデルとみなし、
     * capability ストアの thinkingEnabled を自動で ON にする。
     * あわせて、テンプレートがツール宣言 (`tools` 変数 / `<tool_call>` / `<function=...>` 指示)
     * を含む場合は toolCallingEnabled も自動で ON にする (Granite 4.x 等で「テンプレートは
     * ツール対応なのにツールが有効化されない」事態を防ぐ)。
     * ユーザーが既に ON にしている設定はそのまま維持する (OFF には戻さない)。
     */
    private fun maybeAutoEnableCapabilitiesFromChatTemplate(modelPath: String) {
        runCatching {
            val modelFile = File(modelPath)
            if (!modelFile.isFile) return@runCatching
            val template = GgufMetadataReader.readChatTemplate(modelFile) ?: return@runCatching
            // reasoning_effort 対応可否はテンプレートが読めた時点で必ず記録する
            // (要望: 思考強度 UI はテンプレート対応時のみ出す。非対応なら false を
            //  保存して UI から消す必要があるため、早期 return より先に記録する)。
            ImportedModelCapabilityStore.setThinkingEffortSupported(
                appContext,
                modelPath,
                com.nezumi_ai.data.inference.prompt.ModelNameHeuristics
                    .templateSupportsThinkingEffort(template)
            )
            val supportsThinking =
                com.nezumi_ai.data.inference.prompt.ModelNameHeuristics.templateDeclaresThinking(template)
            val supportsTools =
                com.nezumi_ai.data.inference.prompt.ModelNameHeuristics.templateDeclaresToolSupport(template)
            // 思考強度 (reasoning_effort) のテンプレート解釈粒度もここで検出してログに残す。
            // 例: Granite 4.2 系は "low" 二値 (BINARY) で、medium / high は「指定なし」と同一。
            // UI の選択肢動的化は PreferencesHelper.resolveSupportedThinkingEffortLevels が
            // 同一の解析 (ModelNameHeuristics.parseReasoningEffortGranularity) を使う。
            val effortGranularity =
                com.nezumi_ai.data.inference.prompt.ModelNameHeuristics.parseReasoningEffortGranularity(template)
            if (effortGranularity !is com.nezumi_ai.data.inference.prompt.ModelNameHeuristics.ReasoningEffortGranularity.None) {
                Log.i(TAG, "reasoning effort granularity from chat_template: $effortGranularity ($modelPath)")
            }
            if (!supportsThinking && !supportsTools) return@runCatching
            val current = ImportedModelCapabilityStore.get(appContext, modelPath)
            // テンプレートが Thinking を定義していれば、未設定時のみ標準 ON。
            // ユーザーが明示的に OFF した値は上書きしない。
            val hadThinkingSetting = ImportedModelCapabilityStore.hasThinkingSetting(appContext, modelPath)
            val nextThinking = if (hadThinkingSetting) current.thinkingEnabled else supportsThinking
            val nextToolCalling = current.toolCallingEnabled || supportsTools
            if (nextThinking != current.thinkingEnabled || nextToolCalling != current.toolCallingEnabled) {
                ImportedModelCapabilityStore.set(
                    appContext,
                    modelPath,
                    current.copy(
                        thinkingEnabled = nextThinking,
                        toolCallingEnabled = nextToolCalling
                    ),
                    // Thinking 非対応テンプレートで false を明示保存すると「未設定 → 標準 ON」が失われる。
                    persistThinking = hadThinkingSetting || supportsThinking
                )
                Log.i(
                    TAG,
                    "Auto-enabled capabilities from chat_template " +
                        "(thinking=$supportsThinking, tools=$supportsTools): $modelPath"
                )
            }
        }.onFailure { t ->
            Log.w(TAG, "maybeAutoEnableCapabilitiesFromChatTemplate failed for $modelPath", t)
        }
    }

    /** ネイティブパーサーが検出したツールコール (arguments は JSON 文字列)。 */
    data class NativeParsedToolCall(
        val name: String,
        val arguments: String
    )

    data class GgufChatParseResult(
        val content: String,
        val reasoningContent: String,
        val toolCalls: List<NativeParsedToolCall> = emptyList()
    )

    /** Whether a GGUF chat template has been successfully applied to the current context. */
    fun hasGgufChatTemplate(): Boolean {
        val context = llamaCppCtx ?: return false
        return runCatching { context.hasGgufChatTemplate() }.getOrDefault(false)
    }

    fun hasExplicitChatTemplate(): Boolean {
        val context = llamaCppCtx ?: return false
        return runCatching { context.hasExplicitChatTemplate() }.getOrDefault(false)
    }

    /** 直近にネイティブがレンダリングした生プロンプト全文 (ツール定義含む・常に最新)。 */
    fun getLastAppliedPrompt(): String {
        val context = llamaCppCtx ?: return ""
        return runCatching { context.getLastAppliedPrompt() }.getOrDefault("")
    }

    /** Parse output using the parser selected by the loaded GGUF chat template. */
    fun parseWithGgufChatTemplate(output: String, isPartial: Boolean): GgufChatParseResult? {
        // テンプレート未適用 (native 側が "{}" しか返せない) 場合と空出力を区別するため、
        // テンプレートが無効なら null を返して Kotlin パーサーへフォールバックさせる。
        if (!hasGgufChatTemplate()) return null
        val context = llamaCppCtx ?: return null
        return runCatching {
            val json = org.json.JSONObject(context.parseGgufChatOutput(output, isPartial))
            val toolCallsJson = json.optJSONArray("tool_calls")
            val toolCalls = buildList {
                if (toolCallsJson != null) {
                    for (i in 0 until toolCallsJson.length()) {
                        val call = toolCallsJson.optJSONObject(i) ?: continue
                        val name = call.optString("name", "")
                        if (name.isNotBlank()) {
                            add(NativeParsedToolCall(name, call.optString("arguments", "{}")))
                        }
                    }
                }
            }
            GgufChatParseResult(
                content = json.optString("content", ""),
                reasoningContent = json.optString("reasoning_content", ""),
                toolCalls = toolCalls
            )
        }.getOrNull()
    }

    /**
     * Render OpenAI-compatible messages with the loaded GGUF chat template.
     * toolsJson (OpenAI 互換 tools 配列 JSON) を渡すと、ツール指示文のレンダリングを
     * GGUF 内蔵テンプレート (ネイティブ llama.cpp) に委譲する。空なら従来通り。
     */
    @Suppress("UNUSED")
    suspend fun formatWithGgufChatTemplate(
        messagesJson: String,
        enableThinking: Boolean = false,
        toolsJson: String = "",
        reasoningEffort: String = ""
    ): String = withContext(Dispatchers.IO) {
        val context = llamaCppCtx ?: return@withContext ""
        normalizeAssistantGenerationPrompt(context.applyGgufChatTemplate(
            messagesJson = messagesJson,
            toolsJson = toolsJson,
            enableThinking = enableThinking,
            reasoningEffort = reasoningEffort,
            addGenerationPrompt = true
        ))
    }

    /**
     * Render OpenAI-compatible messages with an explicit Jinja chat template
     * (Hugging Face chat_template compatible). ユーザー選択のカスタム/ビルトイン
     * テンプレート用。成功時はネイティブ側にパーサーも設定される。
     */
    suspend fun formatWithJinjaChatTemplate(
        messagesJson: String,
        chatTemplate: String,
        enableThinking: Boolean,
        toolsJson: String = "",
        reasoningEffort: String = ""
    ): String = withContext(Dispatchers.IO) {
        val context = llamaCppCtx ?: return@withContext ""
        normalizeAssistantGenerationPrompt(context.applyJinjaChatTemplate(
            messagesJson = messagesJson,
            chatTemplate = chatTemplate,
            toolsJson = toolsJson,
            enableThinking = enableThinking,
            reasoningEffort = reasoningEffort,
            addGenerationPrompt = true
        ))
    }

    /**
     * llama.cpp common_chat_format_single 相当。
     * multi-turn で差分だけ nativeComplete に渡し Path A / append_suffix にする。
     * hybrid/recurrent モデルは partial seq_rm が失敗するため、フルプロンプト再送より
     * この差分経路が必須（llama.cpp #22534 / prefix caching の知見）。
     */
    suspend fun formatChatSingle(
        pastMessagesJson: String,
        newRole: String,
        newContent: String,
        addGenerationPrompt: Boolean = true,
        chatTemplate: String? = null,
        enableThinking: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        val context = llamaCppCtx ?: return@withContext ""
        context.formatChatSingle(
            pastMessagesJson = pastMessagesJson,
            newRole = newRole,
            newContent = newContent,
            addGenerationPrompt = addGenerationPrompt,
            useJinja = true,
            chatTemplate = chatTemplate,
            enableThinking = enableThinking
        )
    }

    private fun normalizeAssistantGenerationPrompt(prompt: String): String {
        if (prompt.isEmpty()) return prompt
        val markers = listOf(
            "<start_of_turn>model\\n",
            "<|im_start|>assistant\\n",
            "<|start_header_id|>assistant<|end_header_id|>\\n\\n"
        )
        var normalized = prompt
        markers.forEach { marker ->
            val duplicate = marker + marker
            while (normalized.contains(duplicate)) {
                normalized = normalized.replace(duplicate, marker)
            }
        }
        return normalized
    }

    // ─── 推論 ─────────────────────────────────────────────────────

    override suspend fun inference(
        sessionId: Long,
        prompt: String,
        config: InferenceConfig
    ): Flow<String> = inferenceWithMedia(sessionId, prompt, emptyList(), emptyList(), config)

    /**
     * GGUF推論。images / audioClips はネイティブ側 (libmtmd) がサポートする場合のみ利用。
     *
     * 音声は一時 WAV ファイル化して nativeCompleteWithMedia() の mediaPaths に
     * 画像パスと混ぜて渡す。JNI 経由で libmtmd (mtmd_helper_bitmap_init_from_file)
     * が magic bytes (RIFF/MP3/fLaC) を自動判定し、miniaudio でモデル要求
     * サンプルレート (mtmd_get_audio_sample_rate) へリサンプルするため、
     * Kotlin 側では MediaCodec デコードだけ行いリサンプルはネイティブに任せる。
     *
     * 出力フォーマット:
     *   - テキストデルタ: そのまま trySend
     *   - 完了: [InferenceStreamProtocol.encodeFinal]
     *
     * LiteRT 側と同じ protocol を使うため、ViewModel 側の変更不要。
     */
    override suspend fun inferenceWithMedia(
        sessionId: Long,
        prompt: String,
        images: List<Bitmap>,
        audioClips: List<ByteArray>,
        config: InferenceConfig
    ): Flow<String> = callbackFlow<String> {
        // 推論 mutex を取得（同時推論1本のみ）
        inferenceMutex.lock()
        inferenceMutexHeld.set(true)
        cancelFlag.set(false)
        // Bug fix: 推論停止を短時間に繰り返すと、ネイティブ側の is_interrupted
        //   フラグがクリアされないまま蓄積し、「押していないのに次回推論が
        //   即座に停止される」状態になっていた。推論開始前に必ずクリアする。
        runCatching { llamaCppCtx?.clearInterrupt() }
            .onFailure { Log.w(TAG, "clearInterrupt before inference failed", it) }

        val ctx = llamaCppCtx
        if (ctx == null || !ctx.isValid) {
            releaseInferenceMutex()
            close(IllegalStateException("Model not loaded. Call loadModel() first."))
            return@callbackFlow
        }

        val normalized = config.normalized()

        try {
 // 前回推論がユーザー停止 / revoke / 例外で途中で折れた場合に備えて、
            //   「次回の推論では必ずコンテキストを一旦リセット」してから始める。
            //   途中までの assistant 出力とその終端トークン欠落による「壊れた出力」を防ぐため、
            //   このフラグが立っていたら無条件で KV と lastSessionId をリセットする。
            if (forceClearBeforeNextInference.getAndSet(false)) {
                Log.d(TAG, "forceClearBeforeNextInference flag set, clearing KV cache before inference")
                withContext(Dispatchers.IO) {
                    runCatching { ctx.clearKvCache() }
                        .onFailure { Log.w(TAG, "force clearKvCache before inference failed", it) }
                }
                lastSessionId = null
            }

            // セッション変更時は KV キャッシュをクリア
            if (lastSessionId != sessionId) {
                Log.d(TAG, "Session changed: $lastSessionId → $sessionId, clearing KV cache")
                withContext(Dispatchers.IO) {
                    ctx.clearKvCache()
                }
                lastSessionId = sessionId
            }


            Log.d(TAG, "GGUF inference start: session=$sessionId promptLen=${prompt.length} images=${images.size}")
            images.forEachIndexed { idx, bmp ->
                Log.d(TAG, "image[$idx]: ${bmp.width}x${bmp.height} config=${bmp.config}")
            }
            Log.d(TAG, "projectorUseGpu=${com.nezumi_ai.utils.PreferencesHelper.getLlamaCppProjectorUseGpu(appContext)}")
            // 実際にモデルへ渡す生プロンプト全文 (ツール定義を含むネイティブレンダリング結果) を
            // 毎ターン記録する。「raw コンテキストが本当の全てではない」「常に最新にならない」
            // 問題への対応。全文は getLastAppliedPrompt() でも取得可能。
            if (Log.isLoggable(TAG, Log.DEBUG)) {
                Log.d(TAG, "GGUF raw prompt (full, tools included):\n$prompt")
            }

            val fullAnswer = StringBuilder()
            var currentPrompt = prompt
            val toolCallingEnabled = normalized.enableToolCalling
            val maxToolRounds = if (toolCallingEnabled) {
                normalized.maxToolRounds.coerceIn(
                    InferenceConfig.MIN_MAX_TOOL_ROUNDS,
                    InferenceConfig.MAX_MAX_TOOL_ROUNDS
                )
            } else {
                1
            }
            var toolRound = 0
            var isFirstGenerationRound = true
            // 初回ラウンドのストリーミング用バッファ (下記 emitChunk 参照)。
            // ツールコールタグの確定待ちで保留した生出力を一時的に溜める。
            val firstRoundBuffer = StringBuilder()
            val laterRoundBuffer = StringBuilder()
            var emptyModelEchoDetected = false
            // ツール呼び出し形式は GGUF chat_template のタグを優先し、
            // 読めないときだけモデル名ヒューリスティックへ落とす。
            val toolCallFormat = GgufFormatResolver.resolveToolCallFormat(ctx.modelPath, appContext)
            val isGemma4 = toolCallFormat ==
                com.nezumi_ai.data.inference.prompt.ModelNameHeuristics.ToolCallFormat.GEMMA4

            val toolResultCards = mutableListOf<ToolResultCard>()
            while (isActive && toolRound < maxToolRounds) {
                toolRound++
                val roundText = generateRound(
                    ctx = ctx,
                    sessionId = sessionId,
                    prompt = currentPrompt,
                    config = normalized,
                    isFirstRound = isFirstGenerationRound,
                    // Bug fix(#LiteRT-stream-drop 横展開): GGUF 側も同じ callbackFlow への
                    // 非 suspend trySend であり、生成速度が上がるとチャンネルの一時的な
                    // backpressure で chunk が黙って捨てられ得る (LiteRT 側と同一クラスのバグ、
                    // 実際に生成速度が速いときに GGUF でも再現する報告と一致)。
                    // trySendBlocking で確実に送る。
                    emitChunk = { chunk ->
                        // 初回: ツール開始タグは即時に流し、UI が PENDING カードを出せるようにする。
                        // 2 ラウンド目以降: モデルがエコーした <tool_response> は UI に出さず捨てる
                        // (本物の結果はアプリ側が既に formatToolResults で埋め込んでいる)。
                        val visible = when {
                            !toolCallingEnabled -> chunk
                            isFirstGenerationRound -> {
                                firstRoundBuffer.append(chunk)
                                firstRoundBuffer.drainFirstRoundVisible()
                            }
                            else -> {
                                laterRoundBuffer.append(chunk)
                                laterRoundBuffer.drainLaterRoundVisible()
                            }
                        }
                        if (visible.isNotEmpty()) {
                            val result = trySendBlocking(visible)
                            if (!result.isSuccess) {
                                Log.w(TAG, "Dropping GGUF stream chunk because callbackFlow channel is not ready")
                            }
                        }
                    },
                    emitControl = { control ->
                        // 進捗などの制御メッセージはテキストバッファを通さず即送る。
                        if (control.isNotEmpty()) {
                            trySendBlocking(control)
                        }
                    },
                    images = images,
                    audioClips = audioClips
                )
                isFirstGenerationRound = false

                if (!toolCallingEnabled) {
                    // インライン表示対応: <tool_call> タグは本文に保持したまま sanitize する。
                    // ツール無効時はパースを走らず、そのまま本文を積むだけ。
                    fullAnswer.append(
                        Gemma4ThinkingParser.sanitizeVisibleText(
                            roundText,
                            preserveToolCallTags = false
                        )
                    )
                    break
                }

                var roundOutputText = roundText
                var parsed = GgufToolCallParser.parse(roundOutputText, isGemma4 = isGemma4)

                // バグ修正 (テンプレート固有形式のツールコールが「応答なし」として処理される):
                //   Kotlin 正規表現パーサーは Generic / Gemma4 / Granite を手書きで網羅しているが、
                //   GGUF 内蔵テンプレートが要求する厳密な形式を取りこぼすと toolCalls が空になり、
                //   ツール呼び出しが通常本文 (= 実質「応答なし」) として扱われていた。
                //   Kotlin 側で拾えない場合に限り、ネイティブ (llama.cpp common_chat_parse — GGUF
                //   内蔵テンプレートから自動選択されたパーサー) の結果で救済し、汎用 <tool_call>
                //   形式へ正規化して既存の実行フローに載せる。
                if (parsed.toolCalls.isEmpty() && !parsed.hadTruncatedToolCall) {
                    val nativeParsed = parseWithGgufChatTemplate(roundText, isPartial = false)
                    val nativeCalls = nativeParsed?.toolCalls.orEmpty()
                    if (nativeCalls.isNotEmpty()) {
                        val synthesized = nativeCalls.joinToString("\n") { call ->
                            "<tool_call>{\"name\":${org.json.JSONObject.quote(call.name)},\"arguments\":${call.arguments}}</tool_call>"
                        }
                        // ネイティブパーサーが分離した reasoning_content は思考ブロックとして
                        // 本文先頭に戻す (下流の表示パイプラインが <think> を処理する)。
                        // これが無いと、ツールコール救済時に思考が表示から欠落する。
                        val nativeReasoning = nativeParsed?.reasoningContent.orEmpty().trim()
                        val contentWithReasoning = if (nativeReasoning.isNotEmpty()) {
                            "<think>\n$nativeReasoning\n</think>\n" + nativeParsed?.content.orEmpty().trim()
                        } else {
                            nativeParsed?.content.orEmpty().trim()
                        }
                        roundOutputText = listOf(contentWithReasoning, synthesized)
                            .filter { it.isNotBlank() }
                            .joinToString("\n")
                        parsed = GgufToolCallParser.parse(roundOutputText, isGemma4 = false)
                        Log.i(TAG, "Tool call rescued by native template parser: ${nativeCalls.map { it.name }}")
                    }
                }

                // モデルが自分で書いた <tool_response> はリクエストのコピーや空になりやすい。
                // 実行結果は後段の formatToolResults で必ず足すので、ここでは応答タグだけ落とす。
                // <tool_call> までまとめて消すと、同じラウンドの次のツールが実行されない。
                if (!parsed.hadTruncatedToolCall &&
                    (ToolCallTags.TOOL_RESPONSE_OPEN in roundOutputText ||
                        Regex("(?s)<\\|tool_response>").containsMatchIn(roundOutputText))
                ) {
                    Log.w(TAG, "Stripping model-authored <tool_response> (round=$toolRound session=$sessionId)")
                    roundOutputText = GgufToolCallParser.stripToolResponseBlocks(roundOutputText).trim()
                    parsed = GgufToolCallParser.parse(roundOutputText, isGemma4 = isGemma4)
                    if (toolRound > 1 && roundOutputText.isBlank()) {
                        emptyModelEchoDetected = true
                    }
                }

                // トークン切れ検知:
                //   モデルが <tool_call> を開いたのに JSON 引数の途中でトークン予算切れ/停止シーケンス
                //   にかかってしまったケース。以前はここで黙って break していたため、UI の
                //   インラインカードが Running のまま永久に残り、モデルも次ターンでも何が起きたのか
                //   分からない状態になっていた。強制的に </tool_call> (または Gemma 4 なら <tool_call|>) で
                //   タグを閉じ、失敗ステータスの ToolResultCard + <tool_response> を合成して
                //   モデルに戻すことで、モデルが「今の呼び出しは失敗した」と認識して自然に
                //   立て直せるようにする。
                val truncationDetected = parsed.hadTruncatedToolCall
                val closingTag = GgufToolCallParser.closingTagFor(parsed.truncatedTagIsGemma4)
                val normalizedRoundText = if (truncationDetected) {
                    // 本文末尾に閉じタグを補完して、DB / 履歴プロンプトのタグ整合を保つ。
                    // 行末の閉じタグの前後に改行を入れて、后続の <tool_response> と行境を分ける。
                    buildString {
                        append(roundOutputText)
                        if (!roundOutputText.endsWith("\n")) append("\n")
                        append(closingTag)
                        append("\n")
                    }
                } else {
                    // ストリップ済みの roundOutputText を使う。roundText (生出力) だと
                    // 2 ラウンド目のモデル代行 <tool_response> が最終本文に残る。
                    roundOutputText
                }

                // インライン表示対応: <tool_call> タグは本文に保持したまま
                // sanitize する。UI 側で GgufToolCallParser.parseSegments() を使って
                // セグメント化し、タグの位置でカードをインライン描画するため。
                if (normalizedRoundText.isNotBlank()) {
                    fullAnswer.append(
                        Gemma4ThinkingParser.sanitizeVisibleText(
                            normalizedRoundText,
                            preserveToolCallTags = true
                        )
                    )
                }

                // 初回ラウンド終了時: ストリーミング中にツールタグ確定待ちで保留した
                // バッファの残りを吐き出す。残りはツールコールタグの断片のはずなので、
                // タグを保持したまま追補する (大抵は空。不完全タグ時の本文救済)。
                if (toolRound == 1 && toolCallingEnabled && firstRoundBuffer.isNotEmpty()) {
                    val remainder = Gemma4ThinkingParser.sanitizeVisibleText(
                        firstRoundBuffer.toString(),
                        preserveToolCallTags = true
                    )
                    firstRoundBuffer.setLength(0)
                    if (remainder.isNotEmpty()) {
                        trySendBlocking(remainder)
                    }
                }
                if (toolRound > 1 && laterRoundBuffer.isNotEmpty()) {
                    // 未閉じのモデル代行 <tool_response> は捨てる。
                    laterRoundBuffer.setLength(0)
                }

                // 実行対象のツールもなく、トークン切れもなければ通常の回答としてループを抜ける。
                if (parsed.toolCalls.isEmpty() && !truncationDetected) {
                    if (emptyModelEchoDetected && toolResultCards.isNotEmpty()) {
                        if (toolRound < maxToolRounds) {
                            Log.w(TAG, "Empty model echo after tool response; retrying final answer " +
                                "(round=$toolRound session=$sessionId)")
                            continue
                        }
                        fullAnswer.append(buildToolResultFallback(toolResultCards))
                    }
                    break
                }
                if (cancelFlag.get()) {
                    break
                }
                val reachedToolCap = toolRound >= maxToolRounds
                if (reachedToolCap) {
                    Log.w(TAG, "Tool call loop hit max rounds; executing this round then forcing a final answer session=$sessionId")
                }

                if (parsed.toolCalls.isNotEmpty()) {
                    trySendBlocking(
                        InferenceStreamProtocol.encodeToolCallChunk(parsed.toolCalls.map { it.name })
                    )
                }
                val toolResults = mutableListOf<Pair<ToolCall, ToolExecutionResult>>()
                for (toolCall in parsed.toolCalls) {
                    // Bug fix (ツール結果がモデルに届かない):
                    //   execute が例外を投げるとループが中断し、以降のツールも
                    //   formatToolResults への結果も欠落する。失敗結果を合成して
                    //   モデルに必ず戻す。
                    val result = try {
                        toolExecutor.execute(toolCall)
                    } catch (e: Exception) {
                        Log.e(TAG, "Tool execution error: ${toolCall.name}", e)
                        ToolExecutionResult(
                            success = false,
                            payload = mapOf(
                                "success" to false,
                                "error" to (e.message ?: e.javaClass.simpleName)
                            )
                        )
                    }
                    toolResults.add(toolCall to result)
                    val status = if (result.success) "success" else "error"
                    trySendBlocking(InferenceStreamProtocol.encodeToolResultChunk(toolCall.name, status))
                    synchronized(toolResultCards) {
                        toolResultCards.add(
                            ToolResultCard(
                                toolName = toolCall.name.lowercase(),
                                success = result.success,
                                payload = anyToJsonElementMap(result.payload)
                            )
                        )
                    }
                }

                // トークン切れの失敗カードを合成して UI / モデル双方に通知する。
                //   UI: toolResultCards に success=false カードを追加
                //   モデル: <tool_response> として currentPrompt / fullAnswer に埋め込み、
                //     「前回のツール呼び出しはトークン予算不足で中断した」ことを伝える。
                val truncatedResponseBlock = if (truncationDetected) {
                    val card = GgufToolCallParser.buildTruncatedFailureCard(parsed.truncatedToolName)
                    synchronized(toolResultCards) { toolResultCards.add(card) }
                    trySendBlocking(InferenceStreamProtocol.encodeToolResultChunk(card.toolName, "error"))
                    Log.w(
                        TAG,
                        "Tool call truncated (token budget exhausted): name=${parsed.truncatedToolName} " +
                            "gemma4=${parsed.truncatedTagIsGemma4} session=$sessionId round=$toolRound"
                    )
                    GgufToolCallParser.formatTruncatedFailureResponse(parsed.truncatedToolName)
                } else {
                    ""
                }

                // バグ修正 (tool_response が履歴コンテキストに入らない):
                //   本文には `<tool_call>...</tool_call>` だけが残っており、対応する `<tool_response>`
                //   タグはモデルへの次ラウンド入力 (currentPrompt) にしか入らないため、DB に保存される
                //   assistant.content を次ターンのプロンプトへ再構築した際に「モデルがどのツールを呼んで
                //   何が返ったか」の対応関係が完全に失われる。同じ formatToolResults を fullAnswer にも埋め込むことで、
                //   タグごと保存され・UI の InlineToolCallCard は依然として展開時に `card.payload` を見て
                //   result を描画できるので見た目は変わらない。
                val toolResponseBlock = buildString {
                    // モデル側の <tool_response> は上で除去済み。実行結果は常に足す。
                    // ここをスキップすると、履歴に残るのはリクエストの写しだけになる。
                    append(GgufToolCallParser.formatToolResults(toolResults, isGemma4 = isGemma4))
                    append(truncatedResponseBlock)
                }
                if (toolResponseBlock.isNotEmpty()) {
                    fullAnswer.append(toolResponseBlock)
                }

                if (toolResultCards.isNotEmpty()) {
                    val toolResultsJson = ToolResultCard.listToJsonArray(toolResultCards)
                    trySendBlocking(InferenceStreamProtocol.encodeToolResults(toolResultsJson))
                    trySendBlocking(
                        InferenceStreamProtocol.encodeExecutedToolsList(
                            toolResultCards.map { it.toolName }.distinct()
                        )
                    )
                }

                // バグ修正 (ツールの返り値がモデルに届かず応答が壊れる):
                //   <tool_call> 生テキストへの素結合ではチャットテンプレートのターン区切りが
                //   無く、モデルが <tool_response> を自分で再生成して本物の結果を無視していた。
                //   toolCallTurnText() で assistant ターン終端 (+ Gemma4 では user ターン開始) を
                //   明示してから <tool_response> を連結する。
                // 次ラウンド用プロンプトは「これまでの全履歴 + 今回の assistant ターン終端 + tool_response」を積む。
                // 以前は毎回 original prompt から作り直していたため、2 周目以降で前のツール結果が消えて
                // モデルがツールを続けられず 1 回で止まって見えていた。
                currentPrompt = buildString {
                    append(currentPrompt)
                    append(
                        GgufToolCallParser.toolCallTurnText(
                            Gemma4ThinkingParser.stripThinkingForModelPrompt(normalizedRoundText),
                            isGemma4 = isGemma4
                        )
                    )
                    append(toolResponseBlock)
                }
                withContext(Dispatchers.IO) {
                    ctx.clearKvCache()
                }
                lastSessionId = null

                // 上限到達時はツールをこれ以上回さず、結果を踏まえた最終文を1回だけ生成する。
                // 以前は break のみで本文が空のまま応答が止まっていた。
                if (reachedToolCap) {
                    if (cancelFlag.get() || !isActive) break
                    val finalRoundText = generateRound(
                        ctx = ctx,
                        sessionId = sessionId,
                        prompt = currentPrompt,
                        config = normalized,
                        isFirstRound = false,
                        emitChunk = { _ -> },
                        emitControl = { control ->
                            if (control.isNotEmpty()) trySendBlocking(control)
                        },
                        images = images,
                        audioClips = audioClips
                    )
                    var finalText = GgufToolCallParser.stripToolResponseBlocks(finalRoundText).trim()
                    finalText = finalText
                        .replace(Regex("(?s)<tool_call>.*?</tool_call>"), "")
                        .replace(Regex("(?s)<\\|tool_call>.*?<tool_call\\|>"), "")
                        .replace(Regex("(?s)<tool_call>.*$"), "")
                        .replace(Regex("(?s)<\\|tool_call>.*$"), "")
                        .trim()
                    val toAppend = if (finalText.isNotBlank()) {
                        finalText
                    } else if (toolResultCards.isNotEmpty()) {
                        buildToolResultFallback(toolResultCards)
                    } else {
                        ""
                    }
                    if (toAppend.isNotEmpty()) {
                        fullAnswer.append(toAppend)
                        trySendBlocking(toAppend)
                    }
                    trySendBlocking(InferenceStreamProtocol.encodeToolRoundLimit(maxToolRounds))
                    fullAnswer.append(InferenceStreamProtocol.contentMarkerForToolRoundLimit(maxToolRounds))
                    break
                }
            }

            if (toolResultCards.isNotEmpty()) {
                val toolResultsJson = ToolResultCard.listToJsonArray(toolResultCards)
                trySendBlocking(InferenceStreamProtocol.encodeToolResults(toolResultsJson))
                trySendBlocking(
                    InferenceStreamProtocol.encodeExecutedToolsList(
                        toolResultCards.map { it.toolName }.distinct()
                    )
                )
            }

            // ネイティブ timings から t/s を送出 (UI 表示用)。
            // トークン数・時間ともに llama.cpp が測っているため、
            // Kotlin 側の概算よりも正確。
            runCatching {
                ctx.getLastTimings()?.decodeTokensPerSecond?.let { tps ->
                    if (tps > 0f) trySendBlocking(InferenceStreamProtocol.encodeTps(tps))
                }
            }.onFailure { Log.w(TAG, "emit TPS failed", it) }

            trySendBlocking(
                InferenceStreamProtocol.encodeFinal(
                    Gemma4ThinkingParser.sanitizeVisibleText(
                        fullAnswer.toString(),
                        preserveToolCallTags = toolCallingEnabled
                    )
                )
            )
            close()
        } catch (t: Throwable) {
            if (t is CancellationException) {
                // キャンセル時も可能なら timings を送出しておく
                runCatching {
                    llamaCppCtx?.getLastTimings()?.decodeTokensPerSecond?.let { tps ->
                        if (tps > 0f) trySendBlocking(InferenceStreamProtocol.encodeTps(tps))
                    }
                }
                // キャンセル時も final を送出（LiteRT 側と同じ挙動）
                trySendBlocking(InferenceStreamProtocol.encodeFinal(""))
                close()
            } else {
                Log.e(TAG, "GGUF inference error: session=$sessionId", t)
                close(if (t is Exception) t else RuntimeException(t))
            }
        } finally {
            // 本来の終了処理が起きないバグ修正:
            //   以前は endInference() が try ブロックの正常パスにしか置かれておらず、
            //   キャンセル例外や他の例外で抹けると PerformanceMonitor の
            //   activeMetrics にセッションが残留し、以降の推論で
            //   getLastCompletedTokenCount() が間違ったセッションの値を
            //   返して、ChatViewModel 側の t/s 計算がずれる。
            //   finally に移して必ず 1 回呼ぶ。
            runCatching {
                val metrics = PerformanceMonitor.endInference(sessionId)
                if (metrics != null) {
                    Log.i(TAG, "Performance: ${metrics.toLogString()}")
                }
            }.onFailure { Log.w(TAG, "endInference failed", it) }
            releaseInferenceMutex()
        }

        awaitClose {
            Log.d(TAG, "awaitClose: session=$sessionId")
            cancelFlag.set(true)
            // Flow が消費側からキャンセルされたとき（ストップボタン等）も
            // ネイティブの blocking JNI 呼び出しを即座に脱出させる。
            runCatching { llamaCppCtx?.interrupt() }
                .onFailure { Log.w(TAG, "awaitClose interrupt() failed", it) }
        }
    }.flowOn(Dispatchers.IO)

    // ─── ユーティリティ ──────────────────────────────────────────

    override suspend fun isAvailable(): Boolean = llamaCppCtx?.isValid == true

    // ---- 初回ラウンド ストリーミング補助 (ツールタグのリアルタイム除去) ----

    /**
     * 初回ラウンドの生出力バッファから、UI に流せるテキストを取り出す。
     *
     * ツールコールはモデルが開始タグを生成した時点から UI に渡す。UI 側の
     * `parseSegments()` が未完タグを PENDING としてカード化するため、ツール名や
     * 引数がまだ揃っていない段階でも生成中カードを表示できる。タグの接頭辞だけは
     * ツールタグではない本文として表示しないよう、完全一致まで保留する。
     */
    private fun StringBuilder.drainFirstRoundVisible(): String {
        val text = toString()
        val tagOpenIdx = indexOfToolCallTagStart(text)
        if (tagOpenIdx >= 0) {
            // 開始タグ以降も流して、UI の PENDING カードを即時表示する。
            // 送出済みの本文を残さないよう、バッファ全体を一度だけ消費する。
            delete(0, text.length)
            return text
        }
        // タグ未出現: 末尾がタグの接頭辞途中なら、その分だけ保留して残りを流す。
        val holdback = holdbackPartialTagPrefix(
            text,
            listOf(ToolCallTags.TOOL_CALL_OPEN, ToolCallTags.GEMMA4_TOOL_CALL_OPEN)
        )
        delete(0, text.length - holdback)
        return text.dropLast(holdback)
    }

    /**
     * 2 ラウンド目以降: 完了した `<tool_response>` は捨て、未閉じブロックはバッファに残す。
     * プレフィックス途中 (`<tool_res…`) も保留し、本文だけを UI へ流す。
     */
    private fun StringBuilder.drainLaterRoundVisible(): String {
        val afterComplete = GgufToolCallParser.stripCompleteToolResponseBlocks(toString())
        val openIdx = indexOfToolResponseTagStart(afterComplete)
        val beforeOpen: String
        val unclosed: String
        if (openIdx >= 0) {
            beforeOpen = afterComplete.substring(0, openIdx)
            unclosed = afterComplete.substring(openIdx)
        } else {
            beforeOpen = afterComplete
            unclosed = ""
        }
        val holdback = holdbackPartialTagPrefix(
            beforeOpen,
            listOf(ToolCallTags.TOOL_RESPONSE_OPEN, "<|tool_response>")
        )
        val visible = beforeOpen.dropLast(holdback)
        val keepPrefix = beforeOpen.takeLast(holdback)
        setLength(0)
        append(keepPrefix)
        append(unclosed)
        return visible
    }

    private fun indexOfToolResponseTagStart(text: String): Int {
        val generic = text.indexOf(ToolCallTags.TOOL_RESPONSE_OPEN)
        val gemma4 = text.indexOf("<|tool_response>")
        return when {
            generic < 0 -> gemma4
            gemma4 < 0 -> generic
            else -> minOf(generic, gemma4)
        }
    }

    /** バッファ内の先頭に最も近いツールコール開始タグ位置。無ければ -1。 */
    private fun indexOfToolCallTagStart(text: String): Int {
        val generic = text.indexOf(ToolCallTags.TOOL_CALL_OPEN)
        val gemma4 = text.indexOf(ToolCallTags.GEMMA4_TOOL_CALL_OPEN)
        return when {
            generic < 0 -> gemma4
            gemma4 < 0 -> generic
            else -> minOf(generic, gemma4)
        }
    }

    /** startIdx 以降で最初に完結するツールコール閉じタグの「直後」位置。未完なら -1。 */
    private fun indexOfToolCallTagEnd(text: String, startIdx: Int): Int {
        val genericClose = text.indexOf(ToolCallTags.TOOL_CALL_CLOSE, startIdx)
        val gemma4Close = text.indexOf(ToolCallTags.GEMMA4_TOOL_CALL_CLOSE, startIdx)
        return when {
            genericClose < 0 && gemma4Close < 0 -> -1
            genericClose < 0 -> gemma4Close + ToolCallTags.GEMMA4_TOOL_CALL_CLOSE.length
            gemma4Close < 0 -> genericClose + ToolCallTags.TOOL_CALL_CLOSE.length
            genericClose < gemma4Close -> genericClose + ToolCallTags.TOOL_CALL_CLOSE.length
            else -> gemma4Close + ToolCallTags.GEMMA4_TOOL_CALL_CLOSE.length
        }
    }

    /** 末尾が指定タグの接頭辞の途中で終わっている場合の保留文字数。 */
    private fun holdbackPartialTagPrefix(text: String, tags: List<String>): Int {
        var hold = 0
        for (tag in tags) {
            val max = minOf(tag.length - 1, text.length)
            for (k in max downTo 1) {
                if (text.endsWith(tag.substring(0, k))) {
                    if (k > hold) hold = k
                    break
                }
            }
        }
        return hold
    }

    private suspend fun generateRound(
        ctx: LlamaCppContext,
        sessionId: Long,
        prompt: String,
        config: InferenceConfig,
        isFirstRound: Boolean,
        emitChunk: (String) -> Unit,
        emitControl: (String) -> Unit = {},
        images: List<Bitmap>,
        audioClips: List<ByteArray>
    ): String = withContext(Dispatchers.IO) {
        if (isFirstRound) {
            PerformanceMonitor.startInference(sessionId, config.backendType, 0)
        }

        val stopSequences = effectiveStopSequences(config)
        val nativeSettings = resolveNativeGenerationSettings(ctx.modelPath, config, appContext)
        val maxTokens = config.maxTokens.coerceAtMost(nativeSettings.maxTokensCap)

        Log.d(TAG, "generateRound: maxTokens=$maxTokens, temperature=${config.temperature}, topP=${config.topP}, topK=${config.maxTopK}")

        // 画像を一時ファイルに保存
        // 設定のリサイズ上限（長辺）を使用。0 のときはリサイズしない。
        // アスペクト比は維持する。
        val resizeMaxDim = com.nezumi_ai.utils.PreferencesHelper.getLlamaCppImageResizeMaxDim(appContext)
        val imagePaths = if (images.isNotEmpty()) {
            images.mapIndexed { index, bitmap ->
                val tempFile = File(appContext.cacheDir, "temp_img_${System.currentTimeMillis()}_$index.png")
                val software = if (bitmap.config == Bitmap.Config.HARDWARE) {
                    bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
                } else {
                    bitmap
                }
                // 設定値が 0 より大きいときのみ、長辺をその値以下に縮小（アスペクト比維持）
                val scaled = if (resizeMaxDim > 0 && (software.width > resizeMaxDim || software.height > resizeMaxDim)) {
                    val scale = resizeMaxDim.toFloat() / maxOf(software.width, software.height)
                    val w = (software.width * scale).toInt().coerceAtLeast(1)
                    val h = (software.height * scale).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(software, w, h, true)
                } else {
                    software
                }
                tempFile.outputStream().use { out ->
                    scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                if (scaled !== software) scaled.recycle()
                if (software !== bitmap) software.recycle()
                tempFile.absolutePath
            }
        } else {
            emptyList()
        }

        // 音声を一時 WAV ファイルに保存。
        //
        // 非対応モデルでは明示的に拒否する。mtmd 内部でも audio 非対応時は
        // bitmap 生成に失敗するが、ここで事前に弾くことで「音声を捨てて
        // テキストだけ回答する」誤動作を防ぎ、ユーザーへ原因を伝えられる。
        val audioPaths = if (audioClips.isNotEmpty()) {
            if (!ctx.isAudioSupported) {
                imagePaths.forEach { File(it).delete() }
                throw IllegalStateException(
                    "Audio input is not supported by this model (GGUF backend). " +
                        "Load a model with an audio-capable mmproj."
                )
            }
            audioClips.mapIndexedNotNull { index, clip ->
                // 任意 codec (m4a/aac/mp3/ogg 等) を 16-bit PCM WAV へデコード。
                // リサンプルはネイティブ (miniaudio) が行うため、ここでは
                // decode + WAV 化のみを行う軽量ヘルパーを使う。
                val wavBytes = LlmMultimodalAudioHelper.decodeToPcmWav(appContext, clip)
                if (wavBytes == null || wavBytes.isEmpty()) {
                    Log.w(TAG, "generateRound: audio decode failed at index=$index; skipping")
                    null
                } else {
                    val tempFile = File(appContext.cacheDir, "temp_audio_${System.currentTimeMillis()}_$index.wav")
                    tempFile.outputStream().use { it.write(wavBytes) }
                    tempFile.absolutePath
                }
            }
        } else {
            emptyList()
        }

        // 画像 + 音声を 1 本の mediaPaths にまとめる。
        // libmtmd 側でファイル内容から画像/音声が自動ルーティングされる。
        val mediaPaths = (imagePaths + audioPaths).toTypedArray()

        // 推論実行（ブロッキング呼び出し）
        //
        // ストリーミング対応:
        //   nativeComplete() / nativeCompleteWithMedia() は JNI レベルでは
        //   blocking だが、内部で sendToken() を介して 1 トークンずつ
        //   token_callback を呼んでくれる。ここで onToken ラムダを渡すと
        //   各トークンがそのまま emitChunk() に流れるため、UI 側は
        //   推論完了を待たずにリアルタイムで応答を表示できる。
        //
        //   以前はコールバックを設定せず、推論完了後に result 文字列を
        //   CHUNK_SIZE 単位で疑似ストリーム化していたため、特に画像入力時は
        //   何分もの間 UI がフリーズして見えていた (= リアルタイム応答が
        //   出力されないバグ)。コールバック経由に切り替えたので、戻り値の
        //   result はもう UI には流さない。
        Log.d(TAG, "generateRound: Starting inference, imagePaths.size=${imagePaths.size}, audioPaths.size=${audioPaths.size}, prompt.length=${prompt.length}")
        if (imagePaths.isNotEmpty() || audioPaths.isNotEmpty()) {
            val markerCount = Regex("<__media__>").findAll(prompt).count()
            val first = prompt.indexOf("<__media__>")
            val excerpt = if (first >= 0) {
                val from = (first - 40).coerceAtLeast(0)
                val to = (first + "<__media__>".length + 40).coerceAtMost(prompt.length)
                prompt.substring(from, to).replace('\n', '↵')
            } else {
                ""
            }
            Log.i(
                TAG,
                "generateRound MEDIA: images=${imagePaths.size} audio=${audioPaths.size} " +
                    "markers=$markerCount im_start=${prompt.contains("<|im_start|>")} " +
                    "start_of_turn=${prompt.contains("<start_of_turn>")} " +
                    "header_id=${prompt.contains("<|start_header_id|>")}" +
                    if (excerpt.isNotEmpty()) " excerpt='$excerpt'" else " (no <__media__> in prompt)"
            )
            if (markerCount != imagePaths.size + audioPaths.size) {
                Log.w(
                    TAG,
                    "generateRound MEDIA: marker/media count mismatch markers=$markerCount " +
                        "media=${imagePaths.size + audioPaths.size}"
                )
            }
        }
        // t/s (トークン/秒) が表示されないバグ修正:
        //   以前は streamCallback から PerformanceMonitor.recordToken() を
        //   一切呼んでいなかったため、totalTokens がずっと 0 のままだった。
        //   ChatViewModel 側は manager.getLastGenerationTokenCount() の値で
        //   t/s を計算しているため、トークン数が 0 だと計算結果が
        //   null になり、MessageAdapter で "t/s" ラベルが表示されない。
        //   ストリーミングコールバックでトークンをカウントするようにした。
        val streamCallback: (String) -> Unit = { token ->
            if (isActive && token.isNotEmpty()) {
                PerformanceMonitor.recordToken(sessionId)
                emitChunk(token)
            }
        }
        val result = try {
            if (mediaPaths.isNotEmpty()) {
                ctx.setTokenCallback(streamCallback)
                // 進捗は :gguf プロセス内の MediaTokenProgress だけでなく、
                // ストリーム経由でメインプロセスへ転送する（UI が別プロセスのため）。
                val emitProgress = { stage: String, tokens: Int, tps: Float ->
                    MediaTokenProgress.update(stage, tokens, tps)
                    emitControl(InferenceStreamProtocol.encodeMediaProgress(stage, tokens, tps))
                }
                emitProgress("トークン読込処理", 0, 0f)
                ctx.setMediaProgressCallback { stage, tokens, _, tps ->
                    emitProgress(stage, tokens, tps)
                }
                try {
                    ctx.completeWithMedia(
                        prompt = prompt,
                        nPredict = maxTokens,
                        temperature = config.temperature,
                        topP = config.topP,
                        topK = config.maxTopK,
                        repeatPenalty = PreferencesHelper.getLlamaCppRepeatPenalty(appContext),
                        stopWords = stopSequences.toTypedArray(),
                        mediaPaths = mediaPaths
                    )
                } finally {
                    ctx.setTokenCallback(null)
                    ctx.setMediaProgressCallback(null)
                    MediaTokenProgress.clear()
                    // メイン側にもクリアを通知
                    emitControl(InferenceStreamProtocol.encodeMediaProgress("", 0, 0f))
                }
            } else {
                ctx.setTokenCallback(streamCallback)
                try {
                    ctx.complete(
                        prompt = prompt,
                        nPredict = maxTokens,
                        temperature = config.temperature,
                        topP = config.topP,
                        topK = config.maxTopK,
                        repeatPenalty = PreferencesHelper.getLlamaCppRepeatPenalty(appContext),
                        stopWords = stopSequences.toTypedArray()
                    )
                } finally {
                    // 古いラムダが次ラウンドに残らないよう確実にクリア。
                    ctx.setTokenCallback(null)
                }
            }
        } finally {
            // 一時ファイルを削除（例外/キャンセル時にも必ず実行）
            imagePaths.forEach { File(it).delete() }
            audioPaths.forEach { File(it).delete() }
        }
        Log.d(TAG, "generateRound: Inference completed, result.length=${result.length}")

        result
    }

    private fun buildToolResultFallback(cards: List<ToolResultCard>): String {
        val details = cards.joinToString("\n") { card ->
            val payload = card.payload.entries.joinToString(", ") { (key, value) ->
                "$key=$value"
            }
            val status = if (card.success) "success" else "error"
            "${card.toolName} ($status): $payload"
        }
        return "Tool result:\n$details"
    }

    private fun anyToJsonElementMap(values: Map<String, Any?>): Map<String, JsonElement> {
        return values.entries.associate { (key, value) ->
            key to anyToJsonElement(value)
        }
    }

    private fun anyToJsonElement(value: Any?): JsonElement {
        return when (value) {
            null -> JsonNull
            is JsonElement -> value
            is Boolean -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is String -> JsonPrimitive(value)
            is Map<*, *> -> {
                val obj = value.entries.mapNotNull { (k, v) ->
                    val key = k?.toString() ?: return@mapNotNull null
                    key to anyToJsonElement(v)
                }.toMap()
                JsonObject(obj)
            }
            is List<*> -> {
                val elements = value.map { anyToJsonElement(it) }
                kotlinx.serialization.json.JsonArray(elements)
            }
            else -> JsonPrimitive(value.toString())
        }
    }


    private fun releaseInferenceMutex() {
        if (inferenceMutexHeld.compareAndSet(true, false)) {
            inferenceMutex.unlock()
        } else {
            Log.w(TAG, "releaseInferenceMutex: double-release guard triggered")
        }
    }

    /**
     * modelName から File を解決する。
     * "*.gguf" で終わる絶対パスはそのまま使用する。
     * それ以外は今後 ModelFileManager に統合する想定。
     */
    private fun resolveModelFile(modelName: String): File? {
        // 絶対パスで .gguf ファイルが指定された場合
        if (modelName.endsWith(".gguf", ignoreCase = true) && modelName.startsWith("/")) {
            val f = File(modelName)
            if (f.exists() && f.canRead()) return f
            // パスが変わっていてもファイル名が同じなら imported から探す
            val byName = findImportedGgufByName(f.name)
            if (byName != null) return byName
            return null
        }
        // ファイル名だけ渡された場合も imported から解決を試みる
        if (modelName.endsWith(".gguf", ignoreCase = true)) {
            val byName = findImportedGgufByName(File(modelName).name)
            if (byName != null) return byName
        }
        // TODO: ModelFileManager に GGUF エントリを追加後、ここで解決する
        Log.w(TAG, "resolveModelFile: unsupported modelName format: $modelName")
        return null
    }

    private fun findImportedGgufByName(fileName: String): File? {
        if (fileName.isBlank()) return null
        val importedDir = File(appContext.filesDir, "models/imported")
        return importedDir.listFiles()?.firstOrNull { file ->
            file.isFile && file.name.equals(fileName, ignoreCase = true) && file.canRead()
        }
    }

    private fun hasGgufMagicHeader(file: File): Boolean {
        return try {
            val header = ByteArray(4)
            file.inputStream().use { it.read(header) }
            header[0] == 'G'.code.toByte() &&
                header[1] == 'G'.code.toByte() &&
                header[2] == 'U'.code.toByte() &&
                header[3] == 'F'.code.toByte()
        } catch (e: Exception) {
            Log.w(TAG, "hasGgufMagicHeader: failed to read header for ${file.absolutePath}", e)
            false
        }
    }
}