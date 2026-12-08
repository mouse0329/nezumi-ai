package com.nezumi_ai.utils

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import com.nezumi_ai.data.inference.prompt.ModelNameHeuristics
import com.nezumi_ai.sd.SdScheduler
import java.security.MessageDigest

object PreferencesHelper {
    private const val PREF_NAME = "app_prefs"
    private const val KEY_FIRST_LAUNCH = "first_launch"
    private const val KEY_INITIAL_SETUP_COMPLETED = "initial_setup_completed"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_SD_MODEL_PATH = "sd_model_path"
    private const val KEY_SD_BACKEND = "sd_backend"
    private const val KEY_SD_STEPS = "sd_steps"
    private const val KEY_SD_CFG = "sd_cfg"
    private const val KEY_SD_SCHEDULER = "sd_scheduler"
    private const val KEY_SD_PROMPT = "sd_prompt"
    private const val KEY_SD_NEGATIVE_PROMPT = "sd_negative_prompt"
    private const val KEY_CURRENT_PRESET_ID = "current_preset_id"
    private const val KEY_PRESET_DETACHED = "preset_detached"
    private const val KEY_PRESET_MODEL_OVERRIDE = "preset_model_override"
    private const val KEY_PRESET_PINS = "preset_pins"
    private const val KEY_DEFAULT_PRESET_DISMISSED = "default_preset_dismissed"
    private const val KEY_BRAVE_SEARCH_API_KEY = "brave_search_api_key"
    private const val KEY_ENABLE_THINKING = "enable_thinking"
    private const val KEY_THINKING_EFFORT = "thinking_effort"
    private const val KEY_REQUIRE_MULTIMODAL = "require_multimodal"
    private const val KEY_LLAMACPP_IMAGE_MAX_TOKENS = "llamacpp_image_max_tokens"
    private const val KEY_LLAMACPP_PROJECTOR_USE_GPU = "llamacpp_projector_use_gpu"
    private const val KEY_LLAMACPP_IMAGE_RESIZE_MAX_DIM = "llamacpp_image_resize_max_dim"
    private const val KEY_LLAMACPP_VISION_THREADS = "llamacpp_vision_threads"
    private const val KEY_LLAMACPP_THREADS_BATCH = "llamacpp_threads_batch"
    private const val KEY_LLAMACPP_REPEAT_PENALTY = "llamacpp_repeat_penalty"
    private const val KEY_LLAMACPP_REPEAT_LAST_N = "llamacpp_repeat_last_n"
    private const val KEY_LLAMACPP_SEED = "llamacpp_seed"
    private const val KEY_LLAMACPP_USE_MMAP = "llamacpp_use_mmap"
    private const val KEY_LLAMACPP_USE_MLOCK = "llamacpp_use_mlock"
    private const val KEY_LLAMACPP_OFFLOAD_KQV = "llamacpp_offload_kqv"
    private const val KEY_LLAMACPP_CACHE_TYPE_K = "llamacpp_cache_type_k"
    private const val KEY_LLAMACPP_CACHE_TYPE_V = "llamacpp_cache_type_v"
    private const val KEY_SECRET_MODE_PIN_HASH = "secret_mode_pin_hash"
    private const val KEY_SECRET_MODE_ENABLED = "secret_mode_enabled"
    private const val KEY_ALWAYS_LOCK_ENABLED = "always_lock_enabled"
    private const val KEY_STOP_KEYBOARD_LEARNING = "stop_keyboard_learning"
    private const val KEY_SD_USE_OPENCL = "sd_use_opencl"
    private const val KEY_MINIAPP_DEV_MODE = "miniapp_dev_mode"
    private const val KEY_SHOW_MINIAPPS = "show_miniapps"
 // 新設: 全般タブで切り替えられる UI 表示オプション。既定はいずれも「表示しない」。
    private const val KEY_SHOW_CONTEXT_METER = "show_context_meter"
    private const val KEY_SHOW_ENGINE_LOAD_LOG = "show_engine_load_log"
    private const val KEY_SHOW_TPS = "show_tps"
    private const val KEY_SHOW_TTFT = "show_ttft"
 // スクリーンショット無効化 (FLAG_SECURE を常時有効化するかどうか)
    private const val KEY_DISABLE_SCREENSHOT = "disable_screenshot"
 // アプリ UI の言語 (i18n)。SYSTEM / JA / EN のいずれか。
    private const val KEY_LANGUAGE = "app_language"
    // ロード中のプロセス無応答タイムアウト (ms) / 生成出力ストールタイムアウト (ms)
    private const val KEY_MODEL_LOAD_TIMEOUT_MS = "model_load_timeout_ms"
    private const val KEY_GENERATION_STALL_TIMEOUT_MS = "generation_stall_timeout_ms"
    private const val DEFAULT_MODEL_LOAD_TIMEOUT_MS = 30_000
    private const val DEFAULT_GENERATION_STALL_TIMEOUT_MS = 180_000
    private const val MIN_MODEL_LOAD_TIMEOUT_MS = 5_000
    private const val MAX_MODEL_LOAD_TIMEOUT_MS = 300_000

