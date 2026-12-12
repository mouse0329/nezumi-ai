package com.nezumi_ai.speech

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.nezumi_ai.MyApplication
import jp.hiroshiba.voicevoxcore.blocking.OpenJtalk as BlockingOpenJtalk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

enum class TtsModelFamily(val id: String, val label: String) {
    KOKORO("kokoro", "Kokoro"),
    KITTEN("kitten", "KittenTTS"),
    PIPER("piper", "Piper");

    companion object {
        fun fromId(id: String?): TtsModelFamily? = entries.firstOrNull { it.id == id }
    }
}

enum class TtsBackend(val id: String, val label: String) {
    VOICEVOX("voicevox", "VOICEVOX"),
    KOKORO("kokoro", "Kokoro"),
    KITTEN("kitten", "KittenTTS"),
    PIPER("piper", "Piper");

    companion object {
        fun fromId(id: String?): TtsBackend? = entries.firstOrNull { it.id == id }
    }
}

data class TtsModelRecommendation(
    val family: TtsModelFamily,
    val label: String,
    val repository: String
)

data class InstalledTtsModel(
    val family: TtsModelFamily,
    val repository: String,
    val directory: File
)

object TtsModelCatalog {
    // speaches-ai 版には sherpa-onnx 必須のメタデータ (sample_rate 等) がなく、
    // ロード時にネイティブ側でプロセスごと終了するため使えない。
    const val KOKORO_FP16_REPOSITORY = "speaches-ai/Kokoro-82M-v1.0-ONNX-fp16"
    const val KOKORO_SUPPORT_REPOSITORY = "csukuangfj/kokoro-multi-lang-v1_1"

    val recommendations = listOf(
        TtsModelRecommendation(
            TtsModelFamily.KITTEN,
            "KittenTTS Nano fp16 (軽量)",
            "csukuangfj/kitten-nano-en-v0_1-fp16"
        ),
        TtsModelRecommendation(
            TtsModelFamily.KOKORO,
            "Kokoro v1.0 fp32 (日本語話者あり・多言語)",
            "csukuangfj/kokoro-multi-lang-v1_0"
        ),
        TtsModelRecommendation(
            TtsModelFamily.KOKORO,
            "Kokoro v1.0 int8 (日本語話者あり・省容量)",
            "csukuangfj/kokoro-int8-multi-lang-v1_0"
        ),
        TtsModelRecommendation(
            TtsModelFamily.KOKORO,
            "Kokoro v1.1 fp32 (英語・中国語)",
            "csukuangfj/kokoro-multi-lang-v1_1"
        ),
        TtsModelRecommendation(
            TtsModelFamily.KOKORO,
            "Kokoro v1.1 int8 (英語・中国語・省容量)",
            "csukuangfj/kokoro-int8-multi-lang-v1_1"
        ),
        TtsModelRecommendation(
            TtsModelFamily.PIPER,
            "Piper en-US Lessac medium",
            "csukuangfj/vits-piper-en_US-lessac-medium"
        )
    )
}

object TtsPreferences {
    private const val PREFS_NAME = "tts_settings"
    private const val KEY_BACKEND = "backend"
    private const val KEY_REPOSITORY = "repository"
    private const val KEY_SPEAKER_ID = "speaker_id"

    fun backend(context: Context): TtsBackend {
        val default = if (com.nezumi_ai.voicevox.VoicevoxFeatureFlag.ENABLED) {
            TtsBackend.VOICEVOX
        } else {
            TtsBackend.KOKORO
        }
        val id = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_BACKEND, default.id)
        return TtsBackend.fromId(id) ?: default
    }

    fun setBackend(context: Context, backend: TtsBackend) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_BACKEND, backend.id)
            .apply()
    }

    fun selectedRepository(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_REPOSITORY, "")
            .orEmpty()

    fun selectModel(context: Context, model: InstalledTtsModel) {
        val backend = when (model.family) {
            TtsModelFamily.KOKORO -> TtsBackend.KOKORO
            TtsModelFamily.KITTEN -> TtsBackend.KITTEN
            TtsModelFamily.PIPER -> TtsBackend.PIPER
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_BACKEND, backend.id)
            .putString(KEY_REPOSITORY, model.repository)
            .apply()
    }

    fun speakerId(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_SPEAKER_ID, 0)
            .coerceAtLeast(0)

    fun setSpeakerId(context: Context, speakerId: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_SPEAKER_ID, speakerId.coerceAtLeast(0))
            .apply()
    }

    private const val KEY_SHERPA_STREAMING = "sherpa_streaming_experimental"

    fun sherpaStreamingExperimental(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SHERPA_STREAMING, false)

    fun setSherpaStreamingExperimental(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SHERPA_STREAMING, enabled)
            .apply()
    }
}

