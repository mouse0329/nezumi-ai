package com.nezumi_ai.data.repository

import android.content.Context
import android.util.Log
import com.nezumi_ai.data.database.NezumiAiDatabase
import com.nezumi_ai.data.database.dao.ChatSessionDao
import com.nezumi_ai.data.database.dao.SettingsDao
import com.nezumi_ai.data.database.entity.SettingsEntity
import com.nezumi_ai.data.inference.InferenceConfig
import com.nezumi_ai.data.inference.LlamaCppGpuBackend
import com.nezumi_ai.data.inference.MemoryObserver
import com.nezumi_ai.data.inference.ModelFileManager
import com.nezumi_ai.data.inference.ToolPreferences
import com.nezumi_ai.data.memory.MemorySaveMode
import com.nezumi_ai.utils.ImportedModelCapabilityStore
import com.nezumi_ai.utils.PreferencesHelper
import java.io.File
import kotlinx.coroutines.flow.Flow

class SettingsRepository(
    private val dao: SettingsDao,
    private val chatSessionDao: ChatSessionDao
) : com.nezumi_ai.data.repository.ChatHistoryLimitEnforcer {
    companion object {
        private const val BACKEND_CPU = "CPU"
        private const val BACKEND_GPU = "GPU"
        private const val BACKEND_NPU = "NPU"
        private const val MODEL_E2B = "E2B"
        private const val MODEL_E4B = "E4B"
        private const val MODEL_GEMMA4_2B = "GEMMA4_2B"
        private const val MODEL_GEMMA4_4B = "GEMMA4_4B"
        private const val MODEL_IMPORTED = "IMPORTED"
        private const val MODEL_ALL = "ALL"

        fun fromDatabase(database: NezumiAiDatabase): SettingsRepository =
            SettingsRepository(database.settingsDao(), database.chatSessionDao())
    }
    
    fun getSettings(): Flow<SettingsEntity?> = dao.getSettingsFlow()

    private suspend fun currentSettings(): SettingsEntity {
        val existing = dao.getSettings()
        if (existing != null) return existing
        val initial = SettingsEntity()
        dao.insert(initial)
        return dao.getSettings() ?: initial
    }
    
    suspend fun updateModel(model: String) {
        val current = currentSettings()
        dao.update(current.copy(selectedModel = model))
    }
    
    suspend fun updateBackend(backend: String) {
        val current = currentSettings()
        val normalizedBackend = normalizeBackend(backend)
        dao.update(
            current.copy(
                backendType = encodeBackendMap(
                    linkedMapOf(
                        MODEL_E2B to normalizedBackend,
                        MODEL_E4B to normalizedBackend,
                        MODEL_GEMMA4_2B to normalizedBackend,
                        MODEL_GEMMA4_4B to normalizedBackend,
                        MODEL_IMPORTED to normalizedBackend
                    )
                )
            )
        )
    }
    
    suspend fun updateAutoFallback(enabled: Boolean) {
        val current = currentSettings()
        dao.update(current.copy(autoFallback = enabled))
    }
    
    suspend fun initializeSettingsIfNeeded(context: Context) {
        if (dao.getSettings() == null) {
            // llama.rn / Off Grid: 性能クラスタ数を既定にする（全論理コアは使わない）。
            val defaultThreads = runCatching {
                com.nezumi_ai.data.inference.CpuCompatibility.performanceCoreCount()
            }.getOrElse { InferenceConfig.getDefaultThreadCount() }
                .coerceIn(InferenceConfig.MIN_THREADS, InferenceConfig.getMaxThreadCount())
            dao.insert(
                SettingsEntity(
                    llamaCppThreads = defaultThreads
                )
            )
        }
        migrateImportedLiteRtLmStoredPaths(context)
    }

    private suspend fun migrateImportedLiteRtLmStoredPaths(context: Context) {
        val renames = ModelFileManager.migrateImportedLegacyLiteRtLmFiles(context)
        if (renames.isEmpty()) return
        val settings = dao.getSettings() ?: return
        var newSelected = settings.selectedModel
        for ((oldPath, newPath) in renames) {
            if (newSelected == oldPath) {
                newSelected = newPath
            }
            chatSessionDao.updateSelectedModelPath(oldPath, newPath)
        }
        if (newSelected != settings.selectedModel) {
            dao.update(settings.copy(selectedModel = newSelected))
        }
    }

    suspend fun getSelectedModel(): String {
        val current = currentSettings()
        return current.selectedModel
    }

    suspend fun isResourceMonitorEnabled(): Boolean {
        val current = currentSettings()
        return current.resourceMonitorEnabled
    }

    suspend fun updateResourceMonitorEnabled(enabled: Boolean) {
        val current = currentSettings()
        dao.update(current.copy(resourceMonitorEnabled = enabled))
    }

    suspend fun getInferenceConfig(context: Context? = null): InferenceConfig {
        val current = currentSettings()
        val backendForSelected = parseBackendMap(current.backendType)[modelToBackendKey(current.selectedModel)]
            ?: BACKEND_CPU
        val contextWindowForSelected = parseContextWindowMap(current.contextWindowMap)[modelToBackendKey(current.selectedModel)]
            ?: 4096
        val requireMultimodal = context?.let { PreferencesHelper.isRequireMultimodal(it) } ?: false
        return InferenceConfig(
            contextWindow = contextWindowForSelected,
            temperature = current.temperature,
            topP = current.topP,
            maxTopK = current.maxTopK,
            maxTokens = current.maxTokens,
            cloudMaxTokens = current.cloudMaxTokens,
            enableSpeculativeDecoding = current.speculativeDecodingEnabled,
            backendType = backendForSelected,
            llamaCppThreads = current.llamaCppThreads,
            llamaCppGpuLayers = current.llamaCppGpuLayers,
            llamaCppGpuBackend = LlamaCppGpuBackend.normalize(current.llamaCppGpuBackend),
            llamaCppBatchSize = current.llamaCppBatchSize,
            llamaCppUBatchSize = current.llamaCppUBatchSize,
            llamaCppKvUnified = current.llamaCppKvUnified,
            llamaCppNKeep = current.llamaCppNKeep,
            llamaCppRopeFreqBase = current.llamaCppRopeFreqBase,
            llamaCppRopeFreqScale = current.llamaCppRopeFreqScale,
            requireMultimodal = requireMultimodal,
            mtpEnabled = current.mtpEnabled,
            mtpDraftTokens = current.mtpDraftTokens,
            flashAttentionEnabled = current.flashAttentionEnabled,
            dynamicBatchSizeEnabled = current.dynamicBatchSizeEnabled,
            promptBatchSize = current.promptBatchSize,
            generationBatchSize = current.generationBatchSize,
            kvCacheOptimizationEnabled = current.kvCacheOptimizationEnabled,
            contextShiftEnabled = current.contextShiftEnabled
        ).normalized()
    }

    suspend fun getInferenceConfigForModel(
        model: String,
        appContext: android.content.Context? = null,
        probeTemplate: Boolean = true
    ): InferenceConfig {
        val current = currentSettings()
        val backend = getBackendForModel(model)
        val contextWindow = getContextWindowForModel(model)
        val isGemma4 = isBuiltinGemma4Model(model)
        val isGguf = isGgufModel(model)
        val enableThinkingPref = appContext?.let { PreferencesHelper.isEnableThinking(it) } ?: false
        val requireMultimodalPref = appContext?.let { PreferencesHelper.isRequireMultimodal(it) } ?: false
        // ロード開始前の GGUF 全メタデータ走査はここで止まって見える。
        // probeTemplate=false のときは保存済み capability だけで Thinking を決める。
        val hasSavedThinking = isGguf && appContext != null &&
            ImportedModelCapabilityStore.hasThinkingSetting(appContext, model)
        val savedThinkingEnabled = hasSavedThinking && appContext != null &&
            ImportedModelCapabilityStore.get(appContext, model).thinkingEnabled
        val templateDeclaresThinking = probeTemplate && appContext != null &&
            com.nezumi_ai.data.inference.ChatMarkupSpec.fromChatTemplate(
                com.nezumi_ai.data.inference.GgufFormatResolver.resolveChatTemplateText(appContext, model)
            ).supportsThinking
        val ggufThinking = isGguf && appContext != null && when {
            probeTemplate -> templateDeclaresThinking &&
                (!hasSavedThinking || savedThinkingEnabled)
            else -> savedThinkingEnabled
        }
        // 外部インポート LiteRT-LM (.task / .litertlm) も、モデル設定で Thinking を ON にしていれば
        // enable_thinking を SamplerConfig 経由でモデルに渡す。
        val isLiteRtImportedEarly = isLiteRtImportedModel(model)
        val liteRtImportedThinking = isLiteRtImportedEarly && appContext != null &&
            ImportedModelCapabilityStore.get(appContext, model).thinkingEnabled
        val isCloud = com.nezumi_ai.data.inference.cloud.CloudModelId.isCloud(model)
        // クラウド (Ollama / Gemini / Claude / OpenAI 等) はモデル側に Thinking スイッチが無くても
        // `<think>...</think>` や相当タグを吐くことがある。設定のシンキング ON をそのまま渡す。
        val enableThinking = when {
            isGemma4 -> enableThinkingPref
            isGguf -> enableThinkingPref && ggufThinking
            isLiteRtImportedEarly -> enableThinkingPref && liteRtImportedThinking
            isCloud -> enableThinkingPref
            else -> false
        }
        val base = getInferenceConfig(appContext)
        val customStopTokens = if (model.endsWith(".gguf", ignoreCase = true)) {
            getStopTokensForModel(model)
        } else emptyList()
        val isLiteRtImported = isLiteRtImportedEarly
        // Bug fix: LiteRT-LM の埋め込みツールがモデルに渡らない問題の主因。
        //
        // 以前は「Gemma4 は無条件 true / GGUF or インポート LiteRT-LM は capability 参照 / それ以外 false」
        // という単純分岐で、以下の穴があった:
        //   - プレインストール LiteRT-LM モデル (Gemma3n E2B/E4B など) が else に落ち、
        //     プリセットで toolCallingEnabled=true にしても常に false 固定。
        //   - プリセット側の toolCallingEnabled フラグ自体を全く見ておらず、
        //     ユーザーがプリセットでツールコールを OFF にしても config には反映されない。
        //
        // 修正方針:
        //   1) 「モデル自体がツール対応か」の可否判定 (modelSupportsToolCall) を分離。
        //      ビルトイン Gemma4 / プレインストール LiteRT-LM は既定で true。
        //      GGUF / インポート LiteRT-LM は capability ストアを参照。
        //   2) 現在アクティブなプリセットの toolCallingEnabled を SharedPreferences 経由で取得し、
        //      両者の AND を最終値とする (プリセット未選択時はモデル側可否のみで判定)。
        val modelSupportsToolCall = when {
            isGemma4 -> true
            appContext != null && isGguf ->
                ImportedModelCapabilityStore.get(appContext, model).toolCallingEnabled
            appContext != null && isLiteRtImported ->
                ImportedModelCapabilityStore.get(appContext, model).toolCallingEnabled ||
                    // バグ修正 (litertlm でツールが認識されない):
                    //   .litertlm (Gemma 3 / 3n / 4 形式) はツール呼び出しがフォーマットに
                    //   組み込まれており、GGUF のようなチャットテンプレートからの capability
                    //   自動検出経路 (maybeAutoEnableCapabilitiesFromChatTemplate) が存在しない。
                    //   capability 未設定 (既定 false) のままだとプリセットでツールを ON に
                    //   しても enableToolCalling=false となり、LiteRT-LM の Conversation に
                    //   ツールが一切渡らないため、.litertlm は既定でツール対応扱いにする
                    //   (.task は従来通り capability 設定に従う)。
                    model.endsWith(".litertlm", ignoreCase = true)
            // プレインストール LiteRT-LM (Gemma3n など): モデル側は対応可能、プリセット側で制御。
            else -> true
        }
        val presetToolCallingOn = appContext?.let { ctx ->
            runCatching {
                // Bug fix (プリセット解除後もツールが使える):
                //   以前は presetId 空を「未設定 = 制約なし → true」と解釈していたため、
                //   clearCurrentPreset 後も modelSupportsToolCall が true なモデル
                //   (Gemma4 / .litertlm / capability ON の GGUF 等) で enableToolCalling が
                //   立ったままになり、ツールコールが動き続けていた。
                //   PresetRepository.applyActivePresetToolsSync / clearActiveTools は
                //   「プリセット無し = ツール OFF」なので、ここも同じ意味にする。
                if (PreferencesHelper.isPresetDetached(ctx)) {
                    false
                } else {
                    val presetId = PreferencesHelper.getCurrentPresetId(ctx)
                    if (presetId.isBlank()) {
                        false
                    } else {
                        val db = NezumiAiDatabase.getInstance(ctx)
                        val preset = db.presetDao().getById(presetId)
                        // プリセット行が消えている等はツール OFF (誤って全解放しない)。
                        preset?.toolCallingEnabled ?: false
                    }
                }
            }.getOrElse {
                Log.w("SettingsRepository", "Failed to read preset toolCallingEnabled; treating as OFF", it)
                false
            }
        } ?: false
        val enableToolCalling = modelSupportsToolCall && presetToolCallingOn
        Log.d(
            "SettingsRepository",
            "enableToolCalling resolve: model=$model isGemma4=$isGemma4 isGguf=$isGguf " +
                "isLiteRtImported=$isLiteRtImported modelSupportsToolCall=$modelSupportsToolCall " +
                "presetToolCallingOn=$presetToolCallingOn -> $enableToolCalling"
        )
        val maxToolRounds = appContext?.let { ToolPreferences(it).getMaxToolRounds() }
            ?: InferenceConfig.DEFAULT_MAX_TOOL_ROUNDS
        return base.copy(
            backendType = backend,
            contextWindow = contextWindow,
            enableThinking = enableThinking,
            enableSpeculativeDecoding = current.speculativeDecodingEnabled,
            requireMultimodal = requireMultimodalPref,
            customStopTokens = customStopTokens,
            enableToolCalling = enableToolCalling,
            maxToolRounds = maxToolRounds
        ).normalized()
    }

    suspend fun getPreloadMemoryWarningThresholdPercent(): Int {
        val current = currentSettings()
        return current.preloadMemoryWarningThresholdPercent.coerceIn(
            MemoryObserver.MIN_PRELOAD_MEMORY_WARNING_THRESHOLD_PERCENT,
            MemoryObserver.MAX_PRELOAD_MEMORY_WARNING_THRESHOLD_PERCENT
        )
    }

    suspend fun updatePreloadMemoryWarningThresholdPercent(thresholdPercent: Int) {
        val current = currentSettings()
        val clamped = thresholdPercent.coerceIn(
            MemoryObserver.MIN_PRELOAD_MEMORY_WARNING_THRESHOLD_PERCENT,
            MemoryObserver.MAX_PRELOAD_MEMORY_WARNING_THRESHOLD_PERCENT
        )
        dao.update(current.copy(
            preloadMemoryWarningThresholdPercent = clamped,
            lastModified = System.currentTimeMillis()
        ))
    }

    suspend fun getBackendForModel(model: String): String {
        val current = currentSettings()
        val parsed = parseBackendMap(current.backendType)
        val key = modelToBackendKey(model)
        return parsed[key]
            ?: when (key) {
                MODEL_GEMMA4_2B -> parsed[MODEL_E2B]
                MODEL_GEMMA4_4B -> parsed[MODEL_E4B]
                else -> null
            }
            ?: BACKEND_CPU
    }

    suspend fun getContextWindowForModel(model: String): Int {
        val current = currentSettings()
        val parsed = parseContextWindowMap(current.contextWindowMap)
        val key = modelToBackendKey(model)
        val stored = parsed[key]
            ?: when (key) {
                MODEL_GEMMA4_2B -> parsed[MODEL_E2B]
                MODEL_GEMMA4_4B -> parsed[MODEL_E4B]
                else -> null
            }
            ?: 4096
        
 // ユーザー要望: 標準値は 4096 のまま、最大値のみ 128k (131072) まで拡張する。
        //   従来はモデル別に 8192 / 4096 でクリップしていたが、これが原因で
        //   保存済みの大きな値が読み込み時に潰されていた。
        val maxWindow = 131072
        
        return stored.coerceIn(512, maxWindow)
    }

    suspend fun updateInferenceConfig(
        temperature: Float,
        topP: Float,
        maxTopK: Int,
        maxTokens: Int,
        cloudMaxTokens: Int,
        contextWindow: Int = 2048,
        backendType: String,
        backendTargetModel: String = MODEL_E2B
    ) {
        val current = currentSettings()
        val backendMap = parseBackendMap(current.backendType)
        val contextWindowMap = parseContextWindowMap(current.contextWindowMap).toMutableMap()
        val normalizedBackend = normalizeBackend(backendType)
        val target = modelToBackendKey(backendTargetModel)
        
 // ユーザー要望: 標準値は 4096 のまま、最大値のみ 128k (131072) まで拡張する。
        //   保存時にモデル別の上限で潰さないように全モデル 131072 を許容する。
        fun getMaxContextWindow(key: String): Int = 131072
        
        val constrainedWindow = contextWindow.coerceIn(512, getMaxContextWindow(backendTargetModel))
        
        if (target == MODEL_ALL) {
            backendMap[MODEL_E2B] = normalizedBackend
            backendMap[MODEL_E4B] = normalizedBackend
            backendMap[MODEL_GEMMA4_2B] = normalizedBackend
            backendMap[MODEL_GEMMA4_4B] = normalizedBackend
            backendMap[MODEL_IMPORTED] = normalizedBackend
            contextWindowMap[MODEL_E2B] = contextWindow.coerceIn(512, getMaxContextWindow(MODEL_E2B))
            contextWindowMap[MODEL_E4B] = contextWindow.coerceIn(512, getMaxContextWindow(MODEL_E4B))
            contextWindowMap[MODEL_GEMMA4_2B] = contextWindow.coerceIn(512, getMaxContextWindow(MODEL_GEMMA4_2B))
            contextWindowMap[MODEL_GEMMA4_4B] = contextWindow.coerceIn(512, getMaxContextWindow(MODEL_GEMMA4_4B))
            contextWindowMap[MODEL_IMPORTED] = contextWindow.coerceIn(512, getMaxContextWindow(MODEL_IMPORTED))
        } else {
            backendMap[target] = normalizedBackend
            contextWindowMap[target] = constrainedWindow
        }
        val config = InferenceConfig(
            contextWindow = constrainedWindow,
            temperature = temperature,
            topP = topP,
            maxTopK = maxTopK,
            maxTokens = maxTokens,
            cloudMaxTokens = cloudMaxTokens,
            backendType = normalizedBackend
        ).normalized()
        dao.update(
            current.copy(
                contextWindow = config.contextWindow,
                contextWindowMap = encodeContextWindowMap(contextWindowMap),
                temperature = config.temperature,
                topP = config.topP,
                maxTopK = config.maxTopK,
                maxTokens = config.maxTokens,
                cloudMaxTokens = config.cloudMaxTokens,
                backendType = encodeBackendMap(backendMap),
                lastModified = System.currentTimeMillis()
            )
        )
    }


    private fun normalizeBackend(value: String): String {
        return when {
            value.equals(BACKEND_GPU, ignoreCase = true) -> BACKEND_GPU
            value.equals(BACKEND_NPU, ignoreCase = true) -> BACKEND_NPU
            else -> BACKEND_CPU
        }
    }

    private fun modelToBackendKey(model: String): String {
        val trimmed = model.trim()
        val lowered = trimmed.lowercase()
        val isImported =
            (lowered.endsWith(".task") || lowered.endsWith(".litertlm") || lowered.endsWith(".gguf")) &&
                File(trimmed).isAbsolute
        return when {
            trimmed.equals(MODEL_ALL, ignoreCase = true) -> MODEL_ALL
            trimmed.equals("Gemma4-2B", ignoreCase = true) -> MODEL_GEMMA4_2B
            trimmed.equals("Gemma4-4B", ignoreCase = true) -> MODEL_GEMMA4_4B
            trimmed.equals(MODEL_E4B, ignoreCase = true) -> MODEL_E4B
            trimmed.equals(MODEL_IMPORTED, ignoreCase = true) -> MODEL_IMPORTED
            isImported -> MODEL_IMPORTED
            else -> MODEL_E2B
        }
    }

    private fun parseBackendMap(raw: String): LinkedHashMap<String, String> {
        val normalizedRaw = raw.trim()
        val allValue = when {
            normalizedRaw.equals(BACKEND_GPU, ignoreCase = true) -> BACKEND_GPU
            normalizedRaw.equals(BACKEND_NPU, ignoreCase = true) -> BACKEND_NPU
            normalizedRaw.equals(BACKEND_CPU, ignoreCase = true) -> BACKEND_CPU
            else -> null
        }
        if (allValue != null) {
            return linkedMapOf(
                MODEL_E2B to allValue,
                MODEL_E4B to allValue,
                MODEL_GEMMA4_2B to allValue,
                MODEL_GEMMA4_4B to allValue,
                MODEL_IMPORTED to allValue
            )
        }

        val map = linkedMapOf(
            MODEL_E2B to BACKEND_CPU,
            MODEL_E4B to BACKEND_CPU,
            MODEL_GEMMA4_2B to BACKEND_CPU,
            MODEL_GEMMA4_4B to BACKEND_CPU,
            MODEL_IMPORTED to BACKEND_CPU
        )
        normalizedRaw.split(';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { entry ->
                val pair = entry.split('=', limit = 2)
                if (pair.size != 2) return@forEach
                val key = pair[0].trim().uppercase()
                val value = normalizeBackend(pair[1].trim())
                when (key) {
                    MODEL_E2B, MODEL_E4B, MODEL_GEMMA4_2B, MODEL_GEMMA4_4B, MODEL_IMPORTED -> map[key] = value
                }
            }
        return map
    }

    suspend fun getSystemPrompt(): String {
        val current = currentSettings()
        return current.systemPrompt
    }

    suspend fun isGemmaThinkingEnabled(): Boolean = true

    suspend fun updateGemmaThinkingEnabled(enabled: Boolean) {
        val current = currentSettings()
        dao.update(
            current.copy(
                gemmaThinkingEnabled = enabled,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun getMemorySaveMode(): MemorySaveMode {
        val current = currentSettings()
        return runCatching { MemorySaveMode.valueOf(current.memorySaveMode) }
            // v2.1+ デフォルト: LLM が明示的に save_memory ツールを呼んだときのみ保存。
            .getOrDefault(MemorySaveMode.TOOL_ONLY)
    }

    suspend fun updateMemorySaveMode(mode: MemorySaveMode) {
        val current = currentSettings()
        dao.update(
            current.copy(
                memorySaveMode = mode.name,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun isSpeculativeDecodingEnabled(): Boolean {
        val current = currentSettings()
        return current.speculativeDecodingEnabled
    }

    suspend fun updateSpeculativeDecodingEnabled(enabled: Boolean) {
        val current = currentSettings()
        dao.update(
            current.copy(
                speculativeDecodingEnabled = enabled,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun saveCurrentSessionId(sessionId: Long) {
        val current = currentSettings()
        dao.update(current.copy(currentSessionId = sessionId))
    }

    suspend fun loadCurrentSessionId(): Long {
        val current = currentSettings()
        return current.currentSessionId
    }

    /**
     * LiteRT-LM では [InferenceConfig.enableThinking] による `enable_thinking` 送信を優先しつつ、
     * 必要に応じてプロンプト先頭に `<|think|>` を注入して思考モードを明示する。
     * この注入は Thinking モード時のみ有効化される。
     */
    suspend fun shouldInjectGemmaThinkTrigger(): Boolean = true

    private fun isBuiltinGemma4Model(model: String): Boolean {
        val t = model.trim()
        return t.equals("Gemma4-2B", ignoreCase = true) ||
            t.equals("Gemma4-4B", ignoreCase = true)
    }

    private fun isGgufModel(model: String): Boolean {
        val t = model.trim()
        return t.lowercase().endsWith(".gguf") && java.io.File(t).isAbsolute
    }

    private fun isLiteRtImportedModel(model: String): Boolean {
        val t = model.trim().lowercase()
        return java.io.File(model).isAbsolute &&
            (t.endsWith(".litertlm") || t.endsWith(".task"))
    }

    /** チャット画面の「このチャットでシンキングOFF」トグルを出すか（GGUF / LiteRT-LM は設定で Thinking 有効時のみ） */
    fun modelSupportsGemmaThinking(model: String, appContext: android.content.Context? = null): Boolean {
        if (isBuiltinGemma4Model(model)) return true
        if (com.nezumi_ai.data.inference.cloud.CloudModelId.isCloud(model)) {
            return com.nezumi_ai.data.inference.cloud.CloudThinkingEffort.controlForModel(model).showToggle
        }
        val ctx = appContext ?: return false
        if (isGgufModel(model)) {
            // テンプレートが Thinking を宣言していても、モデル設定で明示 OFF なら UI を出さない。
            // （SamplerConfig 側の ggufThinking 判定と同じ条件にする）
            val templateDeclaresThinking =
                com.nezumi_ai.data.inference.ChatMarkupSpec.fromChatTemplate(
                    com.nezumi_ai.data.inference.GgufFormatResolver.resolveChatTemplateText(ctx, model)
                ).supportsThinking
            if (!templateDeclaresThinking) return false
            return !ImportedModelCapabilityStore.hasThinkingSetting(ctx, model) ||
                ImportedModelCapabilityStore.get(ctx, model).thinkingEnabled
        }
        // 外部インポート LiteRT-LM (.task / .litertlm) はモデル設定で Thinking を ON にしたときのみ表示する。
        if (isLiteRtImportedModel(model)) {
            return ImportedModelCapabilityStore.get(ctx, model).thinkingEnabled
        }
        return false
    }

    suspend fun remapImportedModelPath(oldPath: String, newPath: String) {
        val oldCanon = runCatching { File(oldPath).canonicalPath }.getOrElse { oldPath.trim() }
        val current = currentSettings()
        val sel = current.selectedModel.trim()
        val newSel = runCatching {
            if (File(sel).canonicalPath == oldCanon) newPath else sel
        }.getOrElse { sel }

        val stopMap = parseStopTokensMap(current.stopTokensMap).toMutableMap()
        var tokens = stopMap.remove(oldPath)
        if (tokens == null) {
            val matchKey = stopMap.keys.firstOrNull { key ->
                runCatching { File(key).canonicalPath }.getOrNull() == oldCanon
            }
            if (matchKey != null) tokens = stopMap.remove(matchKey)
        }
        if (!tokens.isNullOrEmpty()) stopMap[newPath] = tokens

        dao.update(
            current.copy(
                selectedModel = newSel,
                stopTokensMap = encodeStopTokensMap(stopMap),
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun updateSystemPrompt(prompt: String) {
        val current = currentSettings()
        dao.update(current.copy(systemPrompt = prompt, lastModified = System.currentTimeMillis()))
    }

    suspend fun getUserName(): String {
        val current = currentSettings()
        return current.userName
    }

    suspend fun updateUserName(name: String) {
        val current = currentSettings()
        dao.update(current.copy(userName = name, lastModified = System.currentTimeMillis()))
    }

    private fun encodeBackendMap(map: Map<String, String>): String {
        val e2b = normalizeBackend(map[MODEL_E2B] ?: BACKEND_CPU)
        val e4b = normalizeBackend(map[MODEL_E4B] ?: BACKEND_CPU)
        val gemma42b = normalizeBackend(map[MODEL_GEMMA4_2B] ?: e2b)
        val gemma44b = normalizeBackend(map[MODEL_GEMMA4_4B] ?: e4b)
        val imported = normalizeBackend(map[MODEL_IMPORTED] ?: BACKEND_CPU)
        return "$MODEL_E2B=$e2b;$MODEL_E4B=$e4b;$MODEL_GEMMA4_2B=$gemma42b;$MODEL_GEMMA4_4B=$gemma44b;$MODEL_IMPORTED=$imported"
    }

    private fun parseContextWindowMap(raw: String): LinkedHashMap<String, Int> {
 // ユーザー要望: 全モデルの標準値を 4096 に統一する。
        //   従来は Gemma4 だけ 8192 を初期値にしていたが、これが
        //   「Gemma4 の標準値が 8192 になる」後退の一因になっていた。
        val map = linkedMapOf(
            MODEL_E2B to 4096,
            MODEL_E4B to 4096,
            MODEL_GEMMA4_2B to 4096,
            MODEL_GEMMA4_4B to 4096,
            MODEL_IMPORTED to 4096
        )
        if (raw.trim().isEmpty()) {
            return map
        }
        raw.trim().split(';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { entry ->
                val pair = entry.split('=', limit = 2)
                if (pair.size != 2) return@forEach
                val key = pair[0].trim().uppercase()
                val value = try {
                    pair[1].trim().toInt().coerceIn(
                        InferenceConfig.MIN_CONTEXT_WINDOW,
                        InferenceConfig.MAX_CONTEXT_WINDOW
                    )
                } catch (e: Exception) {
                    4096
                }
 // ユーザー要望: モデル別の上限クリップを廃止し、
                //   全モデルで 128k (131072) まで保存可能にする。
                when (key) {
                    MODEL_E2B, MODEL_E4B, MODEL_GEMMA4_2B, MODEL_GEMMA4_4B, MODEL_IMPORTED ->
                        map[key] = value.coerceIn(512, InferenceConfig.MAX_CONTEXT_WINDOW)
                }
            }
        return map
    }

    private fun encodeContextWindowMap(map: Map<String, Int>): String {
        val e2b = map[MODEL_E2B]?.coerceIn(
            InferenceConfig.MIN_CONTEXT_WINDOW,
            InferenceConfig.MAX_CONTEXT_WINDOW
        ) ?: 4096
        val e4b = map[MODEL_E4B]?.coerceIn(
            InferenceConfig.MIN_CONTEXT_WINDOW,
            InferenceConfig.MAX_CONTEXT_WINDOW
        ) ?: 4096
 // ユーザー要望: 保存時の Gemma4 専用上限クリップ (8192) を廃止し、
        //   全モデルで 128k (131072) を上限とする。標準値は 4096。
        val gemma42b = map[MODEL_GEMMA4_2B]?.coerceIn(
            InferenceConfig.MIN_CONTEXT_WINDOW,
            InferenceConfig.MAX_CONTEXT_WINDOW
        ) ?: 4096
        val gemma44b = map[MODEL_GEMMA4_4B]?.coerceIn(
            InferenceConfig.MIN_CONTEXT_WINDOW,
            InferenceConfig.MAX_CONTEXT_WINDOW
        ) ?: 4096
        val imported = map[MODEL_IMPORTED]?.coerceIn(
            InferenceConfig.MIN_CONTEXT_WINDOW,
            InferenceConfig.MAX_CONTEXT_WINDOW
        ) ?: 4096
        return "$MODEL_E2B=$e2b;$MODEL_E4B=$e4b;$MODEL_GEMMA4_2B=$gemma42b;$MODEL_GEMMA4_4B=$gemma44b;$MODEL_IMPORTED=$imported"
    }

    suspend fun updateContextWindowForModel(model: String, contextWindow: Int) {
        val current = currentSettings()
        val map = parseContextWindowMap(current.contextWindowMap).toMutableMap()
        val key = modelToBackendKey(model)
 // ユーザー要望: モデル別の上限クリップ (Gemma4=8192 / その他=4096) を廃止し、
        //   全モデルで 128k (131072) を上限とする。
        map[key] = contextWindow.coerceIn(
            InferenceConfig.MIN_CONTEXT_WINDOW,
            InferenceConfig.MAX_CONTEXT_WINDOW
        )
        dao.update(
            current.copy(
                contextWindowMap = encodeContextWindowMap(map),
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun getStopTokensForModel(modelPath: String): List<String> {
        val raw = currentSettings().stopTokensMap
        return parseStopTokensMap(raw)[modelPath] ?: emptyList()
    }

    suspend fun updateStopTokensForModel(modelPath: String, tokens: List<String>) {
        val current = currentSettings()
        val map = parseStopTokensMap(current.stopTokensMap).toMutableMap()
        if (tokens.isEmpty()) map.remove(modelPath) else map[modelPath] = tokens
        dao.update(current.copy(stopTokensMap = encodeStopTokensMap(map), lastModified = System.currentTimeMillis()))
    }

    private fun parseStopTokensMap(raw: String): Map<String, List<String>> {
        if (raw.isBlank()) return emptyMap()
        return raw.split('|')
            .mapNotNull { entry ->
                val idx = entry.indexOf('=')
                if (idx < 1) return@mapNotNull null
                val path = entry.substring(0, idx)
                val tokens = entry.substring(idx + 1).split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (tokens.isEmpty()) null else path to tokens
            }.toMap()
    }

    private fun encodeStopTokensMap(map: Map<String, List<String>>): String =
        map.entries.joinToString("|") { (path, tokens) -> "$path=${tokens.joinToString(",")}" }

    suspend fun getLlamaCppThreads(): Int {
        return currentSettings().llamaCppThreads
    }

    suspend fun updateLlamaCppThreads(threads: Int) {
        val current = currentSettings()
        val clamped = threads.coerceIn(
            InferenceConfig.MIN_THREADS,
            InferenceConfig.getMaxThreadCount()
        )
        dao.update(
            current.copy(
                llamaCppThreads = clamped,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun getLlamaCppGpuLayers(): Int {
        return currentSettings().llamaCppGpuLayers.coerceIn(0, 128)
    }

    suspend fun updateLlamaCppGpuLayers(layers: Int) {
        val current = currentSettings()
        val clamped = layers.coerceIn(0, 128)
        dao.update(
            current.copy(
                llamaCppGpuLayers = clamped,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun getLlamaCppGpuBackend(): String {
        return LlamaCppGpuBackend.normalize(currentSettings().llamaCppGpuBackend)
    }

    suspend fun updateLlamaCppGpuBackend(backend: String) {
        val current = currentSettings()
        dao.update(
            current.copy(
                llamaCppGpuBackend = LlamaCppGpuBackend.normalize(backend),
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun getLlamaCppBatchSize(): Int {
        return currentSettings().llamaCppBatchSize
    }

    suspend fun updateLlamaCppBatchSize(batchSize: Int) {
        val current = currentSettings()
        val clamped = batchSize.coerceIn(32, 2048)
        dao.update(
            current.copy(
                llamaCppBatchSize = clamped,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun getLlamaCppUBatchSize(): Int {
        return currentSettings().llamaCppUBatchSize
    }

    suspend fun updateLlamaCppUBatchSize(uBatchSize: Int) {
        val current = currentSettings()
        val clamped = uBatchSize.coerceIn(32, 2048)
        dao.update(
            current.copy(
                llamaCppUBatchSize = clamped,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun getLlamaCppKvUnified(): Boolean {
        return currentSettings().llamaCppKvUnified
    }

    suspend fun updateLlamaCppKvUnified(enabled: Boolean) {
        val current = currentSettings()
        dao.update(
            current.copy(
                llamaCppKvUnified = enabled,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun getLlamaCppNKeep(): Int {
        return currentSettings().llamaCppNKeep
    }

    suspend fun updateLlamaCppNKeep(nKeep: Int) {
        val current = currentSettings()
        val clamped = nKeep.coerceIn(0, 10000)
        dao.update(
            current.copy(
                llamaCppNKeep = clamped,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun getLlamaCppRopeFreqBase(): Float {
        return currentSettings().llamaCppRopeFreqBase
    }

    suspend fun updateLlamaCppRopeFreqBase(ropeFreqBase: Float) {
        val current = currentSettings()
        // Qwen3.5 の学習値は 10000000。旧上限 1000000 だと正しい上書きすら保存できなかった。
        // 0 は GGUF メタデータ（llama.cpp 既定）。
        val clamped = ropeFreqBase.coerceIn(0.0f, 100_000_000.0f)
        dao.update(
            current.copy(
                llamaCppRopeFreqBase = clamped,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun getLlamaCppRopeFreqScale(): Float {
        return currentSettings().llamaCppRopeFreqScale
    }

    suspend fun updateLlamaCppRopeFreqScale(ropeFreqScale: Float) {
        val current = currentSettings()
        val clamped = ropeFreqScale.coerceIn(0.1f, 10.0f)
        dao.update(
            current.copy(
                llamaCppRopeFreqScale = clamped,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun getChatHistoryLimit(): Int {
        return currentSettings().chatHistoryLimit
    }

    suspend fun updateChatHistoryLimit(limit: Int) {
        val current = currentSettings()
        dao.update(
            current.copy(
                chatHistoryLimit = limit,
                lastModified = System.currentTimeMillis()
            )
        )
        // Bug fix: 上限を変更した直後に最新の上限で古いセッションを即時削除させる。
        runCatching { enforceChatHistoryLimit() }
    }

    override suspend fun enforceChatHistoryLimit() {
        val limit = getChatHistoryLimit()
        if (limit <= 0) return // -1 means unlimited

        // Bug fix: ピン留め・incognito を除いた「保存対象」セッション数で上限を判定する。
        val currentCount = chatSessionDao.getRegularSessionCount()
        if (currentCount > limit) {
            val toDelete = currentCount - limit
            chatSessionDao.deleteOldestSessions(toDelete)
        }
    }

    // Performance optimization settings
    suspend fun isMtpEnabled(): Boolean {
        return currentSettings().mtpEnabled
    }

    suspend fun updateMtpEnabled(enabled: Boolean) {
        val current = currentSettings()
        dao.update(
            current.copy(
                mtpEnabled = enabled,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun getMtpDraftTokens(): Int {
        return currentSettings().mtpDraftTokens.coerceIn(1, 16)
    }

    suspend fun updateMtpDraftTokens(tokens: Int) {
        val current = currentSettings()
        val clamped = tokens.coerceIn(1, 16)
        dao.update(
            current.copy(
                mtpDraftTokens = clamped,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun isFlashAttentionEnabled(): Boolean {
        return currentSettings().flashAttentionEnabled
    }

    suspend fun updateFlashAttentionEnabled(enabled: Boolean) {
        val current = currentSettings()
        dao.update(
            current.copy(
                flashAttentionEnabled = enabled,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun isDynamicBatchSizeEnabled(): Boolean {
        return currentSettings().dynamicBatchSizeEnabled
    }

    suspend fun updateDynamicBatchSizeEnabled(enabled: Boolean) {
        val current = currentSettings()
        dao.update(
            current.copy(
                dynamicBatchSizeEnabled = enabled,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun getPromptBatchSize(): Int {
        return currentSettings().promptBatchSize.coerceIn(32, 2048)
    }

    suspend fun updatePromptBatchSize(size: Int) {
        val current = currentSettings()
        val clamped = size.coerceIn(32, 2048)
        dao.update(
            current.copy(
                promptBatchSize = clamped,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun getGenerationBatchSize(): Int {
        return currentSettings().generationBatchSize.coerceIn(32, 2048)
    }

    suspend fun updateGenerationBatchSize(size: Int) {
        val current = currentSettings()
        val clamped = size.coerceIn(32, 2048)
        dao.update(
            current.copy(
                generationBatchSize = clamped,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun isKvCacheOptimizationEnabled(): Boolean {
        return currentSettings().kvCacheOptimizationEnabled
    }

    suspend fun updateKvCacheOptimizationEnabled(enabled: Boolean) {
        val current = currentSettings()
        dao.update(
            current.copy(
                kvCacheOptimizationEnabled = enabled,
                lastModified = System.currentTimeMillis()
            )
        )
    }

    suspend fun isContextShiftEnabled(): Boolean {
        return currentSettings().contextShiftEnabled
    }

    suspend fun updateContextShiftEnabled(enabled: Boolean) {
        val current = currentSettings()
        dao.update(
            current.copy(
                contextShiftEnabled = enabled,
                lastModified = System.currentTimeMillis()
            )
        )
    }
}