    // Local OpenAI / llama.cpp compatible HTTP API server
    private const val KEY_LOCAL_API_SERVER_ENABLED = "local_api_server_enabled"
    private const val KEY_LOCAL_API_SERVER_PORT = "local_api_server_port"
    private const val KEY_LOCAL_API_SERVER_API_KEY = "local_api_server_api_key"
    private const val KEY_LOCAL_API_SERVER_BIND = "local_api_server_bind"
    const val LOCAL_API_BIND_LOOPBACK = "127.0.0.1"
    const val LOCAL_API_BIND_ALL = "0.0.0.0"
    const val DEFAULT_LOCAL_API_PORT = 8080

    const val THEME_SYSTEM = "SYSTEM"
    const val THEME_LIGHT = "LIGHT"
    const val THEME_DARK = "DARK"

    // i18n: 設定画面の「全般」から切り替えられる UI 言語。
    //  - LANG_SYSTEM: 端末デフォルトのロケールに追従
    //  - LANG_JA / LANG_EN: 明示的に日本語 / 英語に固定
    const val LANG_SYSTEM = "SYSTEM"
    const val LANG_JA = "JA"
    const val LANG_EN = "EN"

    // シンキングの推論エフォート (添付シートの Low / Medium / High セグメント)。
    //   値はチャットテンプレ系エンジンの `reasoning_effort` に合わせて小文字で保持する。
    const val THINKING_EFFORT_LOW = "low"
    const val THINKING_EFFORT_MEDIUM = "medium"
    const val THINKING_EFFORT_HIGH = "high"
    // 初回起動時の既定値 (モック仕様: Thinking ON / effort Low)。
    const val DEFAULT_THINKING_EFFORT = THINKING_EFFORT_LOW
    // 従来互換の全レベル (テンプレート非対応モデルへのフォールバック用)。
    val ALL_THINKING_EFFORTS = listOf(THINKING_EFFORT_LOW, THINKING_EFFORT_MEDIUM, THINKING_EFFORT_HIGH)

    private fun getSharedPreferences(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }

