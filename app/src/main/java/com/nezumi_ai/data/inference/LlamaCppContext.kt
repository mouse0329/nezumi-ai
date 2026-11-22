package com.nezumi_ai.data.inference

/** Direct vendor/llama.cpp context used by the GGUF inference engine. */
class LlamaCppContext(
    val modelPath: String,
    nCtx: Int,
    nBatch: Int,
    nUbatch: Int,
    nThreads: Int,
    nThreadsBatch: Int,
    nGpuLayers: Int,
    mmprojPath: String? = null,
    flashAttentionEnabled: Boolean = true,
    contextShiftEnabled: Boolean = true,
    kvUnified: Boolean = true,
    ropeFreqBase: Float = 0f,
    ropeFreqScale: Float = 1f,
    gpuBackend: String = LlamaCppGpuBackend.CPU,
    imageMaxTokens: Int = 0,
    projectorUseGpu: Boolean = false,
    visionThreads: Int = 0,
    seed: Int = -1,
    repeatLastN: Int = 64,
    offloadKqv: Boolean = true,
    cacheTypeK: String = "f16",
    cacheTypeV: String = "f16",
    useMmap: Boolean = true,
    useMlock: Boolean = false
) {
    private var ptr: Long = if (LlamaBridge.isLibraryLoaded()) {
        LlamaBridge.llamaInit(
            modelPath,
            nCtx,
            nBatch,
            nUbatch,
            nThreads,
            nThreadsBatch,
            nGpuLayers,
            useMmap,
            useMlock,
            ropeFreqBase,
            ropeFreqScale,
            mmprojPath,
            flashAttentionEnabled,
            contextShiftEnabled,
            kvUnified,
            seed,
            repeatLastN,
            offloadKqv,
            cacheTypeK,
            cacheTypeV,
            gpuBackend,
            imageMaxTokens,
            projectorUseGpu,
            visionThreads
        )
    } else {
        0L
    }

    val lastLoadError: String = if (ptr == 0L && LlamaBridge.isLibraryLoaded()) {
        runCatching { LlamaBridge.nativeGetLastLoadError() }.getOrDefault("")
    } else {
        ""
    }

    val isValid: Boolean get() = ptr != 0L

    /** リクエストしたGPUバックエンドが利用できず、実行時にCPUへフォールバックしたか。 */
    val gpuBackendFallbackOccurred: Boolean
        get() = ptr != 0L && LlamaBridge.nativeGpuBackendFallbackOccurred(ptr)

    /** 実際にロードされたバックエンド ("CPU" / "OPENCL" / "VULKAN")。リクエスト値ではない。 */
    val actualGpuBackend: String
        get() = if (ptr == 0L) LlamaCppGpuBackend.CPU else LlamaBridge.nativeGetActualGpuBackend(ptr)

    data class LastTimings(
        val promptMs: Float,
        val promptTokens: Float,
        val decodeMs: Float,
        val decodeTokens: Float
    ) {
        val decodeTokensPerSecond: Float?
            get() = if (decodeMs > 0f && decodeTokens > 0f) decodeTokens * 1000f / decodeMs else null
    }

    fun setTokenCallback(callback: ((String) -> Unit)?) {
        if (ptr == 0L) return
        val bridgeCallback = callback?.let { onToken ->
            object : LlamaBridge.TokenCallback {
                override fun onToken(token: String) = onToken(token)
            }
        }
        LlamaBridge.nativeSetTokenCallback(ptr, bridgeCallback)
    }

    fun setMediaProgressCallback(callback: ((String, Int, Long, Float) -> Unit)?) {
        if (ptr == 0L) return
        val bridgeCallback = callback?.let { onProgress ->
            object : LlamaBridge.MediaProgressCallback {
                override fun onMediaProgress(stage: String, tokens: Int, elapsedMs: Long, tps: Float) =
                    onProgress(stage, tokens, elapsedMs, tps)
            }
        }
        LlamaBridge.nativeSetMediaProgressCallback(ptr, bridgeCallback)
    }

    fun applyGgufChatTemplate(messagesJson: String, toolsJson: String = "", enableThinking: Boolean, reasoningEffort: String = "", addGenerationPrompt: Boolean): String {
        if (ptr == 0L || messagesJson.isBlank()) return ""
        return LlamaBridge.nativeApplyGgufChatTemplate(ptr, messagesJson, toolsJson, enableThinking, reasoningEffort, addGenerationPrompt)
    }

    fun applyJinjaChatTemplate(messagesJson: String, chatTemplate: String, toolsJson: String = "", enableThinking: Boolean, reasoningEffort: String = "", addGenerationPrompt: Boolean): String {
        if (ptr == 0L || messagesJson.isBlank() || chatTemplate.isBlank()) return ""
        return LlamaBridge.nativeApplyJinjaChatTemplate(ptr, messagesJson, chatTemplate, toolsJson, enableThinking, reasoningEffort, addGenerationPrompt)
    }

    fun formatChatSingle(
        pastMessagesJson: String,
        newRole: String,
        newContent: String,
        addGenerationPrompt: Boolean = true,
        useJinja: Boolean = true,
        chatTemplate: String? = null,
        enableThinking: Boolean = false
    ): String {
        if (ptr == 0L) return ""
        return LlamaBridge.nativeFormatChatSingle(
            ptr, pastMessagesJson, newRole, newContent,
            addGenerationPrompt, useJinja, chatTemplate, enableThinking
        )
    }

    fun hasGgufChatTemplate(): Boolean = ptr != 0L && LlamaBridge.nativeHasGgufChatTemplate(ptr)
    fun hasExplicitChatTemplate(): Boolean = ptr != 0L && LlamaBridge.nativeHasExplicitChatTemplate(ptr)

    fun parseGgufChatOutput(output: String, isPartial: Boolean): String =
        if (ptr == 0L) "{}" else LlamaBridge.nativeParseGgufChatOutput(ptr, output, isPartial)

    /** 直近にネイティブがレンダリングした生プロンプト全文 (デバッグ・検証用)。 */
    fun getLastAppliedPrompt(): String =
        if (ptr == 0L) "" else LlamaBridge.nativeGetLastAppliedPrompt(ptr)

    /** ネイティブ側の生プロンプト記録をクリアする (再起動相当の状態リセット用)。 */
    fun clearLastAppliedPrompt() {
        if (ptr != 0L) LlamaBridge.nativeClearLastAppliedPrompt(ptr)
    }

    fun complete(prompt: String, nPredict: Int, temperature: Float, topP: Float, topK: Int, repeatPenalty: Float, stopWords: Array<String>): String {
        if (ptr == 0L) return ""
        return LlamaBridge.nativeComplete(ptr, prompt, nPredict, temperature, topP, topK, repeatPenalty, stopWords)
    }

    fun completeWithMedia(prompt: String, nPredict: Int, temperature: Float, topP: Float, topK: Int, repeatPenalty: Float, stopWords: Array<String>, mediaPaths: Array<String>): String {
        if (ptr == 0L) return ""
        return LlamaBridge.nativeCompleteWithMedia(ptr, prompt, nPredict, temperature, topP, topK, repeatPenalty, stopWords, mediaPaths)
    }

    fun getLastTimings(): LastTimings? {
        if (ptr == 0L) return null
        val values = LlamaBridge.nativeGetLastTimings(ptr) ?: return null
        if (values.size < 4) return null
        return LastTimings(values[0], values[1], values[2], values[3])
    }

    /** 現在の KV キャッシュ使用量 (n_past)。画像・音声を含む実測値。未初期化時は -1。 */
    fun getPastTokenCount(): Int =
        if (ptr == 0L) -1 else LlamaBridge.nativeGetPastTokenCount(ptr)

    /** 直近リクエストのプロンプトトークン (合計, うちメディア)。未推論時は null。 */
    fun getLastPromptTokenInfo(): Pair<Int, Int>? {
        if (ptr == 0L) return null
        val values = LlamaBridge.nativeGetLastPromptTokenInfo(ptr) ?: return null
        if (values.size < 2) return null
        return values[0] to values[1]
    }

    /**
     * 直近 prefill の KV 再利用情報。
     * @return Triple(reusedTokens, reused, path) — path は "full"/"append"/... 。未初期化時は null。
     */
    fun getLastKvCacheInfo(): Triple<Int, Boolean, String>? {
        if (ptr == 0L) return null
        val values = LlamaBridge.nativeGetLastKvCacheInfo(ptr) ?: return null
        if (values.size < 2) return null
        val path = LlamaBridge.nativeGetLastKvCachePath(ptr) ?: "full"
        return Triple(values[0], values[1] != 0, path)
    }

    /**
     * テキストを実トークナイザでトークナイズしてトークン数だけを返す。
     * プロンプト評価はしないので軽い。失敗時は -1。
     */
    fun countPromptTokens(text: String): Int {
        if (ptr == 0L || text.isEmpty()) return -1
        return LlamaBridge.nativeCountPromptTokens(ptr, text)
    }

    fun interrupt() {
        if (ptr != 0L) LlamaBridge.nativeInterrupt(ptr)
    }

    fun clearInterrupt() {
        if (ptr != 0L) LlamaBridge.nativeClearInterrupt(ptr)
    }

    fun clearKvCache() {
        if (ptr != 0L) LlamaBridge.llamaClearKvCache(ptr)
    }

    val isVisionSupported: Boolean
        get() = ptr != 0L && LlamaBridge.nativeIsVisionSupported(ptr)

    val isAudioSupported: Boolean
        get() = ptr != 0L && LlamaBridge.nativeIsAudioSupported(ptr)

    val audioSampleRate: Int
        get() = if (ptr == 0L) -1 else LlamaBridge.nativeGetAudioSampleRate(ptr)

    fun release() {
        val context = ptr
        if (context == 0L) return
        ptr = 0L
        LlamaBridge.llamaFree(context)
    }
}