package com.nezumi_ai.data.inference.localapi

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import com.nezumi_ai.data.database.NezumiAiDatabase
import com.nezumi_ai.data.inference.EngineManager
import com.nezumi_ai.data.inference.InferenceConfig
import com.nezumi_ai.data.inference.InferenceStreamProtocol
import com.nezumi_ai.data.inference.ModelManager
import com.nezumi_ai.data.repository.SettingsRepository
import com.nezumi_ai.presentation.viewmodel.usecase.ModelSessionCoordinator
import com.nezumi_ai.sd.SdScheduler
import com.nezumi_ai.utils.PreferencesHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * llama.cpp server / OpenAI 互換の薄い HTTP サーバー。
 *
 * 対応エンドポイント:
 *  - GET  / /health /v1/health
 *  - GET  /v1/models  /models
 *  - POST /v1/chat/completions
 *  - POST /v1/completions  /completion  /completions
 *  - POST /v1/images/generations
 *  - POST /nezumi/v1/image/generate（独自拡張: negative_prompt / steps / cfg / seed 等）
 *  - POST /rpc /jsonrpc /v1/rpc   （JSON-RPC 2.0。method: ping / models.list / generate）
 *
 * 依存追加を避けるため [ServerSocket] 直実装（[com.nezumi_ai.data.miniapp.MiniAppHttpServer] と同方針）。
 * テキスト推論は [ModelManager] シングルトン経由。画像生成は [EngineManager.acquireLocalDream]。
 * 同時リクエストは種別ごとにキュー（mutex）で直列化する。
 */