object TtsModelStore {
    private const val ROOT_DIR = "tts_models"
    private const val MANIFEST_FILE = ".nezumi-tts-model.json"

    fun modelDirectory(context: Context, repository: String): File {
        val safeName = MessageDigest.getInstance("SHA-256")
            .digest(repository.toByteArray(Charsets.UTF_8))
            .take(12)
            .joinToString("") { "%02x".format(it) }
        return File(File(context.filesDir, ROOT_DIR), safeName)
    }

    fun listInstalled(context: Context): List<InstalledTtsModel> =
        File(context.filesDir, ROOT_DIR).listFiles()
            .orEmpty()
            .filter { it.isDirectory }
            .mapNotNull { directory ->
                val manifest = File(directory, MANIFEST_FILE)
                if (!manifest.isFile) return@mapNotNull null
                try {
                    val json = JSONObject(manifest.readText())
                    val family = TtsModelFamily.fromId(json.optString("family")) ?: return@mapNotNull null
                    val repository = json.optString("repository").takeIf(String::isNotBlank)
                        ?: return@mapNotNull null
                    InstalledTtsModel(family, repository, directory)
                } catch (e: Exception) {
                    Log.w("TtsModelStore", "Ignoring invalid TTS model manifest: ${manifest.absolutePath}", e)
                    null
                }
            }
            .sortedBy { it.repository.lowercase() }

    fun writeManifest(context: Context, family: TtsModelFamily, repository: String) {
        val directory = modelDirectory(context, repository)
        check(directory.isDirectory) { "TTS model directory is missing: ${directory.absolutePath}" }
        val json = JSONObject()
            .put("family", family.id)
            .put("repository", repository)
            .put("installedAt", System.currentTimeMillis())
        File(directory, MANIFEST_FILE).writeText(json.toString())
    }

    fun delete(context: Context, model: InstalledTtsModel): Boolean {
        val root = File(context.filesDir, ROOT_DIR).canonicalFile
        val target = model.directory.canonicalFile
        require(target.parentFile == root) { "Refusing to delete a path outside the TTS model directory" }
        return !target.exists() || target.deleteRecursively()
    }

    internal fun manifestFileName(): String = MANIFEST_FILE
}

class NeuralTtsManager(context: Context) {
    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var synthesizer: OfflineTts? = null
    private var loadedModel: InstalledTtsModel? = null
    private var japaneseFrontend: BlockingOpenJtalk? = null
    private var idleUnloadJob: Job? = null

    private fun containsJapanese(text: String): Boolean = text.any {
        Character.UnicodeBlock.of(it) in JAPANESE_BLOCKS
    }

    fun isSelectedModelReady(): Boolean {
        val backend = TtsPreferences.backend(appContext)
        if (backend == TtsBackend.VOICEVOX) return false
        val family = TtsModelFamily.fromId(backend.id) ?: return false
        val repository = TtsPreferences.selectedRepository(appContext)
        val installed = TtsModelStore.listInstalled(appContext)
            .firstOrNull { it.family == family && it.repository == repository }
            ?: return false
        return installed.directory.isDirectory &&
            File(installed.directory, TtsModelStore.manifestFileName()).isFile
    }

    suspend fun synthesize(text: String): ByteArray? = withContext(Dispatchers.IO) {
        if (text.isBlank()) return@withContext null
        mutex.withLock {
            val model = selectedModel() ?: return@withLock null
            val tts = synthesizerFor(model)
            val phonemes = if (model.family == TtsModelFamily.KOKORO && containsJapanese(text)) {
                val voicevox = (appContext as MyApplication).getVoicevoxManager()
                check(voicevox.isDictionaryReady()) {
                    "日本語の読み上げにはOpenJTalk辞書が必要です。VOICEVOXのモデルをダウンロードしてください。"
                }
                val frontend = japaneseFrontend ?: BlockingOpenJtalk(
                    voicevox.dictionaryDir().absolutePath
                ).also { japaneseFrontend = it }
                JapaneseKokoroPhonemes.fromPhrases(frontend.analyze(text)).also {
                    check(it.isNotBlank()) { "日本語テキストを音素に変換できませんでした" }
                }
            } else null
            // コールバック付き API は JNI が lambda の invoke([F)Ljava/lang/Integer; を探し、
            // D8 脱糖後のラムダには存在しないため abort する。コールバックなし版を使う。
            val audio = tts.generateWithConfig(
                text,
                GenerationConfig(
                    sid = TtsPreferences.speakerId(appContext),
                    speed = 1.0f,
                    silenceScale = 0.2f,
                    phonemeCodepoints = phonemes?.let { arrayOf(it.codePoints().toArray()) }
                )
            )
            scheduleIdleUnload()
            toWav(audio.samples, audio.sampleRate)
        }
    }