    private fun hashPin(pin: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val digest = md.digest(pin.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun isFirstLaunch(context: Context): Boolean {
        val prefs = getSharedPreferences(context)
        val isFirst = prefs.getBoolean(KEY_FIRST_LAUNCH, true)
        if (isFirst) {
            // フラグを更新して次回からは false を返すようにする
            prefs.edit().putBoolean(KEY_FIRST_LAUNCH, false).apply()
        }
        return isFirst
    }

    fun resetFirstLaunchFlag(context: Context) {
        val prefs = getSharedPreferences(context)
        prefs.edit().putBoolean(KEY_FIRST_LAUNCH, true).apply()
    }

    fun getThemeMode(context: Context): String {
        val prefs = getSharedPreferences(context)
        return prefs.getString(KEY_THEME_MODE, THEME_SYSTEM) ?: THEME_SYSTEM
    }

    fun setThemeMode(context: Context, mode: String) {
        val normalized = when (mode.uppercase()) {
            THEME_LIGHT -> THEME_LIGHT
            THEME_DARK -> THEME_DARK
            else -> THEME_SYSTEM
        }
        val prefs = getSharedPreferences(context)
        prefs.edit().putString(KEY_THEME_MODE, normalized).apply()
    }

    fun applyThemeMode(context: Context) {
        val mode = getThemeMode(context)
        val nightMode = when (mode) {
            THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(nightMode)
    }

    /**
     * アプリ UI の言語 (SYSTEM / JA / EN) を取得する。
     * 設定 > 全般 > 言語 で切り替え可能。実際の適用は
     * [LocaleHelper.wrap] を Activity / Application の `attachBaseContext` で
     * 呼び出すことで行う。
     */
    fun getLanguage(context: Context): String {
        val prefs = getSharedPreferences(context)
        return prefs.getString(KEY_LANGUAGE, LANG_SYSTEM) ?: LANG_SYSTEM
    }

    fun setLanguage(context: Context, lang: String) {
        val normalized = when (lang.uppercase()) {
            LANG_JA -> LANG_JA
            LANG_EN -> LANG_EN
            else -> LANG_SYSTEM
        }
        val prefs = getSharedPreferences(context)
        prefs.edit().putString(KEY_LANGUAGE, normalized).apply()
    }

    fun isInitialSetupCompleted(context: Context): Boolean {
        val prefs = getSharedPreferences(context)
        return prefs.getBoolean(KEY_INITIAL_SETUP_COMPLETED, false)
    }

    fun markInitialSetupCompleted(context: Context) {
        val prefs = getSharedPreferences(context)
        prefs.edit().putBoolean(KEY_INITIAL_SETUP_COMPLETED, true).apply()
    }

    fun resetInitialSetupCompleted(context: Context) {
        val prefs = getSharedPreferences(context)
        prefs.edit().putBoolean(KEY_INITIAL_SETUP_COMPLETED, false).apply()
    }

    fun getSdModelPath(context: Context): String {
        return getSharedPreferences(context).getString(KEY_SD_MODEL_PATH, "") ?: ""
    }

    fun setSdModelPath(context: Context, path: String) {
        getSharedPreferences(context).edit().putString(KEY_SD_MODEL_PATH, path.trim()).apply()
    }

    fun getSdBackend(context: Context): String {
        val raw = getSharedPreferences(context).getString(KEY_SD_BACKEND, "mnn") ?: "mnn"
        return when (raw.lowercase()) {
            "opencl", "gpu" -> "opencl"
            "mnn", "cpu" -> "mnn"
            // 旧 QNN / auto 設定は MNN CPU に移行
            "qnn", "npu", "gpu_npu", "auto" -> "mnn"
            else -> "mnn"
        }
    }

    fun setSdBackend(context: Context, backend: String) {
        val normalized = when (backend.lowercase()) {
            "opencl", "gpu" -> "opencl"
            else -> "mnn"
        }
        getSharedPreferences(context).edit().putString(KEY_SD_BACKEND, normalized).apply()
        // OpenCL 選択時のみ GPU パスを有効化
        setSdUseOpenCL(context, normalized == "opencl")
    }

    fun getSdSteps(context: Context): Int {
        return getSharedPreferences(context).getInt(KEY_SD_STEPS, 8)
    }

    fun setSdSteps(context: Context, steps: Int) {
        getSharedPreferences(context).edit().putInt(KEY_SD_STEPS, steps.coerceIn(1, 50)).apply()
    }

    fun getSdCfg(context: Context): Float {
        return getSharedPreferences(context).getFloat(KEY_SD_CFG, 7.0f)
    }

    fun setSdCfg(context: Context, cfg: Float) {
        getSharedPreferences(context).edit().putFloat(KEY_SD_CFG, cfg.coerceIn(1f, 20f)).apply()
    }

    fun getSdScheduler(context: Context): String {
        val raw = getSharedPreferences(context).getString(KEY_SD_SCHEDULER, SdScheduler.DEFAULT.id)
        return SdScheduler.fromId(raw).id
    }

    fun setSdScheduler(context: Context, scheduler: String) {
        val normalized = SdScheduler.fromId(scheduler).id
        getSharedPreferences(context).edit().putString(KEY_SD_SCHEDULER, normalized).apply()
    }

    // 画像生成画面を閉じてもプロンプトを復元できるよう、入力値を保持する。
    //   steps / cfg / scheduler と同じく「変更の都度保存・初期値は保存値」方式。
    fun getSdPrompt(context: Context): String {
        return getSharedPreferences(context).getString(KEY_SD_PROMPT, "") ?: ""
    }

    fun setSdPrompt(context: Context, prompt: String) {
        getSharedPreferences(context).edit().putString(KEY_SD_PROMPT, prompt).apply()
    }

    fun getSdNegativePrompt(context: Context): String {
        return getSharedPreferences(context).getString(KEY_SD_NEGATIVE_PROMPT, "") ?: ""
    }

    fun setSdNegativePrompt(context: Context, prompt: String) {
        getSharedPreferences(context).edit().putString(KEY_SD_NEGATIVE_PROMPT, prompt).apply()
    }

    fun getCurrentPresetId(context: Context): String {
        return getSharedPreferences(context).getString(KEY_CURRENT_PRESET_ID, "") ?: ""
    }

    fun setCurrentPresetId(context: Context, presetId: String) {
        getSharedPreferences(context).edit().putString(KEY_CURRENT_PRESET_ID, presetId).apply()
    }

    fun isPresetDetached(context: Context): Boolean {
        return getSharedPreferences(context).getBoolean(KEY_PRESET_DETACHED, false)
    }

    fun setPresetDetached(context: Context, detached: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_PRESET_DETACHED, detached).apply()
    }

    fun getPresetModelOverride(context: Context): String {
        return getSharedPreferences(context).getString(KEY_PRESET_MODEL_OVERRIDE, "") ?: ""
    }

    fun setPresetModelOverride(context: Context, modelId: String) {
        // apply() だとプロセス終了前に書き込みが落ちることがある。
        // GGUF の長い絶対パスでも確実に残すため commit する。
        getSharedPreferences(context).edit().putString(KEY_PRESET_MODEL_OVERRIDE, modelId).commit()
    }

    fun getPresetPins(context: Context): Set<String> {
        return getSharedPreferences(context).getStringSet(KEY_PRESET_PINS, emptySet()) ?: emptySet()
    }

    fun setPresetPins(context: Context, pins: Set<String>) {
        getSharedPreferences(context).edit().putStringSet(KEY_PRESET_PINS, pins.toSet()).apply()
    }

    fun isDefaultPresetDismissed(context: Context): Boolean {
        return getSharedPreferences(context).getBoolean(KEY_DEFAULT_PRESET_DISMISSED, false)
    }

    fun setDefaultPresetDismissed(context: Context, dismissed: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_DEFAULT_PRESET_DISMISSED, dismissed).apply()
    }

    fun getBraveSearchApiKey(context: Context): String {
        return getSharedPreferences(context).getString(KEY_BRAVE_SEARCH_API_KEY, "") ?: ""
    }

    fun setBraveSearchApiKey(context: Context, apiKey: String) {
        getSharedPreferences(context).edit().putString(KEY_BRAVE_SEARCH_API_KEY, apiKey.trim()).apply()
    }

    fun isEnableThinking(context: Context): Boolean {
        return getSharedPreferences(context).getBoolean(KEY_ENABLE_THINKING, false)
    }

    fun setEnableThinking(context: Context, enabled: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_ENABLE_THINKING, enabled).apply()
    }

