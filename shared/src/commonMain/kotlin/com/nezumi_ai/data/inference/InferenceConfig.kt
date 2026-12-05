package com.nezumi_ai.data.inference

import com.nezumi_ai.data.database.availableProcessorCount
import kotlin.math.roundToInt

data class InferenceConfig(
    val contextWindow: Int = 2048,
    val temperature: Float = 0.7f,
    val maxTopK: Int = 40,
    val maxTokens: Int = 1024,
    val cloudMaxTokens: Int = 8192,
    val topP: Float = 0.95f,
    /** LiteRT-LM の投機的デコーディング有効化（推論高速化。デフォルトはオフ） */
    val enableThinking: Boolean = false,
    /** 思考強度 (low / medium / high)。クラウドはサービス別に保持した値を載せる。 */
    val thinkingEffort: String = "low",
    val enableSpeculativeDecoding: Boolean = false,
    val backendType: String = "CPU",
    /** LiteRT-LM のロード時に vision/audio executor を必須化する。 */
    val requireMultimodal: Boolean = false,
    // llama.cpp settings (最適化版 - Gallery 相準化)
    val llamaCppThreads: Int = getDefaultThreadCount(),
    val llamaCppGpuLayers: Int = 99,
    val llamaCppGpuBackend: String = LlamaCppGpuBackend.CPU,
 val llamaCppBatchSize: Int = 512, 
    val llamaCppUBatchSize: Int = 512,  // n_ubatch を独立制御できるように準備
    val llamaCppKvUnified: Boolean = true,  // KV 統合をデフォルトで有効化
    val llamaCppNKeep: Int = 0,  // KV キャッシュ無効化
    // 0 = GGUF の rope_freq_base を使う（llama-cli / llama.rn と同じ）。
    // 500000 は Llama 3 の値であり、Qwen3.5 (10000000) などに強制すると M-RoPE が壊れて
    // 画像つき生成が同じトークンの繰り返しになる。
    val llamaCppRopeFreqBase: Float = 0.0f,
    val llamaCppRopeFreqScale: Float = 1.0f,  // 標準値
    /** モデルパスに紐付いたカスタムストップトークン（カンマ区切り）。空の場合はデフォルトのみ使用 */
    val customStopTokens: List<String> = emptyList(),
    /** ツール呼び出しを有効化（LiteRT-LM / GGUF） */
    val enableToolCalling: Boolean = false,
    /**
     * 1 応答あたりのツール周回上限。
     * [enableToolCalling] が false のときはエンジン側で 1 に落とす。
     */
    val maxToolRounds: Int = 5,
    // Performance optimization settings
    val mtpEnabled: Boolean = false,  // Multi-Token Prediction (投機的デコーディング)
    val mtpDraftTokens: Int = 5,  // MTP draft token count (1-16)
    val flashAttentionEnabled: Boolean = true,  // llama.rn 相当。既定 off だと prefill が遅い
    val dynamicBatchSizeEnabled: Boolean = true,  // 動的バッチサイズ調整
    val promptBatchSize: Int = 512,  // プロンプト処理用バッチサイズ
    val generationBatchSize: Int = 128,  // トークン生成用バッチサイズ
    val kvCacheOptimizationEnabled: Boolean = true,  // KVキャッシュ最適化
    val contextShiftEnabled: Boolean = true  // コンテキストシフト有効化
) {
    data class GgufConfig(
        val nThreads: Int = 4,
        val nBatch: Int = 512,
        val nUBatch: Int = 512,
        val nGpuLayers: Int = 99,
        val kvUnified: Boolean = true,
        val ropeFreqBase: Float = 0.0f,
        val ropeFreqScale: Float = 1.0f
    )

    data class LiteRtConfig(
        val enableThinking: Boolean = false,
        val enableSpeculativeDecoding: Boolean = false,
        val requireMultimodal: Boolean = false
    )

    val ggufConfig: GgufConfig
        get() = GgufConfig(
            nThreads = llamaCppThreads,
            nBatch = llamaCppBatchSize,
            nUBatch = llamaCppUBatchSize,
            nGpuLayers = llamaCppGpuLayers,
            kvUnified = llamaCppKvUnified,
            ropeFreqBase = llamaCppRopeFreqBase,
            ropeFreqScale = llamaCppRopeFreqScale
        )

    val liteRtConfig: LiteRtConfig
        get() = LiteRtConfig(
            enableThinking = enableThinking,
            enableSpeculativeDecoding = enableSpeculativeDecoding,
            requireMultimodal = requireMultimodal
        )

    companion object {
        const val MIN_CONTEXT_WINDOW = 512
        const val MAX_CONTEXT_WINDOW = 131072
        const val MIN_TEMPERATURE = 0.0f
        const val MAX_TEMPERATURE = 2.0f
        const val MIN_TOP_K = 1
        const val MAX_TOP_K = 128
        const val MIN_MAX_TOKENS = 64
        const val MAX_MAX_TOKENS = 4096
        const val MIN_CLOUD_MAX_TOKENS = 64
        const val MAX_CLOUD_MAX_TOKENS = 131072
        const val MIN_TOP_P = 0.0f
        const val MAX_TOP_P = 1.0f
        const val MIN_THREADS = 1
        const val MIN_BATCH_SIZE = 32
        const val MAX_BATCH_SIZE = 2048
        const val MIN_UBATCH_SIZE = 32
        const val MAX_UBATCH_SIZE = 2048
        const val MIN_MAX_TOOL_ROUNDS = 1
        const val MAX_MAX_TOOL_ROUNDS = 20
        const val DEFAULT_MAX_TOOL_ROUNDS = 5

        fun getDefaultThreadCount(): Int {
            // llama.rn 既定に合わせる: 4 コア機は 2、それ以外は最大 4（性能コア想定）。
            // Android 実機の性能クラスタ数は CpuCompatibility.performanceCoreCount 側で上書きする。
            val availableCores = availableProcessorCount().coerceAtLeast(MIN_THREADS)
            val llamaRnDefault = if (availableCores <= 4) availableCores.coerceAtMost(2).coerceAtLeast(MIN_THREADS) else 4
            return llamaRnDefault.coerceIn(MIN_THREADS, availableCores)
        }

        fun getMaxThreadCount(): Int {
            return availableProcessorCount().coerceAtLeast(MIN_THREADS)
        }
    }

    fun normalized(): InferenceConfig {
        val normalizedContext = contextWindow.coerceIn(MIN_CONTEXT_WINDOW, MAX_CONTEXT_WINDOW)
        val normalizedTemp = temperature.coerceIn(MIN_TEMPERATURE, MAX_TEMPERATURE)
        val normalizedTopK = maxTopK.coerceIn(MIN_TOP_K, MAX_TOP_K)
        val normalizedMaxTokens = maxTokens.coerceIn(MIN_MAX_TOKENS, MAX_MAX_TOKENS)
        val normalizedCloudMaxTokens = cloudMaxTokens.coerceIn(MIN_CLOUD_MAX_TOKENS, MAX_CLOUD_MAX_TOKENS)
        val normalizedTopP = topP.coerceIn(MIN_TOP_P, MAX_TOP_P)
        val normalizedBatchSize = llamaCppBatchSize.coerceIn(MIN_BATCH_SIZE, MAX_BATCH_SIZE)
        val normalizedUBatchSize = llamaCppUBatchSize.coerceIn(MIN_UBATCH_SIZE, MAX_UBATCH_SIZE)
        val normalizedBackend = when (backendType.uppercase()) {
            "GPU" -> "GPU"
            "NPU" -> "NPU"
            else -> "CPU"
        }
        val normalizedGpuBackend = LlamaCppGpuBackend.normalize(llamaCppGpuBackend)
        
        return copy(
            contextWindow = normalizedContext,
            temperature = normalizedTemp,
            maxTopK = normalizedTopK,
            maxTokens = normalizedMaxTokens,
            cloudMaxTokens = normalizedCloudMaxTokens,
            topP = normalizedTopP,
            llamaCppBatchSize = normalizedBatchSize,
            llamaCppUBatchSize = normalizedUBatchSize,
            backendType = normalizedBackend,
            llamaCppGpuBackend = normalizedGpuBackend,
            requireMultimodal = requireMultimodal,
            customStopTokens = customStopTokens.map { it.trim() }.filter { it.isNotEmpty() },
            enableToolCalling = enableToolCalling,
            maxToolRounds = maxToolRounds.coerceIn(MIN_MAX_TOOL_ROUNDS, MAX_MAX_TOOL_ROUNDS)
        )
    }

    fun forModelLoad(): InferenceConfig {
        return InferenceConfig(
            contextWindow = contextWindow,
            backendType = backendType,
            requireMultimodal = requireMultimodal,
            llamaCppThreads = llamaCppThreads,
            llamaCppGpuLayers = llamaCppGpuLayers,
            llamaCppGpuBackend = llamaCppGpuBackend,
            llamaCppBatchSize = llamaCppBatchSize,
            llamaCppUBatchSize = llamaCppUBatchSize,
            llamaCppKvUnified = llamaCppKvUnified,
            llamaCppNKeep = llamaCppNKeep,
            llamaCppRopeFreqBase = llamaCppRopeFreqBase,
            llamaCppRopeFreqScale = llamaCppRopeFreqScale
        )
    }
}