    /**
     * 試験的: Sherpa-ONNX の generateWithConfigAndCallback でサンプル単位ストリーミング。
     * Java アダプタ経由でコールバックを渡す。失敗時は false。
     */
    suspend fun synthesizeStreaming(
        text: String,
        onPcmChunk: (pcm: ByteArray, sampleRate: Int, channels: Int) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        if (text.isBlank()) return@withContext false
        mutex.withLock {
            val model = selectedModel() ?: return@withLock false
            val tts = synthesizerFor(model)
            val phonemes = if (model.family == TtsModelFamily.KOKORO && containsJapanese(text)) {
                val voicevox = (appContext as MyApplication).getVoicevoxManager()
                if (!voicevox.isDictionaryReady()) return@withLock false
                val frontend = japaneseFrontend ?: BlockingOpenJtalk(
                    voicevox.dictionaryDir().absolutePath
                ).also { japaneseFrontend = it }
                JapaneseKokoroPhonemes.fromPhrases(frontend.analyze(text))
                    .takeIf { it.isNotBlank() }
            } else null
            val config = GenerationConfig(
                sid = TtsPreferences.speakerId(appContext),
                speed = 1.0f,
                silenceScale = 0.2f,
                phonemeCodepoints = phonemes?.let { arrayOf(it.codePoints().toArray()) }
            )
            var produced = false
            val sampleRate = try { tts.sampleRate() } catch (_: Exception) { 24000 }
            val callback = SherpaStreamingCallback { samples ->
                if (samples.isEmpty()) return@SherpaStreamingCallback true
                val pcm = floatToPcm16(samples)
                onPcmChunk(pcm, sampleRate, 1)
                produced = true
                true
            }
            try {
                tts.generateWithConfigAndCallback(text, config, callback)
                scheduleIdleUnload()
                produced
            } catch (e: Throwable) {
                Log.e("NeuralTtsManager", "Experimental streaming failed", e)
                false
            }
        }
    }