class LocalApiHttpServer(
    private val context: Context,
    val bindAddress: String,
    requestedPort: Int,
    val apiKey: String
) {
    private val appContext = context.applicationContext
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private val inferenceMutex = Mutex()
    private val imageMutex = Mutex()

    /** 実際にバインドしたポート（0 指定時の OS 割当を含む） */
    var port: Int = requestedPort
        private set

    val isRunning: Boolean
        get() = running.get() && serverSocket?.isClosed == false

    fun start() {
        if (running.get() && serverSocket?.isClosed == false) return
        val addr = InetAddress.getByName(bindAddress)
        val socket = ServerSocket(port, 50, addr)
        serverSocket = socket
        port = socket.localPort
        running.set(true)
        executor.execute { acceptLoop(socket) }
        Log.i(TAG, "Listening on $bindAddress:$port (apiKey=${if (apiKey.isBlank()) "none" else "set"})")
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        scope.cancel()
        executor.shutdownNow()
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running.get() && !socket.isClosed) {
            try {
                val client = socket.accept()
                executor.execute {
                    runCatching { handleClient(client) }
                        .onFailure { Log.w(TAG, "client handler failed", it) }
                        .also { runCatching { client.close() } }
                }
            } catch (e: SocketException) {
                if (running.get()) Log.w(TAG, "accept socket closed", e)
            } catch (e: IOException) {
                if (running.get()) Log.w(TAG, "accept failed", e)
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.soTimeout = 120_000
        val input = client.getInputStream()
        val output = client.getOutputStream()
        val requestLine = readLine(input) ?: return
        val parts = requestLine.split(" ")
        if (parts.size < 2) {
            respondJson(output, 400, errorBody("bad_request", "Malformed request line"))
            return
        }
        val method = parts[0].uppercase()
        val rawTarget = parts[1]
        val path = rawTarget.substringBefore('?').substringBefore('#')

        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) {
                val key = line.substring(0, idx).trim().lowercase()
                val value = line.substring(idx + 1).trim()
                headers[key] = value
            }
        }

        if (!authorize(headers)) {
            respondJson(output, 401, errorBody("unauthorized", "Invalid or missing API key"))
            return
        }

        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        val body = if (contentLength > 0) {
            readBody(input, contentLength)
        } else {
            ""
        }

        when {
            method == "GET" && (path == "/" || path == "/health" || path == "/v1/health") -> {
                respondJson(output, 200, JSONObject().put("status", "ok").put("port", port).toString())
            }
            method == "GET" && (path == "/v1/models" || path == "/models") -> {
                respondJson(output, 200, modelsBody())
            }
            method == "POST" && path == "/v1/chat/completions" -> {
                handleChatCompletions(output, body)
            }
            method == "POST" && (path == "/v1/completions" || path == "/completion" || path == "/completions") -> {
                handleCompletions(output, body)
            }
            method == "POST" && (
                path == "/v1/images/generations" ||
                    path == "/nezumi/v1/image/generate" ||
                    path == "/images/generations"
                ) -> {
                handleImageGenerate(output, body)
            }
            method == "POST" && (path == "/rpc" || path == "/jsonrpc" || path == "/v1/rpc") -> {
                handleJsonRpc(output, body)
            }
            method == "OPTIONS" -> {
                // CORS preflight
                val writer = PrintWriter(output.writer(StandardCharsets.UTF_8), false)
                writer.print("HTTP/1.1 204 No Content\r\n")
                writeCors(writer)
                writer.print("Content-Length: 0\r\n\r\n")
                writer.flush()
            }
            else -> {
                respondJson(output, 404, errorBody("not_found", "Unknown path: $path"))
            }
        }
    }

    private fun authorize(headers: Map<String, String>): Boolean {
        if (apiKey.isBlank()) return true
        val auth = headers["authorization"]
        if (auth != null) {
            val bearer = auth.removePrefix("Bearer").trim()
            if (bearer == apiKey) return true
        }
        val xKey = headers["x-api-key"]
        if (xKey != null && xKey == apiKey) return true
        return false
    }

    private fun modelsBody(): String {
        val modelId = currentModelId()
        val data = JSONArray()
        data.put(
            JSONObject()
                .put("id", modelId)
                .put("object", "model")
                .put("owned_by", "nezumi-ai")
        )
        return JSONObject()
            .put("object", "list")
            .put("data", data)
            .toString()
    }

    private fun currentModelId(): String {
        return runBlocking {
            runCatching {
                val manager = ModelManager.getInstance(appContext)
                manager.getCurrentModelName()
                    ?: SettingsRepository.fromDatabase(NezumiAiDatabase.getInstance(appContext))
                        .getSelectedModel()
            }.getOrDefault("local-model")
        }.ifBlank { "local-model" }
    }

    private fun handleChatCompletions(output: OutputStream, body: String) {
        val json = runCatching { JSONObject(body) }.getOrNull()
        if (json == null) {
            respondJson(output, 400, errorBody("invalid_json", "Request body must be JSON"))
            return
        }
        val stream = json.optBoolean("stream", false)
        val messages = json.optJSONArray("messages")
        val prompt = if (messages != null && messages.length() > 0) {
            buildPromptFromMessages(messages)
        } else {
            json.optString("prompt", "")
        }
        if (prompt.isBlank()) {
            respondJson(output, 400, errorBody("invalid_request", "messages or prompt required"))
            return
        }
        val maxTokens = json.optInt("max_tokens", json.optInt("max_completion_tokens", -1))
        val temperature = json.optDouble("temperature", -1.0)
        val topP = json.optDouble("top_p", -1.0)
        val model = json.optString("model", currentModelId())

        runInferenceAndRespond(
            output = output,
            prompt = prompt,
            model = model,
            maxTokens = maxTokens,
            temperature = temperature,
            topP = topP,
            stream = stream,
            completionStyle = false
        )
    }

    private fun handleCompletions(output: OutputStream, body: String) {
        val json = runCatching { JSONObject(body) }.getOrNull()
        if (json == null) {
            respondJson(output, 400, errorBody("invalid_json", "Request body must be JSON"))
            return
        }
        val stream = json.optBoolean("stream", false)
        val prompt = json.optString("prompt", "")
        if (prompt.isBlank()) {
            respondJson(output, 400, errorBody("invalid_request", "prompt required"))
            return
        }
        val maxTokens = json.optInt("max_tokens", json.optInt("n_predict", -1))
        val temperature = json.optDouble("temperature", -1.0)
        val topP = json.optDouble("top_p", -1.0)
        val model = json.optString("model", currentModelId())

        runInferenceAndRespond(
            output = output,
            prompt = prompt,
            model = model,
            maxTokens = maxTokens,
            temperature = temperature,
            topP = topP,
            stream = stream,
            completionStyle = true
        )
    }

    private fun buildPromptFromMessages(messages: JSONArray): String {
        val sb = StringBuilder()
        for (i in 0 until messages.length()) {
            val msg = messages.optJSONObject(i) ?: continue
            val role = msg.optString("role", "user")
            val content = extractContent(msg)
            if (content.isBlank()) continue
            when (role) {
                "system" -> sb.append("System: ").append(content).append("\n\n")
                "assistant" -> sb.append("Assistant: ").append(content).append("\n\n")
                else -> sb.append("User: ").append(content).append("\n\n")
            }
        }
        sb.append("Assistant: ")
        return sb.toString()
    }

    private fun extractContent(msg: JSONObject): String {
        val content = msg.opt("content") ?: return ""
        return when (content) {
            is String -> content
            is JSONArray -> {
                val parts = StringBuilder()
                for (i in 0 until content.length()) {
                    val el = content.opt(i)
                    when (el) {
                        is String -> parts.append(el)
                        is JSONObject -> {
                            if (el.optString("type") == "text") {
                                parts.append(el.optString("text", ""))
                            }
                        }
                    }
                }
                parts.toString()
            }
            else -> content.toString()
        }
    }

    private fun runInferenceAndRespond(
        output: OutputStream,
        prompt: String,
        model: String,
        maxTokens: Int,
        temperature: Double,
        topP: Double,
        stream: Boolean,
        completionStyle: Boolean
    ) {
        try {
            runBlocking {
                inferenceMutex.withLock {
                    val manager = ModelManager.getInstance(appContext)
                    val settingsRepo = SettingsRepository.fromDatabase(
                        NezumiAiDatabase.getInstance(appContext)
                    )
                    var config = settingsRepo.getInferenceConfig(appContext)
                    if (maxTokens > 0) {
                        config = config.copy(maxTokens = maxTokens)
                    }
                    if (temperature >= 0) {
                        config = config.copy(temperature = temperature.toFloat().coerceIn(0f, 2f))
                    }
                    if (topP >= 0) {
                        config = config.copy(topP = topP.toFloat().coerceIn(0f, 1f))
                    }
                    // ツール呼び出しは API 経由では無効（単純テキスト生成）
                    config = config.copy(enableToolCalling = false)

                    val selected = settingsRepo.getSelectedModel()
                    val engineModel = ModelSessionCoordinator.toEngineModelName(appContext, selected)
                    val loadResult = manager.initializeModel(engineModel, config)
                    if (loadResult.isFailure) {
                        val msg = loadResult.exceptionOrNull()?.message ?: "model load failed"
                        respondJson(output, 503, errorBody("model_unavailable", msg))
                        return@withLock
                    }

                    val sessionId = API_SESSION_ID
                    if (stream) {
                        streamSse(
                            output = output,
                            manager = manager,
                            sessionId = sessionId,
                            prompt = prompt,
                            config = config,
                            model = model.ifBlank { engineModel },
                            completionStyle = completionStyle
                        )
                    } else {
                        val text = collectFullText(manager, sessionId, prompt, config)
                        val response = if (completionStyle) {
                            completionResponse(model.ifBlank { engineModel }, text)
                        } else {
                            chatResponse(model.ifBlank { engineModel }, text)
                        }
                        respondJson(output, 200, response)
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Inference failed", t)
            runCatching {
                respondJson(
                    output,
                    500,
                    errorBody("inference_error", t.message ?: t.javaClass.simpleName)
                )
            }
        }
    }

    private suspend fun collectFullText(
        manager: ModelManager,
        sessionId: Long,
        prompt: String,
        config: InferenceConfig
    ): String {
        val sb = StringBuilder()
        manager.runInference(sessionId, prompt, config).collect { chunk ->
            val visible = stripProtocol(chunk)
            if (visible.isNotEmpty()) sb.append(visible)
        }
        return sb.toString()
    }

    private suspend fun streamSse(
        output: OutputStream,
        manager: ModelManager,
        sessionId: Long,
        prompt: String,
        config: InferenceConfig,
        model: String,
        completionStyle: Boolean
    ) {
        val writer = PrintWriter(output.writer(StandardCharsets.UTF_8), false)
        writer.print("HTTP/1.1 200 OK\r\n")
        writer.print("Content-Type: text/event-stream; charset=utf-8\r\n")
        writer.print("Cache-Control: no-cache\r\n")
        writer.print("Connection: keep-alive\r\n")
        writeCors(writer)
        writer.print("\r\n")
        writer.flush()

        val id = "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").take(24)
        val created = System.currentTimeMillis() / 1000

        try {
            manager.runInference(sessionId, prompt, config).collect { chunk ->
                val visible = stripProtocol(chunk)
                if (visible.isEmpty()) return@collect
                val payload = if (completionStyle) {
                    JSONObject()
                        .put("id", id)
                        .put("object", "text_completion")
                        .put("created", created)
                        .put("model", model)
                        .put(
                            "choices",
                            JSONArray().put(
                                JSONObject()
                                    .put("index", 0)
                                    .put("text", visible)
                                    .put("finish_reason", JSONObject.NULL)
                            )
                        )
                } else {
                    JSONObject()
                        .put("id", id)
                        .put("object", "chat.completion.chunk")
                        .put("created", created)
                        .put("model", model)
                        .put(
                            "choices",
                            JSONArray().put(
                                JSONObject()
                                    .put("index", 0)
                                    .put("delta", JSONObject().put("content", visible))
                                    .put("finish_reason", JSONObject.NULL)
                            )
                        )
                }
                writer.print("data: ${payload}\r\n\r\n")
                writer.flush()
            }

            val donePayload = if (completionStyle) {
                JSONObject()
                    .put("id", id)
                    .put("object", "text_completion")
                    .put("created", created)
                    .put("model", model)
                    .put(
                        "choices",
                        JSONArray().put(
                            JSONObject()
                                .put("index", 0)
                                .put("text", "")
                                .put("finish_reason", "stop")
                        )
                    )
            } else {
                JSONObject()
                    .put("id", id)
                    .put("object", "chat.completion.chunk")
                    .put("created", created)
                    .put("model", model)
                    .put(
                        "choices",
                        JSONArray().put(
                            JSONObject()
                                .put("index", 0)
                                .put("delta", JSONObject())
                                .put("finish_reason", "stop")
                        )
                    )
            }
            writer.print("data: ${donePayload}\r\n\r\n")
            writer.print("data: [DONE]\r\n\r\n")
            writer.flush()
        } catch (t: Throwable) {
            Log.e(TAG, "SSE stream failed", t)
            val err = JSONObject()
                .put("error", JSONObject().put("message", t.message ?: "stream error").put("type", "server_error"))
            writer.print("data: ${err}\r\n\r\n")
            writer.print("data: [DONE]\r\n\r\n")
            writer.flush()
        }
    }

    private fun stripProtocol(chunk: String): String {
        // InferenceStreamProtocol の制御チャンクを落とし、本文のみ返す
        InferenceStreamProtocol.decodeFinal(chunk)?.let { return it }
        if (InferenceStreamProtocol.decodeThinkChunk(chunk) != null) return ""
        if (InferenceStreamProtocol.decodeToolCallChunk(chunk) != null) return ""
        if (InferenceStreamProtocol.decodeToolResultChunk(chunk) != null) return ""
        if (InferenceStreamProtocol.decodeToolResults(chunk) != null) return ""
        if (InferenceStreamProtocol.decodeExecutedToolsList(chunk) != null) return ""
        if (InferenceStreamProtocol.decodeTps(chunk) != null) return ""
        if (chunk.startsWith("\u0000__")) return ""
        return chunk
    }

    private fun chatResponse(model: String, text: String): String {
        val id = "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").take(24)
        return JSONObject()
            .put("id", id)
            .put("object", "chat.completion")
            .put("created", System.currentTimeMillis() / 1000)
            .put("model", model)
            .put(
                "choices",
                JSONArray().put(
                    JSONObject()
                        .put("index", 0)
                        .put(
                            "message",
                            JSONObject()
                                .put("role", "assistant")
                                .put("content", text)
                        )
                        .put("finish_reason", "stop")
                )
            )
            .put(
                "usage",
                JSONObject()
                    .put("prompt_tokens", 0)
                    .put("completion_tokens", 0)
                    .put("total_tokens", 0)
            )
            .toString()
    }

    private fun completionResponse(model: String, text: String): String {
        val id = "cmpl-" + UUID.randomUUID().toString().replace("-", "").take(24)
        return JSONObject()
            .put("id", id)
            .put("object", "text_completion")
            .put("created", System.currentTimeMillis() / 1000)
            .put("model", model)
            .put(
                "choices",
                JSONArray().put(
                    JSONObject()
                        .put("index", 0)
                        .put("text", text)
                        .put("finish_reason", "stop")
                )
            )
            .put(
                "usage",
                JSONObject()
                    .put("prompt_tokens", 0)
                    .put("completion_tokens", 0)
                    .put("total_tokens", 0)
            )
            .toString()
    }

    /**
     * 画像生成。OpenAI images/generations 風 + Nezumi 独自フィールド。
     *
     * 受け付ける JSON 例:
     * {
     *   "prompt": "a cat",
     *   "negative_prompt": "blurry",
     *   "width": 512,
     *   "height": 512,
     *   "steps": 8,
     *   "cfg": 7.0,
     *   "seed": -1,
     *   "scheduler": "euler",
     *   "n": 1
     * }
     * size: "512x512" も可。未指定は既定値。アプリ設定の SD モデルパスを使う。
     */
    private fun handleImageGenerate(output: OutputStream, body: String) {
        val json = runCatching { JSONObject(body) }.getOrNull()
        if (json == null) {
            respondJson(output, 400, errorBody("invalid_json", "Request body must be JSON"))
            return
        }
        val prompt = json.optString("prompt", "").trim()
        if (prompt.isBlank()) {
            respondJson(output, 400, errorBody("invalid_request", "prompt required"))
            return
        }
        val negative = json.optString(
            "negative_prompt",
            json.optString("negativePrompt", PreferencesHelper.getSdNegativePrompt(appContext))
        )
        var width = json.optInt("width", 0)
        var height = json.optInt("height", 0)
        val size = json.optString("size", "")
        if ((width <= 0 || height <= 0) && size.contains('x')) {
            val parts = size.lowercase().split('x')
            if (parts.size == 2) {
                width = parts[0].toIntOrNull() ?: 0
                height = parts[1].toIntOrNull() ?: 0
            }
        }
        if (width <= 0) width = 512
        if (height <= 0) height = 512
        width = width.coerceIn(64, 1024)
        height = height.coerceIn(64, 1024)

        val steps = json.optInt("steps", PreferencesHelper.getSdSteps(appContext)).coerceIn(1, 50)
        val cfg = when {
            json.has("cfg") -> json.optDouble("cfg", PreferencesHelper.getSdCfg(appContext).toDouble())
            json.has("cfg_scale") -> json.optDouble("cfg_scale", PreferencesHelper.getSdCfg(appContext).toDouble())
            json.has("guidance_scale") -> json.optDouble("guidance_scale", PreferencesHelper.getSdCfg(appContext).toDouble())
            else -> PreferencesHelper.getSdCfg(appContext).toDouble()
        }.toFloat().coerceIn(1f, 20f)
        val seed = if (json.has("seed")) json.optLong("seed", -1L) else -1L
        val schedulerId = json.optString("scheduler", PreferencesHelper.getSdScheduler(appContext))
        val scheduler = SdScheduler.fromId(schedulerId)
        val n = json.optInt("n", 1).coerceIn(1, 4)

        val modelPath = PreferencesHelper.getSdModelPath(appContext).trim()
        if (modelPath.isBlank()) {
            respondJson(
                output,
                503,
                errorBody("model_unavailable", "No SD model path configured in app settings")
            )
            return
        }
        val backend = PreferencesHelper.getSdBackend(appContext)

        try {
            runBlocking {
                imageMutex.withLock {
                    val ld = EngineManager.acquireLocalDream(appContext, modelPath, backend)
                    val data = JSONArray()
                    var lastError: String? = null
                    repeat(n) {
                        val resolvedSeed = if (seed < 0) {
                            (Math.random() * Int.MAX_VALUE).toLong()
                        } else {
                            seed
                        }
                        val bitmap = ld.generateImage(
                            prompt = prompt,
                            negativePrompt = negative,
                            width = width,
                            height = height,
                            steps = steps,
                            cfg = cfg,
                            seed = resolvedSeed,
                            scheduler = scheduler,
                            initImageRgb = null,
                            denoiseStrength = 0f,
                            onProgress = { _, _, _ -> }
                        )
                        if (bitmap == null) {
                            lastError = "generation returned null (filtered or engine failure)"
                            return@repeat
                        }
                        val b64 = bitmapToPngBase64(bitmap)
                        if (!bitmap.isRecycled) bitmap.recycle()
                        data.put(
                            JSONObject()
                                .put("b64_json", b64)
                                .put("seed", resolvedSeed)
                                .put("width", width)
                                .put("height", height)
                        )
                    }
                    if (data.length() == 0) {
                        respondJson(
                            output,
                            500,
                            errorBody("generation_failed", lastError ?: "no image produced")
                        )
                        return@withLock
                    }
                    val response = JSONObject()
                        .put("created", System.currentTimeMillis() / 1000)
                        .put("data", data)
                        .put(
                            "nezumi",
                            JSONObject()
                                .put("model_path", modelPath)
                                .put("backend", backend)
                                .put("steps", steps)
                                .put("cfg", cfg.toDouble())
                                .put("scheduler", scheduler.id)
                                .put("prompt", prompt)
                                .put("negative_prompt", negative)
                        )
                    respondJson(output, 200, response.toString())
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Image generation failed", t)
            respondJson(
                output,
                500,
                errorBody("generation_failed", t.message ?: t.javaClass.simpleName)
            )
        }
    }

    /**
     * JSON-RPC 2.0 エンドポイント。
     * 対応 method:
     *  - ping / health : 生存確認
     *  - models.list   : モデル一覧（/v1/models 相当）
     *  - generate      : 単純テキスト生成（params.prompt 必須）
     */
    private fun handleJsonRpc(output: OutputStream, body: String) {
        val request = try {
            val parser = JSONTokener(body)
            val value = parser.nextValue()
            if (parser.nextClean() != '\u0000') throw JSONException("Trailing data")
            value
        } catch (_: JSONException) {
            val error = jsonRpcError(null, -32700, "Parse error")
            respondJson(output, error.httpCode, error.body.toString())
            return
        }

        if (request is JSONArray) {
            if (request.length() == 0) {
                val error = jsonRpcError(null, -32600, "Invalid Request")
                respondJson(output, error.httpCode, error.body.toString())
                return
            }
            val responses = JSONArray()
            for (i in 0 until request.length()) {
                processJsonRpcRequest(request.opt(i))?.let { responses.put(it.body) }
            }
            if (responses.length() == 0) {
                respondJson(output, 204, "")
            } else {
                respondJson(output, 200, responses.toString())
            }
        } else {
            val response = processJsonRpcRequest(request)
            if (response == null) {
                respondJson(output, 204, "")
            } else {
                respondJson(output, response.httpCode, response.body.toString())
            }
        }
    }

    private data class JsonRpcResponse(val httpCode: Int, val body: JSONObject)

    private fun processJsonRpcRequest(request: Any?): JsonRpcResponse? {
        val req = request as? JSONObject ?: return jsonRpcError(null, -32600, "Invalid Request")
        val id = req.opt("id")
        if (id != null && id != JSONObject.NULL && id !is String && id !is Number) {
            return jsonRpcError(null, -32600, "Invalid Request: invalid id")
        }
        val method = req.opt("method") as? String
        if (req.opt("jsonrpc") != "2.0" || method.isNullOrBlank()) {
            return jsonRpcError(id, -32600, "Invalid Request")
        }
        val notification = !req.has("id")
        val params = req.opt("params")

        val response = try {
            when {
                params != null && params !is JSONObject && params !is JSONArray ->
                    jsonRpcError(id, -32602, "Invalid params")
                method == "ping" || method == "health" -> {
                    val result = JSONObject()
                        .put("status", "ok")
                        .put("port", port)
                    jsonRpcResult(id, result)
                }
                method == "models.list" -> {
                    jsonRpcResult(id, JSONObject(modelsBody()))
                }
                method == "generate" -> {
                    val args = params as? JSONObject
                    val prompt = args?.opt("prompt") as? String
                    if (args == null || prompt.isNullOrBlank()) {
                        jsonRpcError(id, -32602, "Invalid params: prompt required")
                    } else {
                        val maxTokens = args.optInt("max_tokens", -1)
                        val temperature = args.optDouble("temperature", -1.0)
                        val topP = args.optDouble("top_p", -1.0)
                        val text = runGenerate(prompt, maxTokens, temperature, topP)
                        jsonRpcResult(id, JSONObject().put("text", text))
                    }
                }
                else -> {
                    jsonRpcError(id, -32601, "Method not found: $method")
                }
            }
        } catch (t: Exception) {
            Log.e(TAG, "JSON-RPC $method failed", t)
            jsonRpcError(id, -32603, t.message ?: "Internal error")
        }
        return if (notification) null else response
    }

    private fun runGenerate(
        prompt: String,
        maxTokens: Int,
        temperature: Double,
        topP: Double
    ): String {
        return runBlocking {
            inferenceMutex.withLock {
                val manager = ModelManager.getInstance(appContext)
                val settingsRepo = SettingsRepository.fromDatabase(
                    NezumiAiDatabase.getInstance(appContext)
                )
                var config = settingsRepo.getInferenceConfig(appContext)
                if (maxTokens > 0) {
                    config = config.copy(maxTokens = maxTokens)
                }
                if (temperature >= 0) {
                    config = config.copy(temperature = temperature.toFloat().coerceIn(0f, 2f))
                }
                if (topP >= 0) {
                    config = config.copy(topP = topP.toFloat().coerceIn(0f, 1f))
                }
                config = config.copy(enableToolCalling = false)

                val selected = settingsRepo.getSelectedModel()
                val engineModel = ModelSessionCoordinator.toEngineModelName(appContext, selected)
                val loadResult = manager.initializeModel(engineModel, config)
                if (loadResult.isFailure) {
                    val msg = loadResult.exceptionOrNull()?.message ?: "model load failed"
                    throw IllegalStateException(msg)
                }
                collectFullText(manager, API_SESSION_ID, prompt, config)
            }
        }
    }

    private fun jsonRpcResult(id: Any?, result: JSONObject): JsonRpcResponse {
        val resp = JSONObject()
            .put("jsonrpc", "2.0")
            .put("result", result)
            .put("id", id ?: JSONObject.NULL)
        return JsonRpcResponse(200, resp)
    }

    private fun jsonRpcError(id: Any?, code: Int, message: String): JsonRpcResponse {
        val error = JSONObject()
            .put("code", code)
            .put("message", message)
        val resp = JSONObject()
            .put("jsonrpc", "2.0")
            .put("error", error)
            .put("id", id ?: JSONObject.NULL)
        val httpCode = when (code) {
            -32700, -32600, -32601, -32602 -> 400
            else -> 500
        }
        return JsonRpcResponse(httpCode, resp)
    }

    private fun bitmapToPngBase64(bitmap: Bitmap): String {
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos)
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    private fun errorBody(type: String, message: String): String =
        JSONObject()
            .put("error", JSONObject().put("message", message).put("type", type).put("code", type))
            .toString()

    private fun respondJson(output: OutputStream, code: Int, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val status = when (code) {
            200 -> "200 OK"
            204 -> "204 No Content"
            400 -> "400 Bad Request"
            401 -> "401 Unauthorized"
            404 -> "404 Not Found"
            500 -> "500 Internal Server Error"
            503 -> "503 Service Unavailable"
            else -> "$code"
        }
        val writer = PrintWriter(output.writer(StandardCharsets.UTF_8), false)
        writer.print("HTTP/1.1 $status\r\n")
        writer.print("Content-Type: application/json; charset=utf-8\r\n")
        writer.print("Content-Length: ${bytes.size}\r\n")
        writeCors(writer)
        writer.print("Connection: close\r\n\r\n")
        writer.flush()
        output.write(bytes)
        output.flush()
    }

    private fun writeCors(writer: PrintWriter) {
        writer.print("Access-Control-Allow-Origin: *\r\n")
        writer.print("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
        writer.print("Access-Control-Allow-Headers: Authorization, Content-Type, x-api-key\r\n")
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) {
                return if (sb.isEmpty()) null else sb.toString()
            }
            if (c == '\n'.code) {
                if (sb.isNotEmpty() && sb.last() == '\r') {
                    sb.setLength(sb.length - 1)
                }
                return sb.toString()
            }
            sb.append(c.toChar())
        }
    }

    private fun readBody(input: InputStream, length: Int): String {
        val buf = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(buf, read, length - read)
            if (n < 0) break
            read += n
        }
        return String(buf, 0, read, StandardCharsets.UTF_8)
    }

    companion object {
        private const val TAG = "LocalApiHttpServer"
        /** チャット履歴と衝突しない負のセッション ID */
        private const val API_SESSION_ID = -900_001L
    }
}