    fun getThinkingEffort(context: Context, modelKey: String = ""): String {
        val prefs = getSharedPreferences(context)
        val key = thinkingEffortKeyFor(modelKey)
        val scoped = prefs.getString(key, null)
        if (!scoped.isNullOrBlank()) return scoped
        return prefs.getString(KEY_THINKING_EFFORT, DEFAULT_THINKING_EFFORT)
            ?: DEFAULT_THINKING_EFFORT
    }

    fun setThinkingEffort(context: Context, effort: String, modelKey: String = "") {
        getSharedPreferences(context).edit()
            .putString(thinkingEffortKeyFor(modelKey), effort)
            .apply()
    }

    /** クラウドはサービス ID ごとに保存する。ローカルは従来の単一キー。 */
    private fun thinkingEffortKeyFor(modelKey: String): String {
        val providerId = com.nezumi_ai.data.inference.cloud.CloudModelId.parse(modelKey)?.provider?.id
        return if (providerId.isNullOrBlank()) KEY_THINKING_EFFORT else "$KEY_THINKING_EFFORT.$providerId"
    }

    /**
     * 保存済み / 選択中のエフォート値を、モデルが解釈可能なレベル集合 [supportedLevels]
     * に収まるよう正規化する (後方互換ガード)。
     * 範囲外の値 (例: BINARY モデルに対する "medium") は先頭レベルにフォールバックし、
     * [supportedLevels] が空なら既定値を返す。非対応モデル切り替え時のクラッシュや
     * 不正なプロンプト生成を防ぐ。
     */
    fun normalizeThinkingEffortForLevels(effort: String, supportedLevels: List<String>): String {
        if (supportedLevels.isEmpty()) return DEFAULT_THINKING_EFFORT
        val normalized = effort.trim().lowercase()
        return if (normalized in supportedLevels) normalized else supportedLevels.first()
    }

