package com.nezumi_ai.speech

import android.content.Context
import com.nezumi_ai.voicevox.VoicevoxFeatureFlag
import com.nezumi_ai.voicevox.VoicevoxManager

/**
 * 読み上げに使える「声」。エンジン (VOICEVOX / sherpa-onnx) の違いは UI に出さない。
 */
data class TtsVoice(
    val key: String,
    val speaker: String,
    val detail: String,
    val voicevoxStyleId: Int? = null,
    val model: InstalledTtsModel? = null,
    val speakerId: Int = 0
) {
    val displayName: String get() = if (detail.isBlank()) speaker else "$speaker / $detail"
    val group: String
        get() = model?.let { "${it.family.label} · ${it.repository.substringAfter('/')}" } ?: speaker
    val itemLabel: String get() = if (model == null) detail.ifBlank { speaker } else displayName
}

object TtsVoiceCatalog {
    private val KOKORO_V1_0_VOICES = listOf(
        "af_alloy", "af_aoede", "af_bella", "af_heart", "af_jessica", "af_kore", "af_nicole",
        "af_nova", "af_river", "af_sarah", "af_sky", "am_adam", "am_echo", "am_eric", "am_fenrir",
        "am_liam", "am_michael", "am_onyx", "am_puck", "am_santa", "bf_alice", "bf_emma",
        "bf_isabella", "bf_lily", "bm_daniel", "bm_fable", "bm_george", "bm_lewis", "ef_dora",
        "em_alex", "ff_siwis", "hf_alpha", "hf_beta", "hm_omega", "hm_psi", "if_sara", "im_nicola",
        "jf_alpha", "jf_gongitsune", "jf_nezumi", "jf_tebukuro", "jm_kumo", "pf_dora", "pm_alex",
        "pm_santa", "zf_xiaobei", "zf_xiaoni", "zf_xiaoxiao", "zf_xiaoyi", "zm_yunjian",
        "zm_yunxi", "zm_yunxia", "zm_yunyang"
    )

    private val LANGUAGES = mapOf(
        'a' to "英語(米)", 'b' to "英語(英)", 'e' to "スペイン語", 'f' to "フランス語",
        'h' to "ヒンディー語", 'i' to "イタリア語", 'j' to "日本語", 'p' to "ポルトガル語",
        'z' to "中国語"
    )

    fun installedVoices(context: Context, voicevox: VoicevoxManager): List<TtsVoice> {
        val voices = mutableListOf<TtsVoice>()
        if (VoicevoxFeatureFlag.ENABLED) {
            VoicevoxManager.modelCatalog
                .filter { voicevox.isModelInstalled(it.fileName) }
                .flatMap { it.styles }
                .sortedWith(compareBy({ it.speakerName }, { it.styleId }))
                .mapTo(voices) {
                    TtsVoice("vv:${it.styleId}", it.speakerName, it.styleName, voicevoxStyleId = it.styleId)
                }
        }
        TtsModelStore.listInstalled(context).forEach { model ->
            sherpaVoices(model).forEach(voices::add)
        }
        return voices
    }

    private fun sherpaVoices(model: InstalledTtsModel): List<TtsVoice> {
        val repo = model.repository
        val short = repo.substringAfter('/')
        fun voice(id: Int, speaker: String, detail: String) =
            TtsVoice("sh:$repo:$id", speaker, detail, model = model, speakerId = id)
        return when {
            model.family == TtsModelFamily.KOKORO && "v1_0" in repo ->
                KOKORO_V1_0_VOICES.mapIndexed { id, name ->
                    val language = LANGUAGES[name.first()] ?: ""
                    val gender = if (name[1] == 'f') "女性" else "男性"
                    voice(id, name.substringAfter('_').replaceFirstChar { it.uppercase() }, "$language・$gender")
                }
            model.family == TtsModelFamily.KOKORO ->
                (0 until if ("v1_1" in repo) 103 else 11).map { voice(it, "Kokoro 話者 $it", "英語・中国語") }
            model.family == TtsModelFamily.KITTEN ->
                (0 until 8).map { voice(it, "Kitten 話者 $it", "英語") }
            else -> listOf(voice(0, short, "英語"))
        }
    }

    fun selectedKey(context: Context, voicevox: VoicevoxManager): String =
        if (TtsPreferences.backend(context) == TtsBackend.VOICEVOX) {
            "vv:${voicevox.getSavedStyleId()}"
        } else {
            "sh:${TtsPreferences.selectedRepository(context)}:${TtsPreferences.speakerId(context)}"
        }

    /** 選んだ声に応じて、内部でエンジンを切り替える。 */
    fun select(context: Context, onVoicevoxStyle: (Int) -> Unit, voice: TtsVoice) {
        val styleId = voice.voicevoxStyleId
        if (styleId != null) {
            TtsPreferences.setBackend(context, TtsBackend.VOICEVOX)
            onVoicevoxStyle(styleId)
        } else {
            val model = voice.model ?: return
            TtsPreferences.selectModel(context, model)
            TtsPreferences.setSpeakerId(context, voice.speakerId)
        }
    }
}
