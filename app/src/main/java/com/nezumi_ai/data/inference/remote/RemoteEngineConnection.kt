package com.nezumi_ai.data.inference.remote

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 別プロセスの推論サービス (:gguf / :litert) との bind/unbind・強制終了・再接続を
 * 共通化した接続マネージャ。
 *
 * RemoteGgufInferenceEngine / RemoteLiteRtInferenceEngine の両アダプタから
 * 利用する。コード重複を避けるため、プロセス間で対称な終了ロジックはここに集約する。
 *
 * スレッド方針:
 * - 公開 suspend メソッドは呼び出し側のコンテキストで動く
 * - Binder 呼び出しでブロックするものは [withContext] (Dispatchers.IO) 内で実行
 * - [getEngineStatus] / [isAvailable] 等の同期 getter は [runBlocking] でラップする
 *   (AIInferenceEngine にはない「同期型」アクセサの互換実装のため)
 */
class RemoteEngineProcessDiedException(
    message: String,
    val likelyOutOfMemory: Boolean = false
) : RuntimeException(message)

class RemoteEngineConnection(
    private val context: Context,
    private val serviceComponent: ComponentName,
    private val tag: String
) {
    private val bindMutex = Mutex()

    @Volatile
    private var engine: IRemoteInferenceEngine? = null

    @Volatile
    private var connection: ServiceConnection? = null

    /**
     * bind が成功するまでの間、onServiceConnected を待つための Deferred。
     * null の間は未接続。
     */
    @Volatile
    private var boundDeferred: CompletableDeferred<IRemoteInferenceEngine>? = null

    @Volatile
    private var pendingResult: CompletableDeferred<Result<Unit>>? = null

    // Bug fix(#generation-hang-on-process-death): onServiceDisconnected /
    //   onBindingDied は従来 pendingResult (loadModel/unloadModel 専用) にしか
    //   通知していなかった。generate 中の callbackFlow (Remote*InferenceEngine の
    //   inferenceInternal) はリモートからの onToken/onComplete/onError だけを
    //   頼りに完了を待っており、子プロセス (:gguf / :litert) が死ぬと
    //   これらのコールバックが一切来ないため close() されずハングしたまま
    //   「生成中」表示が固まっていた。プロセス切断イベントを SharedFlow で
    //   ブロードキャストし、進行中の callbackFlow がそれを購読して自ら
    //   close() できるようにする。
    private val _processDied = MutableSharedFlow<RemoteEngineProcessDiedException>(
        replay = 0,
        extraBufferCapacity = 8
    )
    val processDied: SharedFlow<RemoteEngineProcessDiedException> = _processDied.asSharedFlow()

    @Volatile
    private var lastKnownPid: Int = -1

    /**
     * loop recovery 用に直近死亡した pid を保持する。onServiceDisconnected /
     * onBindingDied で lastKnownPid が -1 に戻された後も、kill 対象を
     * 特定できるようにするため。
     */
    @Volatile
    private var lastDeadPid: Int = -1

    // ─── クラッシュループ検知 ────────────────────────────────────
    // 短時間に bind 失敗/切断が連続する場合、mem-pressure 等で OS が
    // プロセス起動→即kill を繰り返している「クラッシュループ」とみなし、
    // 一度明示的にプロセスを叩き切ってから re-bind することで復帰を試みる。
    private val failureTimestampsMs = java.util.concurrent.CopyOnWriteArrayList<Long>()

    private fun recordConnectionFailureAndCheckLoop(): Boolean {
        val now = System.currentTimeMillis()
        failureTimestampsMs.add(now)
        // ウィンドウ外の古い記録は掃除する
        failureTimestampsMs.removeAll { now - it > LOOP_DETECTION_WINDOW_MS }
        val isLooping = failureTimestampsMs.size >= LOOP_DETECTION_THRESHOLD_COUNT
        if (isLooping) {
            Log.w(
                tag,
                "detected crash loop: ${failureTimestampsMs.size} connection failures " +
                    "within ${LOOP_DETECTION_WINDOW_MS}ms"
            )
        }
        return isLooping
    }

    private fun resetLoopDetection() {
        failureTimestampsMs.clear()
    }

    val isBound: Boolean
        get() = engine != null

    /**
     * サービスへ bind し、[IRemoteInferenceEngine] を返す。
     * 既に接続済みなら既存の engine をそのまま返す。
     *
     * クラッシュループ (短時間に bind 失敗/切断が連続) を検知した場合は、
     * bind の前に一度 :gguf/:litert プロセスを強制終了してから bind し直す。
     * ハングしたプロセスや、OS の restart backoff に阻まれた半端な状態から
     * 抜け出すための保険。
     *
     * @throws DeadObjectException サービス側プロセスが死亡していて bind に失敗した場合
     */
    suspend fun getService(): IRemoteInferenceEngine = bindMutex.withLock {
        engine?.let { return it }

        if (recordConnectionFailureAndCheckLoop()) {
            Log.w(tag, "attempting recovery from crash loop: killing stale process before rebind")
            killStaleProcessForLoopRecovery()
            resetLoopDetection()
        }

        val deferred = CompletableDeferred<IRemoteInferenceEngine>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val e = IRemoteInferenceEngine.Stub.asInterface(service)
                if (e == null) {
                    deferred.completeExceptionally(
                        IllegalStateException("$tag: failed to cast binder to IRemoteInferenceEngine")
                    )
                    return
                }
                engine = e
                lastKnownPid = runCatching { e.remotePid }.getOrDefault(-1)
                Log.i(tag, "ANALYZE|iso|event=service_connected|pid=$lastKnownPid")
                resetLoopDetection()
                deferred.complete(e)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                val deadPid = lastKnownPid
                val likelyOutOfMemory = wasProcessKilledForLowMemory(deadPid)
                Log.w(
                    tag,
                    "ANALYZE|iso|event=service_disconnected|lastPid=$deadPid|likelyOom=$likelyOutOfMemory"
                )
                if (deadPid > 0) lastDeadPid = deadPid
                engine = null
                lastKnownPid = -1
                recordConnectionFailureAndCheckLoop()
                val ex = RemoteEngineProcessDiedException(
                    "$tag: remote engine process disconnected",
                    likelyOutOfMemory
                )
                failPendingResult(ex)
                _processDied.tryEmit(ex)
            }

            override fun onBindingDied(name: ComponentName?) {
                Log.w(tag, "ANALYZE|iso|event=binding_died|lastPid=$lastKnownPid")
                val likelyOutOfMemory = wasProcessKilledForLowMemory(lastKnownPid)
                if (lastKnownPid > 0) lastDeadPid = lastKnownPid
                engine = null
                lastKnownPid = -1
                recordConnectionFailureAndCheckLoop()
                val ex = RemoteEngineProcessDiedException(
                    "$tag: remote engine binding died",
                    likelyOutOfMemory
                )
                failPendingResult(ex)
                _processDied.tryEmit(ex)
            }

            override fun onNullBinding(name: ComponentName?) {
                deferred.completeExceptionally(
                    IllegalStateException("$tag: onNullBinding (service returned null IBinder)")
                )
            }
        }

        val intent = Intent().setComponent(serviceComponent)
        val ok = context.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        if (!ok) {
            context.unbindService(conn)
            recordConnectionFailureAndCheckLoop()
            throw IllegalStateException("$tag: bindService returned false for $serviceComponent")
        }

        connection = conn
        boundDeferred = deferred

        return try {
            withTimeout(BIND_TIMEOUT_MS) { deferred.await() }
        } catch (t: Throwable) {
            // タイムアウト等: bind だけは残っているので後始末する
            runCatching { context.unbindService(conn) }
            connection = null
            boundDeferred = null
            recordConnectionFailureAndCheckLoop()
            throw t
        }
    }

    /**
     * 現在接続中の [IRemoteInferenceEngine] を返す。未接続なら bind する。
     */
    private suspend fun requireService(): IRemoteInferenceEngine = getService()

    /**
     * サービスから切断する。プロセス自体は生かしたまま。
     * プロセスも終了させたい場合は [shutdownProcess] を使うこと。
     */
    suspend fun disconnect() = bindMutex.withLock {
        val conn = connection ?: return@withLock
        engine = null
        connection = null
        boundDeferred = null
        lastKnownPid = -1
        runCatching { context.unbindService(conn) }
            .onFailure { Log.w(tag, "unbindService failed", it) }
        Log.i(tag, "disconnected")
    }

    /**
     * 接続先プロセスを強制終了する (計画書 5.4 / 5.5)。
     *
     * 手順:
     *  1. まずサービスに requestProcessExit() を送り、プロセス自身に
     *     「クリーンアップしてから killProcess(myPid())」を要求する (自殺方式)。
     *  2. 猶予時間待っても死亡しなければ、フォールバックとして
     *     こちら側から Process.killProcess(pid) を送る。
     *  3. 最後に unbind して参照をクリアする。
     *
     * これにより Vulkan / OpenCL / TFLite GPU delegate 等の
     * 「Kotlin/JNI 層では安全に解放できないネイティブ状態」を
     * OS のプロセス回収に委ねられる。
     */
    suspend fun shutdownProcess() {
        val currentEngine: IRemoteInferenceEngine?
        val pid: Int
        bindMutex.withLock {
            currentEngine = engine
            pid = lastKnownPid
        }

        if (currentEngine == null || pid <= 0) {
            Log.d(tag, "shutdownProcess: no active process (already dead or never bound)")
            disconnect()
            return
        }

        Log.i(tag, "shutdownProcess: requesting remote pid=$pid to exit")
        // 自殺要求は失敗しても先へ進む (既に死んでいる場合など)
        runCatching { currentEngine.requestProcessExit() }
            .onFailure { Log.w(tag, "requestProcessExit failed (process may already be dead)", it) }

        // 猶予: サービス側でアンロード+killProcess が走るのを待つ
        val exited = waitForProcessDeath(pid, SELF_KILL_GRACE_MS)
        if (!exited) {
            Log.w(tag, "remote pid=$pid did not exit within ${SELF_KILL_GRACE_MS}ms; sending killProcess")
            runCatching { Process.killProcess(pid) }
                .onFailure { Log.w(tag, "killProcess($pid) failed", it) }
            waitForProcessDeath(pid, FORCE_KILL_GRACE_MS)
        }

        disconnect()
        Log.i(tag, "shutdownProcess: completed for pid=$pid (selfExited=$exited)")
    }

    /**
     * クラッシュループ検知後のリカバリ処理。
     * 直近の pid が生存していればそれを強制 kill し、bind の残骸 (connection) も
     * 明示的に破棄しておく。OS 側の再起動バックオフ ("Rescheduling restart of
     * crashed service ... for mem-pressure-event") に阻まれて半端な状態が続く
     * ケースの解消を狙う。
     */
    private suspend fun killStaleProcessForLoopRecovery() {
        val pid = if (lastKnownPid > 0) lastKnownPid else lastDeadPid
        if (pid > 0 && isProcessAlive(pid)) {
            Log.w(tag, "loop recovery: killing stale process pid=$pid")
            runCatching { Process.killProcess(pid) }
                .onFailure { Log.w(tag, "loop recovery: killProcess($pid) failed", it) }
            waitForProcessDeath(pid, FORCE_KILL_GRACE_MS)
        }
        lastDeadPid = -1

        // bind の残骸が残っていれば剥がしておく。次の bindService 呼び出しで
        // クリーンな状態から onServiceConnected を待てるようにする。
        val staleConnection = connection
        if (staleConnection != null) {
            runCatching { context.unbindService(staleConnection) }
                .onFailure { Log.w(tag, "loop recovery: unbindService failed", it) }
        }
        engine = null
        connection = null
        boundDeferred = null
        lastKnownPid = -1

        // OS 側の "Rescheduling restart ... in 0ms" バックオフの連打とかち合わないよう、
        // 一呼吸だけ空けてから呼び出し元の bindService に進む。
        delay(LOOP_RECOVERY_SETTLE_MS)
    }

    private suspend fun waitForProcessDeath(pid: Int, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!isProcessAlive(pid)) return true
            delay(PROCESS_DEATH_POLL_MS)
        }
        return !isProcessAlive(pid)
    }

    private fun isProcessAlive(pid: Int): Boolean {
        if (pid <= 0) return false
        // Android 公開 API には「シグナル0で生存確認」相当が無いため、
        // /proc/<pid> の存在で判定する。同一 UID の自分のアプリのプロセスであれば
        // hidepid 環境でも参照できる。
        return runCatching { java.io.File("/proc/$pid").exists() }.getOrDefault(false)
    }

    // ─── AIInferenceEngine 相当の委譲メソッド ─────────────────────

    suspend fun loadModel(modelName: String, config: android.os.Bundle): Result<Unit> =
        withContext(Dispatchers.IO) {
            val service = requireService()
            val result = CompletableDeferred<Result<Unit>>()
            pendingResult = result
            try {
                EngineLoadLogHub.begin()
                service.loadModel(modelName, config, object : IRemoteResultCallback.Stub() {
                    override fun onSuccess() {
                        result.complete(Result.success(Unit))
                    }

                    override fun onError(message: String?) {
                        result.complete(
                            Result.failure(RuntimeException(message ?: "remote loadModel failed"))
                        )
                    }

                    override fun onProgress(line: String?) {
                        EngineLoadLogHub.note(line)
                    }
                })
                awaitLoadOrKill(result)
            } catch (t: Throwable) {
                handleRemoteException(t, "loadModel")
            } finally {
                EngineLoadLogHub.end()
                if (pendingResult === result) pendingResult = null
            }
        }.also { invalidateEngineStatusCache() }

    /**
     * ロード完了コールバックを待つ。エンジンログは見ない。
     * 定期的に ping を送り、最後の応答から [PreferencesHelper.getModelLoadTimeoutMs]
     * の間返ってこなければ hung とみなしてリモートプロセスを殺す。
     */
    private suspend fun awaitLoadOrKill(
        result: CompletableDeferred<Result<Unit>>
    ): Result<Unit> {
        val unresponsiveTimeoutMs = com.nezumi_ai.utils.PreferencesHelper
            .getModelLoadTimeoutMs(context).toLong()
        var lastPongAt = SystemClock.elapsedRealtime()
        while (true) {
            if (result.isCompleted) return result.await()
            val pid = lastKnownPid
            if (pid > 0 && !isProcessAlive(pid)) {
                val likelyOutOfMemory = wasProcessKilledForLowMemory(pid)
                return Result.failure(
                    RemoteEngineProcessDiedException(
                        "remote process died during loadModel",
                        likelyOutOfMemory
                    )
                )
            }
            val pingOk = pingRemoteProcess()
            val now = SystemClock.elapsedRealtime()
            if (pingOk) {
                lastPongAt = now
            } else if (now - lastPongAt >= unresponsiveTimeoutMs) {
                Log.w(
                    tag,
                    "loadModel: remote process unresponsive for ${now - lastPongAt}ms; killing"
                )
                runCatching { shutdownProcess() }
                    .onFailure { Log.w(tag, "loadModel unresponsive: shutdownProcess failed", it) }
                val likelyOutOfMemory = wasProcessKilledForLowMemory(pid)
                if (!result.isCompleted) {
                    result.complete(
                        Result.failure(
                            RemoteEngineProcessDiedException(
                                "loadModel: remote process unresponsive for ${unresponsiveTimeoutMs}ms",
                                likelyOutOfMemory
                            )
                        )
                    )
                }
                return result.await()
            }
            if (result.isCompleted) return result.await()
            delay(LOAD_PING_INTERVAL_MS)
        }
    }

    /** Binder 越しに ping。応答が [LOAD_PING_REPLY_TIMEOUT_MS] 以内に来なければ false。 */
    private suspend fun pingRemoteProcess(): Boolean {
        val remote = engine ?: return false
        return withTimeoutOrNull(LOAD_PING_REPLY_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                runCatching { remote.ping() == 1 }.getOrDefault(false)
            }
        } == true
    }

    suspend fun unloadModel(): Result<Unit> = withContext(Dispatchers.IO) {
        // 起動最適化 (#litert-lazy-start): 一度も bind されていない (＝一度も
        //   ロードされていない) プロセスに対する unload は no-op でよい。
        //   requireService() を呼ぶと不要な bindService が走ってしまう。
        if (!isBound) return@withContext Result.success(Unit)
        val service = requireService()
        val result = CompletableDeferred<Result<Unit>>()
        pendingResult = result
        try {
            service.unloadModel(object : IRemoteResultCallback.Stub() {
                override fun onSuccess() {
                    result.complete(Result.success(Unit))
                }

                override fun onError(message: String?) {
                    result.complete(
                        Result.failure(RuntimeException(message ?: "remote unloadModel failed"))
                    )
                }

                override fun onProgress(line: String?) = Unit
            })
            withTimeout(UNLOAD_TIMEOUT_MS) { result.await() }
        } catch (t: TimeoutCancellationException) {
            Log.w(tag, "unloadModel timed out; remote process may be unresponsive", t)
            Result.failure(
                IllegalStateException("unloadModel timed out; remote process may be unresponsive", t)
            )
        } catch (t: Throwable) {
            handleRemoteException(t, "unloadModel")
        } finally {
            if (pendingResult === result) pendingResult = null
        }
    }.also { invalidateEngineStatusCache() }

    suspend fun cancelInference() = withContext(Dispatchers.IO) {
        // 起動最適化 (#litert-lazy-start): このプロセスがまだ一度も bind されて
        //   いない (=一度もモデルロードされていない) なら、cancelInference は
        //   本質的に no-op のはず。にもかかわらず requireService() を呼ぶと
        //   bindService が走り、:litert プロセスを「使ってもいないのに」
        //   起動させてしまう (GGUF は getOrCreateGgufEngine() で遅延生成される
        //   ため同じ問題が起きない非対称があった)。未接続なら何もせず返す。
        if (!isBound) return@withContext

        // Bug fix(#session-switch-hang): cancelInference は AIDL 越しの同期 Binder
        //   呼び出し。LiteRT-LM がネイティブデッドロック (google-ai-edge/LiteRT-LM#2202
        //   等の既知バグ) に陥っていると、この呼び出し自体が無期限に返らず、
        //   呼び出し元の stopGenerationInternal() / setCurrentSession() ごと
        //   新規セッション作成やセッション切替がハングして見えていた。
        //   clearKvCacheIfLoadedSync と同様にタイムアウトを設け、応答が無くても
        //   後続処理 (セッション切替・画面遷移) を継続できるようにする。
        withTimeoutOrNull(2_000L) {
            runCatching { requireService().cancelInference() }
                .onFailure { Log.w(tag, "cancelInference failed", it) }
        } ?: Log.w(tag, "cancelInference timed out (2000ms); continuing")
        Unit
    }

    fun isAvailableSync(): Boolean {
        // 起動最適化 (#litert-lazy-start): 未接続なら bind せず false を返す。
        //   「使われていないエンジンは利用不可」で意味論的にも正しい。
        if (!isBound) return false
        return runBlocking(Dispatchers.IO) {
            runCatching { requireService().isAvailable }.getOrDefault(false)
        }
    }

    // Bug fix(#binder-thread-pool-starvation): getEngineStatus (AIDL code 7)
    // は同期 Binder 呼び出しで、ストリーミング中の _messages 再emit 等から
    // 集中して呼ばれるとリモートプロセスの Binder スレッドプール (15 本) を
    // 埋め尽くす。呼び出し側 (ChatViewModel) のスロットリングに加えて、
    // ここでも直近の結果を短時間キャッシュし、連打を吸収する。
    // メーター/TPS 表示は目安用途なので数秒程度の遅延は問題にならない。
    private val engineStatusCacheLock = Any()
    @Volatile private var cachedEngineStatus: android.os.Bundle? = null
    @Volatile private var cachedEngineStatusAtMs: Long = 0L

    fun getEngineStatusSync(): android.os.Bundle {
        // 起動最適化 (#litert-lazy-start): 未接続 (一度もロードされていない)
        //   エンジンに対する状態問い合わせは、bind を引き起こさず空の Bundle を
        //   返す。TPS/コンテキストメーター等の表示系がロード前に一瞬走っても
        //   :gguf / :litert プロセスを無駄に起動させないため。
        if (!isBound) return android.os.Bundle()
        val now = System.currentTimeMillis()
        synchronized(engineStatusCacheLock) {
            val cached = cachedEngineStatus
            if (cached != null && now - cachedEngineStatusAtMs < ENGINE_STATUS_CACHE_TTL_MS) {
                return cached
            }
        }
        val fresh = runBlocking(Dispatchers.IO) {
            runCatching { requireService().engineStatus }.getOrElse { android.os.Bundle() }
        }
        synchronized(engineStatusCacheLock) {
            cachedEngineStatus = fresh
            cachedEngineStatusAtMs = System.currentTimeMillis()
        }
        return fresh
    }

    /** モデル状態が変わったタイミングでステータスキャッシュを破棄する。 */
    private fun invalidateEngineStatusCache() {
        synchronized(engineStatusCacheLock) {
            cachedEngineStatus = null
            cachedEngineStatusAtMs = 0L
        }
    }

    // ─── GGUF 固有 ────────────────────────────────────────────────

    fun clearKvCacheIfLoadedSync() = runBlocking(Dispatchers.IO) {
        // Bug fix(#session-switch-hang): 前セッションの推論が進行中でサービスがビジーな
        //   間にこれを呼ぶと、AIDL 越しの呼び出しがサービス側のキューで待たされ、
        //   runBlocking が長時間〜無期限にブロックして、呼び出し元のセッション切替
        //   (setCurrentSession) ごとアプリがハングして見えていた。タイムアウトを設け、
        //   応答が無くても後続処理を継続できるようにする。
        withTimeoutOrNull(2_000L) {
            runCatching { requireService().clearKvCacheIfLoaded() }
                .onFailure { Log.w(tag, "clearKvCacheIfLoaded failed", it) }
        } ?: Log.w(tag, "clearKvCacheIfLoaded timed out (2000ms); continuing")
        Unit
    }

    fun requestForceClearBeforeNextInferenceSync() = runBlocking(Dispatchers.IO) {
        runCatching { requireService().requestForceClearBeforeNextInference() }
            .onFailure { Log.w(tag, "requestForceClearBeforeNextInference failed", it) }
        Unit
    }

    suspend fun formatWithGgufChatTemplate(
        messagesJson: String,
        enableThinking: Boolean,
        toolsJson: String = "",
        reasoningEffort: String = ""
    ): String = awaitString("formatWithGgufChatTemplate") { service, cb ->
        service.formatWithGgufChatTemplate(messagesJson, enableThinking, toolsJson, reasoningEffort, cb)
    }

    suspend fun formatWithJinjaChatTemplate(
        messagesJson: String,
        chatTemplate: String,
        enableThinking: Boolean,
        toolsJson: String = "",
        reasoningEffort: String = ""
    ): String = awaitString("formatWithJinjaChatTemplate") { service, cb ->
        service.formatWithJinjaChatTemplate(messagesJson, chatTemplate, enableThinking, toolsJson, reasoningEffort, cb)
    }

    suspend fun formatChatSingle(
        pastMessagesJson: String,
        newRole: String,
        newContent: String,
        addGenerationPrompt: Boolean = true,
        chatTemplate: String? = null,
        enableThinking: Boolean = false
    ): String = awaitString("formatChatSingle") { service, cb ->
        service.formatChatSingle(
            pastMessagesJson, newRole, newContent, addGenerationPrompt, chatTemplate, enableThinking, cb
        )
    }

    /**
     * @return {"content":..., "reasoning_content":...} 形式の JSON 文字列。
     * 失敗時・テンプレ未適用時は null。
     */
    suspend fun parseWithGgufChatTemplate(output: String, isPartial: Boolean): String? =
        runCatching {
            awaitString("parseWithGgufChatTemplate") { service, cb ->
                service.parseWithGgufChatTemplate(output, isPartial, cb)
            }
        }.getOrNull()?.takeIf { it != "{}" && it.isNotBlank() }

    // ─── LiteRT-LM 固有 ──────────────────────────────────────────

    fun markSessionHasMediaSync(sessionId: Long) = runBlocking(Dispatchers.IO) {
        runCatching { requireService().markSessionHasMedia(sessionId) }
            .onFailure { Log.w(tag, "markSessionHasMedia failed", it) }
        Unit
    }

    fun clearSessionMediaHistorySync(sessionId: Long) = runBlocking(Dispatchers.IO) {
        runCatching { requireService().clearSessionMediaHistory(sessionId) }
            .onFailure { Log.w(tag, "clearSessionMediaHistory failed", it) }
        Unit
    }

    suspend fun forceReset(): Result<Unit> = withContext(Dispatchers.IO) {
        val service = requireService()
        val result = CompletableDeferred<Result<Unit>>()
        try {
            service.forceReset(object : IRemoteResultCallback.Stub() {
                override fun onSuccess() {
                    result.complete(Result.success(Unit))
                }

                override fun onError(message: String?) {
                    result.complete(
                        Result.failure(RuntimeException(message ?: "remote forceReset failed"))
                    )
                }

                override fun onProgress(line: String?) = Unit
            })
            result.await()
        } catch (t: Throwable) {
            handleRemoteException(t, "forceReset")
        }
    }

    fun probeGpuBackendSync(backend: String): Boolean = runBlocking(Dispatchers.IO) {
        runCatching { requireService().probeGpuBackend(backend) }.getOrDefault(false)
    }

    fun getCompiledGpuBackendsSync(): Set<String> = runBlocking(Dispatchers.IO) {
        runCatching { requireService().compiledGpuBackends?.toSet() }.getOrNull() ?: emptySet()
    }

    fun estimateMemoryUsageSync(
        modelPath: String,
        nCtx: Int,
        nGpuLayers: Int,
        nBatch: Int,
        kvCacheType: String
    ): String? = runBlocking(Dispatchers.IO) {
        runCatching {
            requireService().estimateMemoryUsage(modelPath, nCtx, nGpuLayers, nBatch, kvCacheType)
        }.getOrNull()
    }

    /**
     * :gguf プロセスで TTS デバッグ合成を実行する。設定画面のデバッグ機能から利用。
     */
    suspend fun ttsSynthesize(
        modelPath: String,
        tokenizerPath: String,
        text: String,
        speakerPath: String?,
        outPath: String,
        nThreads: Int,
        nPredict: Int,
        seed: Int
    ): String = withContext(Dispatchers.IO) {
        val service = requireService()
        val result = CompletableDeferred<String>()
        service.ttsSynthesize(
            modelPath, tokenizerPath, text, speakerPath, outPath,
            nThreads, nPredict, seed,
            object : IRemoteStringCallback.Stub() {
                override fun onResult(value: String?) {
                    result.complete(value ?: "{\"ok\":false,\"error\":\"empty result\"}")
                }

                override fun onError(message: String?) {
                    result.completeExceptionally(
                        RuntimeException(message ?: "ttsSynthesize failed")
                    )
                }
            }
        )
        result.await()
    }

    // ─── 内部ヘルパー ────────────────────────────────────────────

    suspend fun probeToolCallingSupport(modelPath: String, chatTemplate: String): Boolean {
        val result = awaitString("probeToolCallingSupport") { service, callback ->
            service.probeToolCallingSupport(modelPath, chatTemplate, callback)
        }
        return result.toBooleanStrict()
    }

    private suspend fun awaitString(
        opName: String,
        block: (IRemoteInferenceEngine, IRemoteStringCallback) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val service = requireService()
        val result = CompletableDeferred<String>()
        try {
            block(service, object : IRemoteStringCallback.Stub() {
                override fun onResult(value: String?) {
                    result.complete(value ?: "")
                }

                override fun onError(message: String?) {
                    result.completeExceptionally(
                        RuntimeException(message ?: "$opName failed")
                    )
                }
            })
            result.await()
        } catch (t: Throwable) {
            when (t) {
                is DeadObjectException -> {
                Log.e(tag, "ANALYZE|iso|event=dead_object|op=$opName|lastPid=$lastKnownPid")
                    Log.w(tag, "$opName: remote process died")
                    invalidateConnection()
                    throw t
                }
                else -> throw t
            }
        }
    }

    private fun handleRemoteException(t: Throwable, op: String): Result<Unit> {
        return when (t) {
            is DeadObjectException -> {
                Log.e(tag, "ANALYZE|iso|event=dead_object|op=$op|lastPid=$lastKnownPid")
                Log.w(tag, "$op: remote process died")
                invalidateConnection()
                Result.failure(t)
            }
            else -> {
                Log.e(tag, "$op failed", t)
                Result.failure(t)
            }
        }
    }

    // Called from ServiceConnection callbacks; the PID is read from a volatile field.
    private fun wasProcessKilledForLowMemory(pid: Int): Boolean {
        if (pid <= 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return runCatching {
            val activityManager = context.getSystemService(ActivityManager::class.java)
                ?: return@runCatching false
            activityManager.getHistoricalProcessExitReasons(context.packageName, pid, 1)
                .firstOrNull()
                ?.reason == ApplicationExitInfo.REASON_LOW_MEMORY
        }.onFailure {
            Log.w(tag, "failed to determine remote process exit reason for pid=$pid", it)
        }.getOrDefault(false)
    }

    private fun failPendingResult(ex: RemoteEngineProcessDiedException) {
        val result = pendingResult ?: return
        pendingResult = null
        result.complete(Result.failure(ex))
    }

    /**
     * DeadObject 検知後に接続状態をクリアし、次回呼び出しで rebind できるようにする。
     */
    private fun invalidateConnection() {
        engine = null
        lastKnownPid = -1
        // ServiceConnection は bind し直すので明示的に unbind しなくてもよいが、
        // 古い connection が生きたままだと二重管理になるため、可能なら切る。
        val conn = connection
        connection = null
        boundDeferred = null
        if (conn != null) {
            runCatching { context.unbindService(conn) }
        }
    }

    companion object {
        private const val BIND_TIMEOUT_MS = 15_000L
        private const val UNLOAD_TIMEOUT_MS = 10_000L
        /** ロード中の生存確認間隔。 */
        private const val LOAD_PING_INTERVAL_MS = 1_000L
        /** 1 回の ping 応答待ち。Binder が hung していてもループを止めない。 */
        private const val LOAD_PING_REPLY_TIMEOUT_MS = 2_000L
        /** getEngineStatus のキャッシュ TTL。連打吸収用の短い窓。 */
        private const val ENGINE_STATUS_CACHE_TTL_MS = 2_000L
        private const val SELF_KILL_GRACE_MS = 1_500L
        private const val FORCE_KILL_GRACE_MS = 1_500L
        private const val PROCESS_DEATH_POLL_MS = 50L

        // ─── クラッシュループ検知の閾値 ──────────────────────────
        /** この時間内の接続失敗をループ判定の対象とする。 */
        private const val LOOP_DETECTION_WINDOW_MS = 10_000L
        /** ウィンドウ内でこの回数以上失敗したらループとみなす。 */
        private const val LOOP_DETECTION_THRESHOLD_COUNT = 3
        /** ループ復帰処理 (kill + unbind) の後、再 bind までの小休止。 */
        private const val LOOP_RECOVERY_SETTLE_MS = 500L
    }
}