    private fun floatToPcm16(samples: FloatArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        var i = 0
        for (s in samples) {
            val pcm = (s.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()
            out[i++] = (pcm.toInt() and 0xff).toByte()
            out[i++] = ((pcm.toInt() shr 8) and 0xff).toByte()
        }
        return out
    }

    suspend fun release() {
        mutex.withLock { releaseInternal() }
    }

    suspend fun shutdown() {
        release()
        scope.cancel()
    }

    private fun releaseInternal() {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        synthesizer?.release()
        synthesizer = null
        loadedModel = null
        japaneseFrontend = null
    }

    private fun selectedModel(): InstalledTtsModel? {
        val backend = TtsPreferences.backend(appContext)
        val family = TtsModelFamily.fromId(backend.id) ?: return null
        val repository = TtsPreferences.selectedRepository(appContext)
        return TtsModelStore.listInstalled(appContext)
            .firstOrNull { it.family == family && it.repository == repository }
    }

    private fun synthesizerFor(model: InstalledTtsModel): OfflineTts {
        if (loadedModel == model && synthesizer != null) {
            idleUnloadJob?.cancel()
            idleUnloadJob = null
            return synthesizer!!
        }
        releaseInternal()
        if (model.repository == TtsModelCatalog.KOKORO_FP16_REPOSITORY) {
            throw IllegalStateException("This Kokoro model lacks sherpa-onnx metadata; delete it and install another Kokoro model")
        }
        val files = resolveModelFiles(model)
            ?: throw IllegalStateException("The selected TTS repository does not contain a compatible model")
        val modelConfig = when (model.family) {
            TtsModelFamily.KOKORO -> OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = files.model.absolutePath,
                    voices = files.voices?.absolutePath.orEmpty(),
                    tokens = files.tokens?.absolutePath.orEmpty(),
                    dataDir = files.dataDir?.absolutePath.orEmpty(),
                    lexicon = files.lexicons.joinToString(",") { it.absolutePath }
                ),
                numThreads = 2,
                debug = false
            )
            TtsModelFamily.KITTEN -> OfflineTtsModelConfig(
                kitten = OfflineTtsKittenModelConfig(
                    model = files.model.absolutePath,
                    voices = files.voices?.absolutePath.orEmpty(),
                    tokens = files.tokens?.absolutePath.orEmpty(),
                    dataDir = files.dataDir?.absolutePath.orEmpty()
                ),
                numThreads = 2,
                debug = false
            )
            TtsModelFamily.PIPER -> OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = files.model.absolutePath,
                    tokens = files.tokens?.absolutePath.orEmpty(),
                    dataDir = files.dataDir?.absolutePath.orEmpty(),
                    lexicon = files.lexicons.joinToString(",") { it.absolutePath }
                ),
                numThreads = 2,
                debug = false
            )
        }
        val config = OfflineTtsConfig(
            model = modelConfig,
            maxNumSentences = 1
        )
        return OfflineTts(null, config).also {
            synthesizer = it
            loadedModel = model
        }
    }

    private fun resolveModelFiles(model: InstalledTtsModel): TtsModelFiles? {
        val files = model.directory.walkTopDown().filter(File::isFile).toList()
        val onnxFiles = files.filter { it.extension.equals("onnx", ignoreCase = true) }
        val preferred = when (model.family) {
            TtsModelFamily.KOKORO -> listOf("model.int8.onnx", "model.fp16.onnx", "model.onnx")
            TtsModelFamily.KITTEN -> listOf("model.fp16.onnx", "model.onnx")
            TtsModelFamily.PIPER -> listOf("model.onnx")
        }
        val modelFile = preferred.firstNotNullOfOrNull { name ->
            onnxFiles.firstOrNull { it.name.equals(name, ignoreCase = true) }
        } ?: onnxFiles.firstOrNull() ?: return null
        val voices = files.firstOrNull { it.name.equals("voices.bin", ignoreCase = true) }
        val tokens = files.firstOrNull { it.name.equals("tokens.txt", ignoreCase = true) }
        val dataDir = model.directory.walkTopDown()
            .firstOrNull { it.isDirectory && it.name.equals("espeak-ng-data", ignoreCase = true) }
        val lexicons = files.filter { it.name.startsWith("lexicon-", ignoreCase = true) && it.extension == "txt" }
        return when (model.family) {
            TtsModelFamily.KOKORO, TtsModelFamily.KITTEN ->
                if (voices != null && tokens != null && dataDir != null) {
                    TtsModelFiles(modelFile, voices, tokens, dataDir, lexicons)
                } else null
            TtsModelFamily.PIPER ->
                if (tokens != null && dataDir != null) {
                    TtsModelFiles(modelFile, voices, tokens, dataDir, lexicons)
                } else null
        }
    }

    private fun scheduleIdleUnload() {
        idleUnloadJob?.cancel()
        idleUnloadJob = scope.launch {
            delay(IDLE_UNLOAD_MS)
            mutex.withLock { releaseInternal() }
        }
    }

    private fun toWav(samples: FloatArray, sampleRate: Int): ByteArray {
        require(sampleRate > 0) { "Invalid TTS sample rate: $sampleRate" }
        val dataSize = samples.size * 2
        val output = ByteArrayOutputStream(44 + dataSize)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataSize)
        header.put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize)
        output.write(header.array())
        samples.forEach { sample ->
            val pcm = (sample.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()
            output.write(pcm.toInt() and 0xff)
            output.write((pcm.toInt() shr 8) and 0xff)
        }
        return output.toByteArray()
    }

    private data class TtsModelFiles(
        val model: File,
        val voices: File?,
        val tokens: File?,
        val dataDir: File?,
        val lexicons: List<File>
    )

    private companion object {
        const val IDLE_UNLOAD_MS = 10 * 60 * 1000L
        val JAPANESE_BLOCKS = setOf(
            Character.UnicodeBlock.HIRAGANA,
            Character.UnicodeBlock.KATAKANA,
            Character.UnicodeBlock.KATAKANA_PHONETIC_EXTENSIONS,
            Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
        )
    }
}