    /**
     * ロード対象モデルの chat_template が解釈できる思考強度レベル一覧を返す。
     *
     * ユーザーが明示テンプレート (カスタム / ビルトイン) を選んでいればそれを、
     * 未選択 (auto) なら GGUF メタデータの `tokenizer.chat_template` を解析する
     * (解析自体は [ModelNameHeuristics.parseReasoningEffortGranularity])。
     *
     * 戻り値の意味:
     *  - 空リスト: テンプレート / サービスが effort を解釈しない (UI は選択肢を出さない)
     *  - 1 要素  : BINARY (例: Granite 4.x の "low" のみ)
     *  - 複数    : GRADED (検出レベル集合。3 値とは限らない)
     * LiteRT-LM (.litertlm / .task / ビルトイン Gemma) は思考強度未対応のため空。
     * クラウドはサービスが強度 API を持つときだけ low / medium / high。
     * GGUF 以外でテンプレートを読めないモデルは空 (従来の 3 値フォールバックは GGUF のみ)。
     */
    fun resolveSupportedThinkingEffortLevels(context: Context, modelPathOrName: String): List<String> {
        if (modelPathOrName.isBlank()) return emptyList()
        if (com.nezumi_ai.data.inference.cloud.CloudModelId.isCloud(modelPathOrName)) {
            return com.nezumi_ai.data.inference.cloud.CloudThinkingEffort.levelsForModel(modelPathOrName)
        }
        val lower = modelPathOrName.trim().lowercase()
        if (lower.endsWith(".litertlm") || lower.endsWith(".task")) return emptyList()
        if (lower == "gemma4-2b" || lower == "gemma4-4b" ||
            lower == "gemma-3n-2b" || lower == "gemma-3n-4b" ||
            lower == "e2b" || lower == "e4b"
        ) return emptyList()
        val isLocalGguf = modelPathOrName.endsWith(".gguf", ignoreCase = true) &&
            java.io.File(modelPathOrName).isAbsolute
        if (!isLocalGguf) return emptyList()
        return runCatching {
            val template = com.nezumi_ai.data.inference.PromptTemplateStore
                .resolveTemplate(context, modelPathOrName)
                ?: GgufMetadataReader.readChatTemplate(java.io.File(modelPathOrName))
                ?: return ALL_THINKING_EFFORTS
            ModelNameHeuristics.supportedEffortLevels(
                ModelNameHeuristics.parseReasoningEffortGranularity(template)
            )
        }.getOrDefault(ALL_THINKING_EFFORTS)
    }

    fun isRequireMultimodal(context: Context): Boolean {
        return getSharedPreferences(context).getBoolean(KEY_REQUIRE_MULTIMODAL, false)
    }

    fun setRequireMultimodal(context: Context, enabled: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_REQUIRE_MULTIMODAL, enabled).apply()
    }

    /**
     * llama.cpp (mtmd) の 1 画像あたり最大トークン数 (--image-max-tokens 相当)。
     * 動的解像度ビジョンモデルでのみ使われる。0 = デフォルト (256 トークン)。
     */
    fun getLlamaCppImageMaxTokens(context: Context): Int {
        return getSharedPreferences(context).getInt(KEY_LLAMACPP_IMAGE_MAX_TOKENS, 0)
    }

    fun setLlamaCppImageMaxTokens(context: Context, tokens: Int) {
        getSharedPreferences(context).edit()
            .putInt(KEY_LLAMACPP_IMAGE_MAX_TOKENS, tokens.coerceIn(0, 8192)).apply()
    }

    /**
     * マルチモーダルプロジェクター (mmproj) を GPU にオフロードするか。
     * false のときは CPU で画像エンコードし、UI との GPU 競合を避ける。
     * 既定は false。Vulkan プロジェクターと HWUI の競合でフレーム落ち（Davey / skipped frames）が
     * 起きやすいため、デフォルトでは UI の滑らかさを優先する。高速化したいユーザーは設定でオン。
     */
    fun getLlamaCppProjectorUseGpu(context: Context): Boolean =
        getSharedPreferences(context).getBoolean(KEY_LLAMACPP_PROJECTOR_USE_GPU, false)

    fun setLlamaCppProjectorUseGpu(context: Context, value: Boolean) {
        getSharedPreferences(context).edit()
            .putBoolean(KEY_LLAMACPP_PROJECTOR_USE_GPU, value).apply()
    }

    /**
     * マルチモーダル画像のリサイズ上限（長辺 px）。
     * 0 = リサイズしない。正の値のときはアスペクト比を維持して長辺をこの値以下に縮小する。
     * デフォルトは 720（スマホのスクリーンショットが読みやすい画質の境目）。
     */
    fun getLlamaCppImageResizeMaxDim(context: Context): Int =
        getSharedPreferences(context).getInt(KEY_LLAMACPP_IMAGE_RESIZE_MAX_DIM, 720)

    fun setLlamaCppImageResizeMaxDim(context: Context, value: Int) {
        getSharedPreferences(context).edit()
            .putInt(KEY_LLAMACPP_IMAGE_RESIZE_MAX_DIM, value.coerceIn(0, 4096)).apply()
    }

    /**
     * ビジョン（mtmd）エンコードに使うスレッド数の上限。
     * 0 = LLM と同じ n_threads を使う。正の値のときは min(n_threads, この値) を使う。
     * デフォルトは 4（UI フレームドロップ防止）。
     */
    fun getLlamaCppVisionThreads(context: Context): Int =
        getSharedPreferences(context).getInt(KEY_LLAMACPP_VISION_THREADS, 4)

    fun setLlamaCppVisionThreads(context: Context, value: Int) {
        getSharedPreferences(context).edit()
            .putInt(KEY_LLAMACPP_VISION_THREADS, value.coerceIn(0, 16)).apply()
    }

    fun getLlamaCppThreadsBatch(context: Context): Int =
        getSharedPreferences(context).getInt(KEY_LLAMACPP_THREADS_BATCH, 0)
    fun setLlamaCppThreadsBatch(context: Context, value: Int) {
        getSharedPreferences(context).edit().putInt(KEY_LLAMACPP_THREADS_BATCH, value.coerceAtLeast(0)).apply()
    }
    fun getLlamaCppRepeatPenalty(context: Context): Float =
        getSharedPreferences(context).getFloat(KEY_LLAMACPP_REPEAT_PENALTY, 1.1f)
    fun setLlamaCppRepeatPenalty(context: Context, value: Float) {
        getSharedPreferences(context).edit().putFloat(KEY_LLAMACPP_REPEAT_PENALTY, value.coerceIn(0.0f, 2.0f)).apply()
    }
    fun getLlamaCppRepeatLastN(context: Context): Int =
        getSharedPreferences(context).getInt(KEY_LLAMACPP_REPEAT_LAST_N, 64)
    fun setLlamaCppRepeatLastN(context: Context, value: Int) {
        getSharedPreferences(context).edit().putInt(KEY_LLAMACPP_REPEAT_LAST_N, value.coerceIn(0, 4096)).apply()
    }
    fun getLlamaCppSeed(context: Context): Int =
        getSharedPreferences(context).getInt(KEY_LLAMACPP_SEED, -1)
    fun setLlamaCppSeed(context: Context, value: Int) {
        getSharedPreferences(context).edit().putInt(KEY_LLAMACPP_SEED, value).apply()
    }
    fun getLlamaCppUseMmap(context: Context): Boolean =
        getSharedPreferences(context).getBoolean(KEY_LLAMACPP_USE_MMAP, true)
    fun setLlamaCppUseMmap(context: Context, value: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_LLAMACPP_USE_MMAP, value).apply()
    }
    fun getLlamaCppUseMlock(context: Context): Boolean =
        getSharedPreferences(context).getBoolean(KEY_LLAMACPP_USE_MLOCK, false)
    fun setLlamaCppUseMlock(context: Context, value: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_LLAMACPP_USE_MLOCK, value).apply()
    }
    fun getLlamaCppOffloadKqv(context: Context): Boolean =
        getSharedPreferences(context).getBoolean(KEY_LLAMACPP_OFFLOAD_KQV, true)
    fun setLlamaCppOffloadKqv(context: Context, value: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_LLAMACPP_OFFLOAD_KQV, value).apply()
    }
    fun getLlamaCppCacheTypeK(context: Context): String =
        getSharedPreferences(context).getString(KEY_LLAMACPP_CACHE_TYPE_K, "f16")
            ?.lowercase()?.takeIf { it in setOf("f32", "f16", "bf16", "q8_0", "q4_0", "q5_0") } ?: "f16"
    fun setLlamaCppCacheTypeK(context: Context, value: String) {
        getSharedPreferences(context).edit().putString(KEY_LLAMACPP_CACHE_TYPE_K, value.lowercase()).apply()
    }
    fun getLlamaCppCacheTypeV(context: Context): String =
        getSharedPreferences(context).getString(KEY_LLAMACPP_CACHE_TYPE_V, "f16")
            ?.lowercase()?.takeIf { it in setOf("f32", "f16", "bf16", "q8_0", "q4_0", "q5_0") } ?: "f16"
    fun setLlamaCppCacheTypeV(context: Context, value: String) {
        getSharedPreferences(context).edit().putString(KEY_LLAMACPP_CACHE_TYPE_V, value.lowercase()).apply()
    }

    fun isSecretModeEnabled(context: Context): Boolean {
        return getSharedPreferences(context).getBoolean(KEY_SECRET_MODE_ENABLED, false)
    }

    fun setSecretModeEnabled(context: Context, enabled: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_SECRET_MODE_ENABLED, enabled).apply()
    }

    fun setSecretModePin(context: Context, pin: String) {
        val hash = hashPin(pin)
        getSharedPreferences(context).edit().putString(KEY_SECRET_MODE_PIN_HASH, hash).apply()
    }

    fun verifySecretModePin(context: Context, pin: String): Boolean {
        val prefs = getSharedPreferences(context)
        val storedHash = prefs.getString(KEY_SECRET_MODE_PIN_HASH, null) ?: return false
        return storedHash == hashPin(pin)
    }

    fun clearSecretModePin(context: Context) {
        getSharedPreferences(context).edit()
            .remove(KEY_SECRET_MODE_PIN_HASH)
            .remove(KEY_SECRET_MODE_ENABLED)
            .apply()
    }

    fun hasSecretModePin(context: Context): Boolean {
        return getSharedPreferences(context).contains(KEY_SECRET_MODE_PIN_HASH)
    }

    fun isAlwaysLockEnabled(context: Context): Boolean {
        return getSharedPreferences(context).getBoolean(KEY_ALWAYS_LOCK_ENABLED, false)
    }

    fun setAlwaysLockEnabled(context: Context, enabled: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_ALWAYS_LOCK_ENABLED, enabled).apply()
    }

    fun isStopKeyboardLearningEnabled(context: Context): Boolean {
        return getSharedPreferences(context).getBoolean(KEY_STOP_KEYBOARD_LEARNING, false)
    }

    fun setStopKeyboardLearningEnabled(context: Context, enabled: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_STOP_KEYBOARD_LEARNING, enabled).apply()
    }

    fun isSdUseOpenCL(context: Context): Boolean {
        // NOTE: 既定値は false。CPU 版 MNN モデル (`*_cpu`) を使うユーザーが
        // 暗黙で UNET だけ OpenCL に逃がされ、モバイル GPU 上でカーネル JIT +
        // 重み転送が発生し初回 1 ステップに数十秒かかる事故を防ぐ。
        // 明示的に QNN/GPU を選択したユーザーだけ true にする運用に統一する。
        return getSharedPreferences(context).getBoolean(KEY_SD_USE_OPENCL, false)
    }

    fun setSdUseOpenCL(context: Context, enabled: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_SD_USE_OPENCL, enabled).apply()
    }

 // コンテキストメーターの表示可否。既定は「表示しない (false)」。
    fun isShowContextMeter(context: Context): Boolean {
        return getSharedPreferences(context).getBoolean(KEY_SHOW_CONTEXT_METER, false)
    }

    fun setShowContextMeter(context: Context, enabled: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_SHOW_CONTEXT_METER, enabled).apply()
    }

    /** ロード画面に LiteRT-LM / llama.cpp のエンジンログをリアルタイム表示する。既定はオフ。 */
    fun isShowEngineLoadLog(context: Context): Boolean {
        return getSharedPreferences(context).getBoolean(KEY_SHOW_ENGINE_LOAD_LOG, false)
    }

    fun setShowEngineLoadLog(context: Context, enabled: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_SHOW_ENGINE_LOAD_LOG, enabled).apply()
    }

    // Mini App Platform (仕様 v1.1 §32 Developer Mode):
    // 未署名/未信頼鍵の Mini App インストールを許可するか。既定は無効 (false)。
    // 同意自体はインストールのたびに明示提示される (§35.5.4) ので、ここはあくまで機能の有効化のみ。
    fun isMiniAppDevModeEnabled(context: Context): Boolean {
        return getSharedPreferences(context).getBoolean(KEY_MINIAPP_DEV_MODE, false)
    }

    fun setMiniAppDevModeEnabled(context: Context, enabled: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_MINIAPP_DEV_MODE, enabled).apply()
    }

    // Mini App はまだベータのため、ドロワーへの表示は既定オフ。全般設定のスイッチで有効化。
    fun isShowMiniApps(context: Context): Boolean {
        return getSharedPreferences(context).getBoolean(KEY_SHOW_MINIAPPS, false)
    }

    fun setShowMiniApps(context: Context, enabled: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_SHOW_MINIAPPS, enabled).apply()
    }

 // トークン/秒表示の可否。既定は「表示しない (false)」。
    fun isShowTps(context: Context): Boolean {
        return getSharedPreferences(context).getBoolean(KEY_SHOW_TPS, false)
    }

    fun setShowTps(context: Context, enabled: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_SHOW_TPS, enabled).apply()
    }

 // TTFT (最初のトークンまでの時間) 表示の可否。既定は「表示しない (false)」。
    fun isShowTtft(context: Context): Boolean {
        return getSharedPreferences(context).getBoolean(KEY_SHOW_TTFT, false)
    }

    fun setShowTtft(context: Context, enabled: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_SHOW_TTFT, enabled).apply()
    }

 // スクリーンショット無効化。既定は無効 (false)。
    fun isDisableScreenshot(context: Context): Boolean {
        return getSharedPreferences(context).getBoolean(KEY_DISABLE_SCREENSHOT, false)
    }

    fun setDisableScreenshot(context: Context, enabled: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_DISABLE_SCREENSHOT, enabled).apply()
    }

    /** ロード中の ping 無応答タイムアウト (ms)。既定 30_000。応答が途切れたらプロセスを殺す。 */
    fun getModelLoadTimeoutMs(context: Context): Int =
        getSharedPreferences(context).getInt(KEY_MODEL_LOAD_TIMEOUT_MS, DEFAULT_MODEL_LOAD_TIMEOUT_MS)
            .coerceIn(MIN_MODEL_LOAD_TIMEOUT_MS, MAX_MODEL_LOAD_TIMEOUT_MS)

    fun setModelLoadTimeoutMs(context: Context, valueMs: Int) {
        getSharedPreferences(context).edit()
            .putInt(
                KEY_MODEL_LOAD_TIMEOUT_MS,
                valueMs.coerceIn(MIN_MODEL_LOAD_TIMEOUT_MS, MAX_MODEL_LOAD_TIMEOUT_MS)
            )
            .apply()
    }

    /** 生成ストール (トークンが来ない) タイムアウト (ms)。既定 180_000。 */
    fun getGenerationStallTimeoutMs(context: Context): Int =
        getSharedPreferences(context).getInt(KEY_GENERATION_STALL_TIMEOUT_MS, DEFAULT_GENERATION_STALL_TIMEOUT_MS)
            .coerceIn(30_000, 900_000)

    fun setGenerationStallTimeoutMs(context: Context, valueMs: Int) {
        getSharedPreferences(context).edit()
            .putInt(KEY_GENERATION_STALL_TIMEOUT_MS, valueMs.coerceIn(30_000, 900_000))
            .apply()
    }

    /** ローカル OpenAI / llama.cpp 互換 API サーバーを有効にするか。既定はオフ。 */
    fun isLocalApiServerEnabled(context: Context): Boolean =
        getSharedPreferences(context).getBoolean(KEY_LOCAL_API_SERVER_ENABLED, false)

    fun setLocalApiServerEnabled(context: Context, enabled: Boolean) {
        getSharedPreferences(context).edit().putBoolean(KEY_LOCAL_API_SERVER_ENABLED, enabled).apply()
    }

    /** リッスンポート。1024–65535。既定 8080。 */
    fun getLocalApiServerPort(context: Context): Int =
        getSharedPreferences(context).getInt(KEY_LOCAL_API_SERVER_PORT, DEFAULT_LOCAL_API_PORT)
            .coerceIn(1024, 65535)

    fun setLocalApiServerPort(context: Context, port: Int) {
        getSharedPreferences(context).edit()
            .putInt(KEY_LOCAL_API_SERVER_PORT, port.coerceIn(1024, 65535))
            .apply()
    }

    /**
     * API キー。空文字なら認証なし（誰でもアクセス可）。
     * 非空なら Authorization: Bearer <key> または x-api-key ヘッダを要求する。
     */
    fun getLocalApiServerApiKey(context: Context): String =
        getSharedPreferences(context).getString(KEY_LOCAL_API_SERVER_API_KEY, "") ?: ""

    fun setLocalApiServerApiKey(context: Context, key: String) {
        getSharedPreferences(context).edit()
            .putString(KEY_LOCAL_API_SERVER_API_KEY, key.trim())
            .apply()
    }

    /**
     * バインド先。`127.0.0.1`（端末内のみ）または `0.0.0.0`（LAN 公開）。
     * 既定はループバック。
     */
    fun getLocalApiServerBind(context: Context): String {
        val raw = getSharedPreferences(context).getString(KEY_LOCAL_API_SERVER_BIND, LOCAL_API_BIND_LOOPBACK)
            ?: LOCAL_API_BIND_LOOPBACK
        return when (raw) {
            LOCAL_API_BIND_ALL -> LOCAL_API_BIND_ALL
            else -> LOCAL_API_BIND_LOOPBACK
        }
    }

    fun setLocalApiServerBind(context: Context, bind: String) {
        val normalized = when (bind.trim()) {
            LOCAL_API_BIND_ALL -> LOCAL_API_BIND_ALL
            else -> LOCAL_API_BIND_LOOPBACK
        }
        getSharedPreferences(context).edit()
            .putString(KEY_LOCAL_API_SERVER_BIND, normalized)
            .apply()
    }
}

