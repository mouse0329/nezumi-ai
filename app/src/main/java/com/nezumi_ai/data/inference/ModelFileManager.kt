package com.nezumi_ai.data.inference

import com.nezumi_ai.utils.GgufMetadataReader
import com.nezumi_ai.data.inference.cloud.*  // *ForContext 拡張関数 (shared/androidMain) の解決用

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.channels.FileLock
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

object ModelFileManager {

    /**
     * ダウンロード中断 (一時停止) を表す例外。
     * 部分ファイル (.download) が残っている途中キャンセル時に、
     * 「失敗」ではなく「中断」として扱うために使う。
     * 部分ファイルは削除せず残すため、次回ダウンロード時に Range リクエストで続きから再開できる。
     */
    class PauseRequestedException(message: String) : Exception(message)

    data class ResourceCheckResult(
        val isMemoryLow: Boolean,
        val isStorageLow: Boolean,
        val availableStorageGB: Float,
        val requiredStorageGB: Float,
        val systemMemoryInfo: com.nezumi_ai.data.inference.MemoryObserver.SystemMemoryInfo?
    )

    /**
     * モデルダウンロード前のリソースチェック（メモリ・ストレージ）
     * ダウンロード時は総メモリでチェック（useAvailable = false）
     */
    fun checkDownloadResources(context: Context, modelSizeBytes: Long, thresholdPercent: Int = com.nezumi_ai.data.inference.MemoryObserver.DEFAULT_PRELOAD_MEMORY_WARNING_THRESHOLD_PERCENT, modelIdentifier: String? = null): ResourceCheckResult {
        val isMemoryLow = com.nezumi_ai.data.inference.MemoryObserver.isMemoryLowForFileSize(context, modelSizeBytes, thresholdPercent, useAvailable = false, modelIdentifier = modelIdentifier)
        val systemMemInfo = if (isMemoryLow) {
            com.nezumi_ai.data.inference.MemoryObserver.getSystemMemoryInfoSync(context)
        } else null
        
        // ストレージ判定：StatFs を使用してより確実に取得
        // #15 fix: mkdirs() before StatFs to avoid exception when dir missing (would return 0 usableSpace -> false low-storage warning)
        val modelDir = File(context.filesDir, "models").also { it.mkdirs() }
        val availableBytes = try {
            val statFs = StatFs(modelDir.absolutePath)
            statFs.availableBytes
        } catch (e: Exception) {
            Log.w(TAG, "Failed to get storage stats, fallback to usableSpace", e)
            context.filesDir.usableSpace  // filesDir always exists
        }
        
        val requiredSpace = (modelSizeBytes * 1.2).toLong()
        val isStorageLow = availableBytes < requiredSpace
        val availableGB = availableBytes / (1024f * 1024f * 1024f)
        val requiredGB = requiredSpace / (1024f * 1024f * 1024f)
        
        Log.d(TAG, "checkDownloadResources: modelSize=${modelSizeBytes / (1024f * 1024f * 1024f)}GB isMemoryLow=$isMemoryLow isStorageLow=$isStorageLow availableGB=$availableGB requiredGB=$requiredGB")
        
        return ResourceCheckResult(
            isMemoryLow = isMemoryLow,
            isStorageLow = isStorageLow,
            availableStorageGB = availableGB,
            requiredStorageGB = requiredGB,
            systemMemoryInfo = systemMemInfo
        )
    }

    enum class LocalModel {
        GEMMA3N_2B,
        GEMMA3N_4B,
        GEMMA4_2B,
        GEMMA4_4B
    }

    private const val TAG = "ModelFileManager"
    private const val GEMMA3N_2B_FILENAME = "gemma-3n-2b.task"
    private const val GEMMA3N_4B_FILENAME = "gemma-3n-4b.task"
    private const val GEMMA4_2B_FILENAME = "gemma-4-2b.litertlm"
    private const val GEMMA4_4B_FILENAME = "gemma-4-4b.litertlm"
    
    private const val E2B_LEGACY_LITERTLM_FILENAME = "gemma-3n-e2b.litertlm"
    private const val E4B_LEGACY_LITERTLM_FILENAME = "gemma-3n-e4b.litertlm"

    // Gemma 3n モデル URL（Google 公式）
    private const val GEMMA3N_2B_HF_URL =
        "https://huggingface.co/google/gemma-3n-E2B-it-litert-preview/resolve/main/gemma-3n-E2B-it-int4.task"
    private const val GEMMA3N_4B_HF_URL =
        "https://huggingface.co/google/gemma-3n-E4B-it-litert-preview/resolve/main/gemma-3n-E4B-it-int4.task"
    
    // Gemma 4 モデル URL（litert-community 最適化版）
    private const val GEMMA4_2B_HF_URL =
        "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm?download=true"
    private const val GEMMA4_4B_HF_URL =
        "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm?download=true"

    private const val MAX_RETRIES = 3
    private const val RETRY_DELAY_MS = 2000L
    private const val MIN_FREE_DISK_BYTES = 100 * 1024 * 1024 // 100MB
    private const val BUFFER_SIZE = 32 * 1024 // 32KB buffer
    private const val WARN_SMALL_IMPORTED_TASK_BYTES = 64L * 1024L

    private val UNSAFE_FILENAME_CHARS = Regex("""[/\\:*?"<>|\u0000-\u001f]""")

    // キャッシュ: ファイルパス -> 検証結果
    private val validationCache = ConcurrentHashMap<String, Result<File>>()

    // listImportedTaskModels の結果キャッシュ。listFiles + 各ファイルのヘッダ検証は
    // プリセット/チャット画面を開くたびに呼ばれるため、プロセス内で再利用する。
    // インポート・削除時に invalidateImportedListCache() で破棄する。
    @Volatile
    private var importedTaskModelsCache: List<ImportedTaskModel>? = null

    fun invalidateImportedListCache() {
        importedTaskModelsCache = null
    }

    private fun sanitizeImportedLeafFileName(leaf: String): String {
        val cleaned = UNSAFE_FILENAME_CHARS.replace(leaf.trim(), "_").trim()
        return cleaned.ifBlank { "custom_model.task" }
    }

    private fun safeLog(tag: String, message: String, level: Int, throwable: Throwable? = null) {
        runCatching {
            when (level) {
                1 -> Log.d(tag, message)
                2 -> Log.w(tag, message)
                3 -> if (throwable == null) Log.e(tag, message) else Log.e(tag, message, throwable)
                else -> Log.d(tag, message)
            }
        }
    }

    private fun sanitizeImportedStemOnly(raw: String): String {
        val leaf = raw.trim().substringAfterLast('/').substringAfterLast('\\').trim()
        val withoutExt = leaf.substringBeforeLast('.', leaf)
        val cleaned = UNSAFE_FILENAME_CHARS.replace(withoutExt, "_").trim().trimEnd('.')
        if (cleaned.isBlank()) throw IllegalArgumentException("ファイル名が空です")
        return cleaned
    }

    private data class RemoteMetadata(
        val contentLength: Long,
        val sha256: String?
    )

    data class ImportedTaskModel(
        val path: String,
        /** ファイル名から拡張子を除いた文字列（一意・ストレージ上の名前） */
        val fileNameStem: String,
        /** チャットのモデル一覧用の短い表示名（HF は `repo__file` の右側優先） */
        val shortDisplayName: String,
        /** HF 由来ファイルのとき左側（所有者_リポジトリ 相当）、それ以外は null */
        val hfRepoQualifier: String? = null,
    ) {
        companion object {
            fun fromImportedFile(file: File): ImportedTaskModel {
                val stem = file.nameWithoutExtension
                val (repo, short) = splitHfImportedStem(stem)
                return ImportedTaskModel(
                    path = file.absolutePath,
                    fileNameStem = stem,
                    shortDisplayName = short.ifBlank { stem },
                    hfRepoQualifier = repo,
                )
            }
        }
    }

    /** HF ダウンロードファイル名 `owner_repo__path_to_file` を分割する */
    fun splitHfImportedStem(fullStem: String): Pair<String?, String> {
        val sep = "__"
        val idx = fullStem.indexOf(sep)
        if (idx <= 0 || idx + sep.length >= fullStem.length) return null to fullStem
        val left = fullStem.substring(0, idx)
        val right = fullStem.substring(idx + sep.length)
        return left to right
    }

    /**
     * repoQualifier（`owner_repo` 形式、`__` 左側）から HF modelId（`owner/repo`）を復元する。
     * HF の modelId は必ず `owner/repo` の形式（スラッシュ1個）なので、
     * 最初のアンダースコアをスラッシュに置換すれば復元できる。
     */
    fun hfModelIdFromRepoQualifier(repoQualifier: String): String? {
        val firstUnderscore = repoQualifier.indexOf('_')
        if (firstUnderscore <= 0 || firstUnderscore >= repoQualifier.length - 1) return null
        return repoQualifier.substring(0, firstUnderscore) + "/" + repoQualifier.substring(firstUnderscore + 1)
    }

    data class HfModelSearchResult(
        val id: String,
        val downloads: Long,
        val likes: Long,
        val lastModified: String?,
        val privateModel: Boolean
    )

    data class HfModelFile(
        val path: String,
        val sizeBytes: Long?,
        val lastModified: String?
    )

    private data class ModelMetadata(
        val expectedBytes: Long,
        val expectedSha256: String?
    )

    fun resolveModelName(modelName: String): LocalModel {
        return when (modelName.lowercase()) {
            "gemma3n-4b", "gemma-3n-4b", "gemma3n_4b", "3n:4b" -> LocalModel.GEMMA3N_4B
            "gemma3n-2b", "gemma-3n-2b", "gemma3n_2b", "3n:2b" -> LocalModel.GEMMA3N_2B
            "gemma4-2b", "gemma-4-2b", "gemma4_2b", "4:2b" -> LocalModel.GEMMA4_2B
            "gemma4-4b", "gemma-4-4b", "gemma4_4b", "4:4b" -> LocalModel.GEMMA4_4B
            else -> LocalModel.GEMMA4_2B  // default
        }
    }

    fun modelFile(context: Context, model: LocalModel): File {
        val dir = File(context.filesDir, "models")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val filename = when (model) {
            LocalModel.GEMMA3N_2B -> GEMMA3N_2B_FILENAME
            LocalModel.GEMMA3N_4B -> GEMMA3N_4B_FILENAME
            LocalModel.GEMMA4_2B -> GEMMA4_2B_FILENAME
            LocalModel.GEMMA4_4B -> GEMMA4_4B_FILENAME
        }
        return File(dir, filename)
    }

    /**
     * LocalModel からファイル名（modelIdentifier）を取得。
     * MemoryObserver.isMemoryLowForFileSize / checkDownloadResources の
     * modelIdentifier 引数に渡すために使用する。
     */
    fun modelFileName(model: LocalModel): String {
        return when (model) {
            LocalModel.GEMMA3N_2B -> GEMMA3N_2B_FILENAME
            LocalModel.GEMMA3N_4B -> GEMMA3N_4B_FILENAME
            LocalModel.GEMMA4_2B -> GEMMA4_2B_FILENAME
            LocalModel.GEMMA4_4B -> GEMMA4_4B_FILENAME
        }
    }

    /**
     * Ensure any dispatch/native libs bundled in `assets/models/` are copied
     * into `context.filesDir/models/` so LiteRT can discover vendor dispatch .so files.
     * This is tolerant: if no assets/models exist or there are no .so files, it is a no-op.
     */
    suspend fun ensureDispatchLibraries(context: Context) = withContext(Dispatchers.IO) {
        val targetDir = File(context.filesDir, "models").apply { if (!exists()) mkdirs() }
        val assetDir = "models"
        val assetList = runCatching { context.assets.list(assetDir)?.toList() ?: emptyList() }.getOrNull() ?: emptyList()
        if (assetList.isEmpty()) {
            Log.d(TAG, "ensureDispatchLibraries: no assets found in assets/$assetDir")
            return@withContext
        }

        for (asset in assetList) {
            try {
                if (!asset.lowercase().endsWith(".so")) continue
                val outFile = File(targetDir, asset)
                if (outFile.exists()) {
                    Log.d(TAG, "ensureDispatchLibraries: already exists: ${outFile.absolutePath}")
                    continue
                }
                context.assets.open("$assetDir/$asset").use { input ->
                    outFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                Log.i(TAG, "ensureDispatchLibraries: extracted $asset to ${outFile.absolutePath}")
            } catch (e: FileNotFoundException) {
                // asset missing; continue
                Log.w(TAG, "ensureDispatchLibraries: asset not found: $asset", e)
            } catch (e: Exception) {
                Log.w(TAG, "ensureDispatchLibraries: failed to extract $asset", e)
            }
        }
    }

    /**
     * `models/imported` に残っている `.litertlm` を `.task` にリネームする。
     * Room の selectedModel など保存パスを更新するため、(旧パス, 新パス) を返す。
     */
    fun migrateImportedLegacyLiteRtLmFiles(context: Context): List<Pair<String, String>> {
        val importedDir = File(context.filesDir, "models/imported")
        if (!importedDir.isDirectory) return emptyList()
        val legacyFiles = importedDir.listFiles()
            ?.filter { it.isFile && it.name.lowercase().endsWith(".litertlm") }
            ?: return emptyList()
        if (legacyFiles.isEmpty()) return emptyList()
        val results = mutableListOf<Pair<String, String>>()
        for (legacy in legacyFiles.sortedBy { it.name }) {
            if (validateImportedTaskFile(legacy).isFailure) {
                Log.w(TAG, "Skip imported litertlm migrate (invalid): ${legacy.name}")
                continue
            }
            val base = legacy.nameWithoutExtension
            var dest = File(importedDir, "$base.task")
            if (dest.exists()) {
                dest = File(importedDir, "${base}_${System.currentTimeMillis()}.task")
            }
            val oldPath = legacy.absolutePath
            val legacyMeta = metadataFile(legacy)
            val destMeta = metadataFile(dest)
            if (!legacy.renameTo(dest)) {
                Log.w(TAG, "Failed to rename imported litertlm: ${legacy.name}")
                continue
            }
            if (legacyMeta.exists()) {
                if (destMeta.exists()) destMeta.delete()
                if (!legacyMeta.renameTo(destMeta)) {
                    runCatching {
                        legacyMeta.copyTo(destMeta, overwrite = true)
                        legacyMeta.delete()
                    }.onFailure { Log.w(TAG, "Failed to copy legacy meta for imported model", it) }
                }
            }
            results.add(oldPath to dest.absolutePath)
        }
        return results
    }

    fun listImportedTaskModels(context: Context): List<ImportedTaskModel> {
        importedTaskModelsCache?.let { return it }
        val dir = File(context.filesDir, "models/imported")
        if (!dir.exists()) {
            importedTaskModelsCache = emptyList()
            return emptyList()
        }
        val result = dir.listFiles()
            ?.asSequence()
            ?.filter {
                it.isFile && (
                    it.name.lowercase().endsWith(".task") ||
                        it.name.lowercase().endsWith(".litertlm") ||
                        it.name.lowercase().endsWith(".gguf")
                    )
            }
            // 一覧は従来どおりファイル名で mmproj を除外する。
            // 全 GGUF をメタデータ走査するとリスト表示が固まって空に見えるため、
            // 厳密判定 (GgufMetadataReader.isMmprojFile) はインポート時のみ使う。
            ?.filter { !it.name.lowercase().contains("mmproj") }
            ?.filter { validateImportedTaskFile(it).isSuccess }
            ?.sortedByDescending { it.lastModified() }
            ?.map { ImportedTaskModel.fromImportedFile(it) }
            ?.toList()
            ?: emptyList()
        importedTaskModelsCache = result
        return result
    }

    fun listImportedMmprojModels(context: Context): List<ImportedTaskModel> {
        val dir = File(context.filesDir, "models/imported")
        if (!dir.exists()) return emptyList()
        return dir.listFiles()
            ?.asSequence()
            ?.filter {
                val name = it.name.lowercase()
                // 一覧互換: ファイル名に mmproj を含む .gguf / .mmproj のみ。
                // メタデータ厳密判定はインポート経路で実施済み。
                it.isFile && name.contains("mmproj") &&
                    (name.endsWith(".gguf") || name.endsWith(".mmproj"))
            }
            ?.sortedByDescending { it.lastModified() }
            ?.map { ImportedTaskModel.fromImportedFile(it) }
            ?.toList()
            ?: emptyList()
    }

    suspend fun searchHuggingFaceModels(
        context: Context,
        query: String,
        limit: Int = 20
    ): Result<List<HfModelSearchResult>> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = query.trim()
            if (normalized.isBlank()) return@runCatching emptyList()

            val encodedQuery = URLEncoder.encode(normalized, "UTF-8")
            val safeLimit = limit.coerceIn(1, 50)
            val url =
                "https://huggingface.co/api/models?search=$encodedQuery&sort=downloads&direction=-1&limit=$safeLimit&full=true"
            val (response, _) = httpGetTextWithNextLink(context, url)
            parseHfModelSearchResults(response)
        }
    }

    /** 指定URLから続きの検索結果を取得する。nextPageUrl は前回の応答から得たURL。 */
    suspend fun searchHuggingFaceModelsNextPage(
        context: Context,
        nextPageUrl: String
    ): Result<Pair<List<HfModelSearchResult>, String?>> = withContext(Dispatchers.IO) {
        runCatching {
            val (response, nextLink) = httpGetTextWithNextLink(context, nextPageUrl)
            Pair(parseHfModelSearchResults(response), nextLink)
        }
    }

    private fun parseHfModelSearchResults(response: String): List<HfModelSearchResult> {
        val array = JSONArray(response)
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val id = item.optString("id").ifBlank { continue }
                add(
                    HfModelSearchResult(
                        id = id,
                        downloads = item.optLong("downloads", 0L),
                        likes = item.optLong("likes", 0L),
                        lastModified = item.optString("lastModified").ifBlank { null },
                        privateModel = item.optBoolean("private", false)
                    )
                )
            }
        }
    }

    suspend fun listHuggingFaceDownloadableFiles(
        context: Context,
        modelId: String
    ): Result<List<HfModelFile>> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = modelId.trim()
            if (normalized.isBlank()) return@runCatching emptyList()

            // Bug fix: モデル管理画面を開くたびに HF へ API コールしていたため、
            // 詳細表示までにラグが出ていた。レスポンス本文をキャッシュして
            // 2 回目以降はローカルで即時返すようにする。
            val repoPath = encodeRepoPath(normalized)
            val url = "https://huggingface.co/api/models/$repoPath/tree/main?recursive=1&expand=1"
            val cacheKey = "tree:$normalized"
            val response = com.nezumi_ai.utils.HfMetadataCache.getOrLoad(context, cacheKey) {
                httpGetText(context, url)
            }
            val siblings = JSONArray(response)
            buildList {
                for (i in 0 until siblings.length()) {
                    val sibling = siblings.optJSONObject(i) ?: continue
                    val type = sibling.optString("type")
                    if (type.isNotBlank() && type != "file") continue
                    val path = sibling.optString("path").ifBlank {
                        sibling.optString("rfilename")
                    }.ifBlank { continue }
                    if (!isDownloadableModelFile(path)) continue
                    val size =
                        if (sibling.has("size")) sibling.optLong("size", -1L).takeIf { it >= 0L } else null
                    add(
                        HfModelFile(
                            path = path,
                            sizeBytes = size,
                            lastModified = sibling.optString("lastModified").ifBlank { null }
                        )
                    )
                }
            }.sortedBy { it.path.lowercase() }
        }
    }

    suspend fun fetchHuggingFaceReadme(
        context: Context,
        modelId: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = modelId.trim()
            if (normalized.isBlank()) return@runCatching ""
            // Bug fix: README もモデル詳細を開くたび取得していたものをキャッシュさせる。
            val cacheKey = "readme:$normalized"
            com.nezumi_ai.utils.HfMetadataCache.get(context, cacheKey)?.let { return@runCatching it }
            val repoPath = encodeRepoPath(normalized)
            val candidates = listOf("README.md", "README")
            var lastException: Exception? = null
            for (candidate in candidates) {
                try {
                    val url = "https://huggingface.co/$repoPath/raw/main/$candidate"
                    val body = httpGetText(context, url)
                    com.nezumi_ai.utils.HfMetadataCache.put(context, cacheKey, body)
                    return@runCatching body
                } catch (e: Exception) {
                    lastException = e
                }
            }
            throw IllegalStateException("README を取得できませんでした", lastException)
        }
    }

    suspend fun findMmprojCandidates(
        context: Context,
        modelId: String,
        targetFilePath: String? = null
    ): Result<List<HfModelFile>> = withContext(Dispatchers.IO) {
        runCatching {
            val files = listHuggingFaceDownloadableFiles(context, modelId).getOrThrow()
            val mmprojFiles = files.filter { it.path.lowercase().endsWith(".mmproj") }

            if (targetFilePath.isNullOrBlank() || mmprojFiles.isEmpty()) return@runCatching mmprojFiles

            fun normalizeName(name: String): String {
                return name.lowercase()
                    .replace(Regex("\\.mmproj$"), "")
                    .replace(Regex("[-_]?mmproj(?:[-_]?f[0-9]+)?$"), "")
                    .replace(Regex("[-_]?[Qq][0-9].*$"), "")
                    .replace(Regex("[-_]+"), "-")
                    .trim('-', '_')
            }

            val modelBase = normalizeName(File(targetFilePath).nameWithoutExtension)
            val matched = mmprojFiles.filter { mmproj ->
                val mmprojBase = normalizeName(File(mmproj.path).name)
                mmprojBase.startsWith(modelBase) || modelBase.startsWith(mmprojBase) ||
                    mmprojBase.contains(modelBase) || modelBase.contains(mmprojBase)
            }

            matched
        }
    }

    suspend fun downloadHuggingFaceModelFile(
        context: Context,
        modelId: String,
        filePath: String,
        onProgress: ((downloadedBytes: Long, totalBytes: Long) -> Unit)? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val normalizedModelId = modelId.trim()
            val normalizedFilePath = filePath.trim()
            if (normalizedModelId.isBlank() || normalizedFilePath.isBlank()) {
                throw IllegalArgumentException("modelId / filePath が空です")
            }
            if (!isDownloadableModelFile(normalizedFilePath)) {
                throw IllegalArgumentException("ダウンロード対象外の拡張子です: $normalizedFilePath")
            }

            val importedDir = File(context.filesDir, "models/imported")
            if (!importedDir.exists()) {
                importedDir.mkdirs()
            }

            val finalName =
                "${normalizedModelId.replace('/', '_')}__${normalizedFilePath.replace('/', '_')}"
                    .replace(Regex("[^A-Za-z0-9._-]"), "_")
            val outFile = File(importedDir, finalName)
            if (outFile.isFile && outFile.canRead() && outFile.length() > 0L) {
                Log.d(TAG, "HF file already exists, skipping download: ${outFile.name}")
                cacheToolSupportAfterImport(context, outFile)
                onProgress?.invoke(outFile.length(), outFile.length())
                return@runCatching outFile
            }

            val encodedModel = encodeRepoPath(normalizedModelId)
            val encodedPath = normalizedFilePath.split('/').joinToString("/") {
                URLEncoder.encode(it, "UTF-8").replace("+", "%20")
            }
            val url = "https://huggingface.co/$encodedModel/resolve/main/$encodedPath?download=true"
            runCatching {
                downloadFileWithRetry(context, url, outFile, onProgress)
            }.onFailure {
                // 部分ファイル (.download) は削除しない:
                //   ネットワーク断・手動中断からの再開時に続きから取得できるように保持する。
                runCatching { outFile.delete() }
                runCatching { metadataFile(outFile).delete() }
                throw it
            }
            val lowerOut = outFile.name.lowercase()
            val isMmproj = lowerOut.contains("mmproj")
            when {
                lowerOut.endsWith(".task") || lowerOut.endsWith(".litertlm") -> {
                    validateModelFileForUse(outFile).getOrElse { reason ->
                        outFile.delete()
                        throw IllegalStateException("ダウンロードしたモデルを読み込めません: ${reason.message}")
                    }
                }
                lowerOut.endsWith(".gguf") || lowerOut.endsWith(".mmproj") || lowerOut.endsWith(".safetensors") -> {
                    validateModelFileForUse(outFile).getOrElse { reason ->
                        outFile.delete()
                        throw IllegalStateException("ダウンロードしたファイルを読み込めません: ${reason.message}")
                    }
                    if (isMmproj) {
                        linkMmprojToModel(context, outFile, normalizedModelId)
                    }
                }
                else -> {
                    validateModelFileForUse(outFile).getOrElse { reason ->
                        outFile.delete()
                        throw IllegalStateException("ダウンロードしたモデルを読み込めません: ${reason.message}")
                    }
                }
            }
            // ダウンロード完了 = リスト追加完了。インポート一覧・プリセット選択肢の
            // キャッシュを破棄して、モデル管理画面・プリセット画面へ即時反映させる。
            invalidateImportedListCache()
            com.nezumi_ai.data.preset.PresetModelCatalog.invalidateCache()
            cacheToolSupportAfterImport(context, outFile)
            outFile
        }
    }

    suspend fun cacheToolSupportAfterImport(context: Context, file: File) {
        val isGguf = file.name.endsWith(".gguf", ignoreCase = true)
        if (!isGguf && !file.name.endsWith(".litertlm", ignoreCase = true)) return
        if (isGguf && GgufMetadataReader.isMmprojFile(file)) return
        try {
            ModelToolSupport.isSupported(context, file.absolutePath)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not cache tool support for imported model: ${file.name}", e)
        }
    }

    fun huggingFaceImportedFile(context: Context, modelId: String, filePath: String): File {
        val normalizedModelId = modelId.trim()
        val normalizedFilePath = filePath.trim()
        val importedDir = File(context.filesDir, "models/imported")
        if (!importedDir.exists()) {
            importedDir.mkdirs()
        }
        val finalName =
            "${normalizedModelId.replace('/', '_')}__${normalizedFilePath.replace('/', '_')}"
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(importedDir, finalName)
    }

    fun deleteHuggingFacePartial(context: Context, modelId: String, filePath: String) {
        val outFile = huggingFaceImportedFile(context, modelId, filePath)
        File("${outFile.absolutePath}.download").delete()
    }

    fun importTaskFromUri(context: Context, uri: Uri): Result<File> = runCatching {
        val displayName = queryDisplayName(context, uri) ?: "custom_model.task"
        val lower = displayName.lowercase()
        if (!lower.endsWith(".task") && !lower.endsWith(".litertlm") && !lower.endsWith(".gguf") &&
            !lower.endsWith(".mmproj") && !lower.endsWith(".safetensors")
        ) {
            throw IllegalArgumentException(".task / .litertlm / .gguf / .mmproj / .safetensors ファイルのみ追加できます")
        }
        val importedDir = File(context.filesDir, "models/imported")
        if (!importedDir.exists()) {
            importedDir.mkdirs()
        }
        val leafName = displayName.trim().substringAfterLast('/').substringAfterLast('\\').trim()
            .ifBlank { displayName.trim() }
        val safeName = sanitizeImportedLeafFileName(leafName)
        var outFile = File(importedDir, safeName)
        if (outFile.exists()) {
            val base = safeName.substringBeforeLast('.')
            val extension = safeName.substringAfterLast('.', "")
            val suffix = if (extension.isBlank()) "" else ".$extension"
            outFile = File(importedDir, "${base}_${System.currentTimeMillis()}$suffix")
        }
        
        // ファイルコピー（バッファサイズを大きくして効率化＆同期化を確実に）
        var copiedBytes = 0L
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(outFile).use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } > 0) {
                    output.write(buffer, 0, bytesRead)
                    copiedBytes += bytesRead
                }
                // バッファをフラッシュ
                output.flush()
                // ファイルディスクリプタを同期化（OSレベルで実際にディスクに書き込まれるまで待機）
                output.channel?.force(true)
            }
        } ?: throw IllegalStateException("ファイルを開けませんでした")
        
        // コピー後、ファイルシステムのキャッシュが確実に反映されるまで待機
        // (まれにディレイが必要なファイルシステムがある)
        if (!outFile.exists() || outFile.length() == 0L) {
            throw IllegalStateException("ファイルコピーが失敗した可能性があります：${outFile.absolutePath}")
        }
        
        Log.d(TAG, "Imported task file: ${outFile.absolutePath} ($copiedBytes bytes)")
        
        // インポート直後に厳密なバリデーション
        validateImportedTaskFile(outFile).getOrElse { reason ->
            outFile.delete()
            throw IllegalArgumentException("この .task は読み込みできません: ${reason.message}")
        }

        // 一覧キャッシュを破棄（プリセット/チャットのモデル選択肢がすぐ反映されるように）
        invalidateImportedListCache()
        com.nezumi_ai.data.preset.PresetModelCatalog.invalidateCache()
        
        outFile
    }

    fun deleteImportedTask(context: Context, path: String): Result<Unit> = runCatching {
val importedDir = File(context.filesDir, "models/imported").canonicalFile
        val target = File(path).canonicalFile
        val importedPrefix = importedDir.path + File.separator

        // パス・トラバーサル対策（指定ディレクトリ外の操作を禁止）
        if (!target.path.startsWith(importedPrefix)) {
            throw IllegalArgumentException("削除対象のパスが不正です")
        }

        // ファイルが存在しない場合は何もしない（冪等性の確保）
        if (!target.exists()) return@runCatching

        // ファイル形式の厳密なチェック
        val lower = target.name.lowercase()
        if (!target.isFile || (!lower.endsWith(".task") && !lower.endsWith(".litertlm") && !lower.endsWith(".gguf") &&
                !lower.endsWith(".mmproj") && !lower.endsWith(".safetensors"))
        ) {
            throw IllegalArgumentException(".task / .litertlm / .gguf / .mmproj / .safetensors ファイルのみ削除できます")
        }

        // 削除実行
        if (!target.delete()) {
            throw IllegalStateException("ファイルの削除に失敗しました")
        }
        runCatching { metadataFile(target).delete() }
        // 検証キャッシュを無効化
        validationCache.remove(target.absolutePath)
        invalidateImportedListCache()
        com.nezumi_ai.data.preset.PresetModelCatalog.invalidateCache()
    }

    /**
     * `models/imported` 内のインポート済みモデルの rename（拡張子は維持）。
     * メタファイル `.meta` があれば追随する。
     */
    fun renameImportedTask(context: Context, oldPath: String, newStemInput: String): Result<File> = runCatching {
        val importedDir = File(context.filesDir, "models/imported").canonicalFile
        val oldFile = File(oldPath).canonicalFile
        val importedPrefix = importedDir.path + File.separator
        if (!oldFile.path.startsWith(importedPrefix)) {
            throw IllegalArgumentException("リネーム対象のパスが不正です")
        }
        if (!oldFile.exists() || !oldFile.isFile) {
            throw IllegalStateException("ファイルが見つかりません")
        }
        val lower = oldFile.name.lowercase()
        if (!lower.endsWith(".task") && !lower.endsWith(".litertlm") && !lower.endsWith(".gguf") &&
            !lower.endsWith(".mmproj") && !lower.endsWith(".safetensors")
        ) {
            throw IllegalArgumentException(".task / .litertlm / .gguf / .mmproj / .safetensors のみリネームできます")
        }
        val ext = oldFile.extension
        val stem = sanitizeImportedStemOnly(newStemInput)
        val parent = oldFile.parentFile ?: importedDir
        var dest = File(parent, "$stem.$ext")
        if (dest.absolutePath != oldFile.absolutePath && dest.exists()) {
            dest = File(parent, "${stem}_${System.currentTimeMillis()}.$ext")
        }
        val oldMeta = metadataFile(oldFile)
        if (!oldFile.renameTo(dest)) {
            throw IllegalStateException("リネームに失敗しました")
        }
        val newMeta = metadataFile(dest)
        if (oldMeta.exists()) {
            if (newMeta.exists()) newMeta.delete()
            if (!oldMeta.renameTo(newMeta)) {
                runCatching {
                    oldMeta.copyTo(newMeta, overwrite = true)
                    oldMeta.delete()
                }.onFailure { Log.w(TAG, "Failed to migrate meta after rename", it) }
            }
        }
        // 旧パスのキャッシュをクリアしてから検証（検証成功時に新しいキャッシュが作られる）
        validationCache.remove(oldFile.absolutePath)
        validateImportedTaskFile(dest).getOrThrow()
        invalidateImportedListCache()
        com.nezumi_ai.data.preset.PresetModelCatalog.invalidateCache()
        dest
    }

    fun isModelAvailable(context: Context, modelName: String): Boolean {
        val trimmed = modelName.trim()
        val lowered = trimmed.lowercase()
        // クラウドモデル: ローカルファイルの有無ではなく、API キー / Base URL が
        // 「モデル単位 or プロバイダ単位で利用可能に構成済み」かを見る。
        // CloudApiKeyStore.isConfiguredForContext(provider) だけだと、モデル個別オーバーライドの
        // API キーしか設定していない場合に false になり、
        // 「未ダウンロードです。設定画面でダウンロードしてください」と誤表示されていた。
        if (com.nezumi_ai.data.inference.cloud.CloudModelId.isCloud(modelName)) {
            return com.nezumi_ai.data.inference.cloud.CloudUserModelRegistry
                .isConfiguredForContext(context, trimmed)
        }
        if ((lowered.endsWith(".task") || lowered.endsWith(".litertlm")) && File(trimmed).isAbsolute) {
            return validateImportedTaskFile(File(trimmed)).isSuccess
        }
        if (lowered.endsWith(".gguf") && File(trimmed).isAbsolute) {
            val file = File(trimmed)
            return file.exists() && file.isFile && file.canRead() && file.length() > 0L
        }
        return isDownloaded(context, resolveModelName(modelName))
    }

/**
     * インポートされた .task/.litertlm/.gguf ファイルの基本的なバリデーション
     * 
     * MediaPipe LiteRT の .task ファイルはバイナリフォーマット（ZIP ではない）
     * したがって、ファイルサイズとアクセス権限のみ検証する
     */
    fun validateImportedTaskFile(file: File): Result<File> {
        validationCache[file.absolutePath]?.let { return it }

        val result = runCatching {
            validateModelFileForUse(file).getOrThrow()
        }

        validationCache[file.absolutePath] = result
        return result
    }

    fun validateModelFileForUse(file: File): Result<File> {
        return runCatching {
            if (!file.exists() || !file.isFile) {
                throw IllegalStateException("ファイルが見つかりません")
            }
            if (!file.canRead()) {
                throw IllegalStateException("ファイルを読み取れません")
            }
            val size = file.length()
            if (size <= 0L) {
                throw IllegalStateException("ファイルが空です")
            }
            if (size < WARN_SMALL_IMPORTED_TASK_BYTES) {
                safeLog(TAG, "Model file is very small: ${file.absolutePath} (${size} bytes)", 2)
            }

            val lower = file.name.lowercase()
            if (lower.endsWith(".task") || lower.endsWith(".litertlm")) {
                val header = ByteArray(8)
                file.inputStream().use { stream ->
                    stream.read(header)
                }

                val isZip = header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
                val isTfliteFlatbuffer = header[4] == 'T'.code.toByte() &&
                    header[5] == 'F'.code.toByte() &&
                    header[6] == 'L'.code.toByte() &&
                    header[7] == '3'.code.toByte()

                if (isTfliteFlatbuffer) {
                    safeLog(TAG, "Web用モデル検出: ${file.absolutePath} はTFLite FlatBuffer形式(Web版)です", 3)
                    throw IllegalStateException("Web用モデル: このファイルはMediaPipe Web用のモデルです。Androidアプリ用の.taskファイル（LiteRT形式）をご利用ください。")
                }

                if (isZip) {
                    safeLog(TAG, ".task file appears to be ZIP; ignoring ZIP-warning for known task bundles: ${file.absolutePath}", 1)
                }

                safeLog(TAG, "Binary model file validated: ${file.absolutePath} (${size} bytes)", 1)
            }

            if (lower.endsWith(".gguf")) {
                val header = ByteArray(4)
                file.inputStream().use { stream -> stream.read(header) }
                val isGguf =
                    header[0] == 'G'.code.toByte() &&
                        header[1] == 'G'.code.toByte() &&
                        header[2] == 'U'.code.toByte() &&
                        header[3] == 'F'.code.toByte()
                if (!isGguf) {
                    safeLog(TAG, "GGUF magic header not found (may be non-gguf): ${file.absolutePath}", 1)
                }
            }

            file
        }
    }

    /**
     * ZIPアーカイブの整合性を詳細にチェック
     * 破損している場合は詳細エラーログを出力
     */
    private fun validateZipIntegrity(file: File) {
        try {
            ZipFile(file).use { zip ->
                val entries = zip.entries()
                var entryCount = 0
                var hasWasmFile = false
                var hasWebDirectory = false
                
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    entryCount++
                    
                    // Web用モデルの検出
                    val entryName = entry.name.lowercase()
                    if (entryName.endsWith(".wasm")) {
                        hasWasmFile = true
                        Log.w(TAG, "Web format model detected (WASM): ${entry.name}")
                    }
                    if (entryName.startsWith("web/") || entryName.contains("/web/")) {
                        hasWebDirectory = true
                        Log.w(TAG, "Web format model detected (directory): ${entry.name}")
                    }
                    
                    // エントリを実際に読み込み可能か確認
                    try {
                        zip.getInputStream(entry).use { stream ->
                            val buffer = ByteArray(8192)
                            while (stream.read(buffer) > 0) {
                                // ストリーム読み込みテスト
                            }
                        }
                    } catch (e: Exception) {
                        throw IOException("ZIPエントリ読み込み失敗: ${entry.name}, ${e.message}", e)
                    }
                }
                
                // Web用モデルの場合は即座に拒否
                if (hasWasmFile || hasWebDirectory) {
                    throw IllegalStateException("Web用モデルはAndroidアプリで使用できません。本体デバイス用の.taskファイルを使用してください。")
                }
                
                if (entryCount == 0) {
                    throw IllegalStateException("ZIPアーカイブが空です")
                }
                Log.d(TAG, "ZIP archive validation passed: ${file.absolutePath} ($entryCount entries)")
            }
        } catch (zipException: Exception) {
            // 詳細なエラーログを出力
            Log.e(TAG, "ZIPファイル読み込みエラー: ${file.absolutePath}", zipException)
            Log.e(TAG, "エラー詳細: ${zipException.message}")
            
            // 破損ファイルの自動削除を検討
            if (shouldDeleteCorruptedFile(zipException)) {
                Log.i(TAG, "破損ファイルを削除します: ${file.absolutePath}")
                try {
                    file.delete()
                    Log.i(TAG, "破損ファイル削除完了")
                } catch (delException: Exception) {
                    Log.w(TAG, "破損ファイルの削除に失敗", delException)
                }
            }
            
            throw IllegalStateException("ZIPファイルが破損しています: ${zipException.message}", zipException)
        }
    }
    
    /**
     * ファイルが破損しているか判定（削除すべきか）
     */
    private fun shouldDeleteCorruptedFile(exception: Exception): Boolean {
        val message = exception.message ?: return false
        return message.contains("invalid LFH signature", ignoreCase = true) ||
                message.contains("invalid data") ||
                message.contains("corrupt", ignoreCase = true) ||
                message.contains("truncated", ignoreCase = true) ||
                message.contains("unexpected end", ignoreCase = true)
    }
    
    /**
     * モデルファイルをクリアして再ダウンロード可能な状態にする
     */
    fun clearCorruptedModel(context: Context, model: LocalModel): Result<Unit> = runCatching {
        val file = modelFile(context, model)
        if (file.exists()) {
            file.delete()
            Log.i(TAG, "モデルファイルをクリアしました: ${file.absolutePath}")
        }
        val metadataFile = File(file.parentFile, file.name + ".metadata")
        if (metadataFile.exists()) {
            metadataFile.delete()
            Log.i(TAG, "メタデータをクリアしました: ${metadataFile.absolutePath}")
        }
    }

    /**
     * ダウンロード済みかどうかの確認
     */
    fun isDownloaded(context: Context, model: LocalModel): Boolean {
        val file = modelFile(context, model)
        // 以前のシンプルな exists() チェックを、より信頼性の高い isValidDownloadedFile に委譲
        return isValidDownloadedFile(file)
    }

    /**
     * モデル読み込み前の最終検証 (SHA-256 / サイズチェック)
     * 破損している場合は自動的に削除する
     * メタデータが無い場合は自動生成を試みる
     */
    fun validatedModelFileForLoad(context: Context, model: LocalModel): Result<File> {
        val file = modelFile(context, model)
        
        if (!file.exists() || file.length() <= 0L) {
            return Result.failure(IllegalStateException("モデルファイルが存在しません"))
        }

        var metadata = readMetadata(file)
        
        // メタデータが無い場合、自動復旧を試みる
        if (metadata == null) {
            Log.w(TAG, "Metadata not found for ${file.name}. Attempting recovery by computing hash...")
            return try {
                val actualSha = sha256Blocking(file)
                val fileLength = file.length()
                writeMetadata(file, fileLength, actualSha)
                Log.i(TAG, "Successfully recovered metadata for ${file.name}")
                Result.success(file)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to recover metadata: ${file.name}", e)
                Result.failure(IllegalStateException("モデルの整合性メタデータがありません"))
            }
        }

        // ファイルサイズ検証
        if (file.length() != metadata.expectedBytes) {
            deleteModel(context, model)
            return Result.failure(IllegalStateException("モデルサイズが不正です"))
        }

        // ハッシュ値検証 (これが破損対策の要)
        val expectedSha = metadata.expectedSha256
        if (expectedSha.isNullOrBlank()) {
            deleteModel(context, model)
            return Result.failure(IllegalStateException("モデル整合性情報が不足しています"))
        }

        val actualSha = runCatching { sha256Blocking(file) }.getOrElse {
            return Result.failure(IllegalStateException("モデル検証に失敗しました: ${it.message}"))
        }
        
        if (!actualSha.equals(expectedSha, ignoreCase = true)) {
            deleteModel(context, model)
            return Result.failure(IllegalStateException("モデルが破損しています"))
        }

        return Result.success(file)
    }

 // リポジトリ更新チェック用: モデルのダウンロード URL を返す
    fun remoteUrlForModel(model: LocalModel): String? {
        return when (model) {
            LocalModel.GEMMA3N_2B -> GEMMA3N_2B_HF_URL
            LocalModel.GEMMA3N_4B -> GEMMA3N_4B_HF_URL
            LocalModel.GEMMA4_2B -> GEMMA4_2B_HF_URL
            LocalModel.GEMMA4_4B -> GEMMA4_4B_HF_URL
        }
    }

 // SHA256 ハッシュキャッシュ: リポジトリ更新チェックで毎回ファイル全体の
    //   SHA256 を計算するとコストが高いため、ファイルパス→(lastModified, hash) の
    //   キャッシュを持つ。ファイルの最終更新時刻が変わらなければキャッシュを再利用する。
    private data class Sha256CacheEntry(
        val fileLastModified: Long,
        val fileLength: Long,
        val hash: String
    )
    private val sha256Cache = ConcurrentHashMap<String, Sha256CacheEntry>()

 // ローカルファイルの SHA256 を計算（キャッシュ付き）
    fun getCachedLocalSha256(file: File): String? {
        if (!file.exists() || file.length() <= 0L) return null
        val cacheKey = file.absolutePath
        val cached = sha256Cache[cacheKey]
        val currentLastMod = file.lastModified()
        val currentLen = file.length()
        // ファイルの最終更新時刻とサイズが変わっていなければキャッシュを再利用
        if (cached != null && cached.fileLastModified == currentLastMod && cached.fileLength == currentLen) {
            return cached.hash
        }
        // キャッシュミスまたはファイル変更済み: 実際に計算する
        return runCatching {
            val hash = sha256Blocking(file)
            sha256Cache[cacheKey] = Sha256CacheEntry(currentLastMod, currentLen, hash)
            hash
        }.onFailure {
            Log.w(TAG, "getCachedLocalSha256 failed for ${file.absolutePath}", it)
        }.getOrNull()
    }

 // リモートファイルの SHA256 を HEAD リクエストで取得（ETag / X-Linked-Etag から抽出）
    fun getRemoteSha256(urlString: String, token: String): String? {
        return try {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 15_000
                requestMethod = "HEAD"
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "nezumi-ai/1.0")
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            try {
                conn.connect()
                if (conn.responseCode !in 200..299) return null
                extractSha256FromHeaders(conn)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "getRemoteSha256 failed for $urlString", e)
            null
        }
    }

    fun previewTreeUrl(model: LocalModel): String {
        return when (model) {
            LocalModel.GEMMA3N_2B -> "https://huggingface.co/google/gemma-3n-E2B-it-litert-preview"
            LocalModel.GEMMA3N_4B -> "https://huggingface.co/google/gemma-3n-E4B-it-litert-preview"
            LocalModel.GEMMA4_2B -> "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/tree/main"
            LocalModel.GEMMA4_4B -> "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/tree/main"
        }
    }

    fun deleteModel(context: Context, model: LocalModel): Boolean {
        val file = modelFile(context, model)
        return withModelTryLock(context, model) {
            val tmpFile = File("${file.absolutePath}.download")
            val metaFile = metadataFile(file)
            val legacyFilename = legacyLiteRtLmFilename(model)
            // skip legacy file operations when legacyLiteRtLmFilename is empty (e.g. Gemma4)
            val legacyLiteRtLm = if (legacyFilename.isNotEmpty()) File(file.parentFile, legacyFilename) else null
            val legacyLiteRtLmTmp = legacyLiteRtLm?.let { File("${it.absolutePath}.download") }
            val legacyLiteRtLmMeta = legacyLiteRtLm?.let { File("${it.absolutePath}.meta") }

            cleanupTempFiles(file)

            val deletedMain = !file.exists() || file.delete()
            val deletedTmp = !tmpFile.exists() || tmpFile.delete()
            val deletedMeta = !metaFile.exists() || metaFile.delete()
            val deletedLegacyMain = legacyLiteRtLm == null || !legacyLiteRtLm.exists() || legacyLiteRtLm.delete()
            val deletedLegacyTmp = legacyLiteRtLmTmp == null || !legacyLiteRtLmTmp.exists() || legacyLiteRtLmTmp.delete()
            val deletedLegacyMeta = legacyLiteRtLmMeta == null || !legacyLiteRtLmMeta.exists() || legacyLiteRtLmMeta.delete()
            deletedMain && deletedTmp && deletedMeta && deletedLegacyMain && deletedLegacyTmp && deletedLegacyMeta
        }.also { success ->
            if (success == true) {
                com.nezumi_ai.data.preset.PresetModelCatalog.invalidateCache()
            }
        } ?: false
    }

    fun deleteTempDownload(context: Context, model: LocalModel): Boolean {
        val file = modelFile(context, model)
        val tmpFile = File("${file.absolutePath}.download")
        // UIスレッドから呼ばれることがあるので、ロックが取れない場合は無理に待たない
        val result = withModelTryLock(context, model) {
            !tmpFile.exists() || tmpFile.delete()
        }
        return result ?: (!tmpFile.exists() || tmpFile.delete())
    }

    suspend fun ensureDownloaded(
        context: Context,
        model: LocalModel,
        onProgress: ((downloadedBytes: Long, totalBytes: Long) -> Unit)? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        val file = modelFile(context, model)
        withModelLock(context, model) {
            coroutineContext.ensureActive()
            migrateLegacyLiteRtLmToTaskIfNeeded(file, model)
            cleanupLegacyLiteRtLmFiles(file, model)
            // 1) 空ファイルだけを不完全ファイルとして削除する。小容量の有効モデルも許可する。
            if (file.exists() && file.length() == 0L) {
                Log.w(TAG, "Empty model file, removing")
                file.delete()
                metadataFile(file).delete()
            }

            // 2) 有効なファイルが存在するなら即返す（サイズ+SHAメタデータあり）
            if (isValidDownloadedFile(file)) {
                Log.d(TAG, "Valid model file already exists: ${file.absolutePath}")
                return@withModelLock Result.success(file)
            }

            val url = when (model) {
                LocalModel.GEMMA3N_2B -> GEMMA3N_2B_HF_URL
                LocalModel.GEMMA3N_4B -> GEMMA3N_4B_HF_URL
                LocalModel.GEMMA4_2B -> GEMMA4_2B_HF_URL
                LocalModel.GEMMA4_4B -> GEMMA4_4B_HF_URL
            }

            try {
                val remoteMetadata = getRemoteMetadata(url, HfAuthManager.getToken(context))
                if (remoteMetadata != null && recoverExistingDownloadedFile(
                        file = file,
                        remoteContentLength = remoteMetadata.contentLength,
                        expectedSha256 = remoteMetadata.sha256
                    )
                ) {
                    Log.d(TAG, "Recovered existing model file without re-download: ${file.absolutePath}")
                    return@withModelLock Result.success(file)
                } else if (remoteMetadata == null) {
                    Log.w(TAG, "Could not fetch remote metadata; skipping storage pre-check and recovery")
                }

                // 3) 復旧できない既存ファイルは削除
                if (file.exists()) {
                    Log.w(TAG, "Invalid model file detected. Redownloading: ${file.absolutePath}")
                    file.delete()
                    metadataFile(file).delete()
                }

                val requiredSpace = remoteMetadata?.contentLength
                if (requiredSpace != null && !hasEnoughSpace(file, requiredSpace)) {
                    return@withModelLock Result.failure(
                        IllegalStateException(
                            "ディスク容量不足です。${requiredSpace / (1024 * 1024)}MB以上の空き容量が必要です"
                        )
                    )
                }

                downloadFileWithRetry(context, url, file, onProgress)

                // 最低限のサイズ・メタデータ整合性チェック（SHAはメタデータ側で必須化）
                if (!isValidDownloadedFile(file)) {
                    return@withModelLock Result.failure(IllegalStateException("ダウンロードファイルの整合性検証に失敗しました"))
                }

                Log.d(TAG, "Model download completed: ${file.absolutePath} (${file.length()} bytes)")
                com.nezumi_ai.data.preset.PresetModelCatalog.invalidateCache()
                Result.success(file)
            } catch (e: Exception) {
                Log.e(TAG, "Download failed", e)
                Result.failure(e)
            }
        }
    }

    private fun recoverExistingDownloadedFile(
        file: File,
        remoteContentLength: Long,
        expectedSha256: String?
    ): Boolean {
        if (!file.exists() || !file.isFile) return false
        val length = file.length()
        if (length <= 0L) return false

        // HEAD失敗時はcontentLengthが推定値の可能性があるため、SHA取得時のみサイズ厳密化
        if (!expectedSha256.isNullOrBlank() && remoteContentLength > 0L && length != remoteContentLength) {
            return false
        }

        val actualSha = runCatching { sha256Blocking(file) }.getOrNull() ?: return false
        if (!expectedSha256.isNullOrBlank() && !actualSha.equals(expectedSha256, ignoreCase = true)) {
            Log.w(TAG, "Remote hash differs from local file hash. Trusting local measured hash for metadata recovery.")
        }

        // 検証時は「実ファイルから計算したSHA」を正として扱う
        writeMetadata(file, length, actualSha)
        return true
    }

    private suspend fun downloadFileWithRetry(
        context: Context,
        urlString: String,
        outFile: File,
        onProgress: ((downloadedBytes: Long, totalBytes: Long) -> Unit)?
    ) {
        var lastException: Exception? = null
        var restartFromZeroCount = 0
        var reachedFullDownloadOnce = false
        var reachedNearCompletionOnce = false
        val tmpFile = File("${outFile.absolutePath}.download")
        
        repeat(MAX_RETRIES) { attempt ->
            try {
                Log.d(TAG, "Download attempt ${attempt + 1}/$MAX_RETRIES: $urlString")
                val restarted = downloadFile(
                    context = context,
                    urlString = urlString,
                    outFile = outFile,
                    onProgress = { downloaded, total ->
                        if (total > 0L && downloaded >= (total * 98L / 100L)) {
                            reachedNearCompletionOnce = true
                        }
                        if (total > 0L && downloaded >= total) {
                            reachedFullDownloadOnce = true
                        }
                        onProgress?.invoke(downloaded, total)
                    }
                )
                if (restarted) restartFromZeroCount++
                if (restartFromZeroCount >= 2) {
                    throw IllegalStateException(
                        "ダウンロード再開に失敗したため中断しました（0からの再取得が繰り返されています）。" +
                            "ネットワークやサーバー応答を確認してください。"
                    )
                }
                return // 成功時はリターン
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 中断 (一時停止) 時に部分ファイルが残っている場合は「失敗」ではなく「中断」として通知し、
                // 部分ファイルを保持して次回のレジュームに備える。
                if (tmpFile.exists() && tmpFile.length() > 0L) {
                    throw PauseRequestedException(
                        "ダウンロードを中断しました (${tmpFile.length() / (1024 * 1024)}MB 保存済み)。再開時は続きから取得します。"
                    )
                }
                throw e
            } catch (e: Exception) {
                lastException = e
                Log.w(TAG, "Attempt ${attempt + 1} failed: ${e.message}")

                // 100% 到達後の失敗は再取得ループに見えるため、同一ジョブ内での再ダウンロードを止める
                if (reachedFullDownloadOnce || reachedNearCompletionOnce) {
                    throw e
                }
                
                if (attempt < MAX_RETRIES - 1) {
                    // リトライ待機（キャンセル可能）
                    delay(RETRY_DELAY_MS)
                }
            }
        }
        
        throw lastException ?: Exception("Download failed after $MAX_RETRIES attempts")
    }

    /**
     * @return true if it had to restart from zero due to Range not supported.
     */
    private suspend fun downloadFile(
        context: Context,
        urlString: String,
        outFile: File,
        onProgress: ((downloadedBytes: Long, totalBytes: Long) -> Unit)?
    ): Boolean {
        val tmpFile = File("${outFile.absolutePath}.download")
        tmpFile.parentFile?.mkdirs()

        var resumeFrom = if (tmpFile.exists()) tmpFile.length().coerceAtLeast(0L) else 0L
        var restartedFromZero = false

        // 破損した部分ファイルの検証:
        //   リモートの全体サイズが HEAD で分かる場合、部分ファイルがそれより大きい (= 重複書き込み等で
        //   壊れている) なら Range 再開しても確定時のサイズ不一致で必ず失敗するため、ここで削除して
        //   最初から取り直す。これにより「壊れたまま何度もリトライして全て失敗する」ループを防ぐ。
        if (resumeFrom > 0L) {
            val expectedTotal = runCatching { getRemoteMetadata(urlString, HfAuthManager.getToken(context)) }
                .getOrNull()?.contentLength ?: -1L
            if (expectedTotal > 0L && resumeFrom > expectedTotal) {
                Log.w(
                    TAG,
                    "Partial file is larger than remote total ($resumeFrom > $expectedTotal). " +
                        "Discarding corrupted partial file: ${tmpFile.absolutePath}"
                )
                tmpFile.delete()
                resumeFrom = 0L
                restartedFromZero = true
            }
        }

        fun openDownloadConnection(rangeStart: Long): HttpURLConnection {
            // 毎回SharedPreferencesからトークンを読み込む（メモリキャッシュしない）
            val token = HfAuthManager.getToken(context)
            return (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 30_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                requestMethod = "GET"
                setRequestProperty("User-Agent", "nezumi-ai/1.0")
                if (token.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
                if (rangeStart > 0L) {
                    setRequestProperty("Range", "bytes=$rangeStart-")
                }
            }
        }

        var connection = openDownloadConnection(resumeFrom)
        try {
            coroutineContext.ensureActive()
            connection.connect()
            val code = connection.responseCode

            if (resumeFrom > 0L && code == HttpURLConnection.HTTP_OK) {
                // サーバーがRangeを受け付けない場合は先頭から取り直す
                connection.disconnect()
                tmpFile.delete()
                resumeFrom = 0L
                restartedFromZero = true
                connection = openDownloadConnection(0L)
                coroutineContext.ensureActive()
                connection.connect()
            }

            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                connection.disconnect()
                val message = when (responseCode) {
                    401 -> "Download failed (HTTP 401). Hugging Faceのライセンス同意後、HF token (hf_xxx) を設定してください。"
                    403 -> "Download failed (HTTP 403). gemma規約を見て承認してください。"
                    else -> "Download failed (HTTP $responseCode)."
                }
                throw IllegalStateException(message)
            }

            val contentType = connection.contentType.orEmpty().lowercase()
            if (contentType.contains("text/html") || contentType.contains("application/json")) {
                throw IllegalStateException(
                    "Unexpected response Content-Type: $contentType. " +
                        "認証エラーや規約未同意の可能性があります。"
                )
            }

            val totalBytes = if (responseCode == HttpURLConnection.HTTP_PARTIAL) {
                val contentRange = connection.getHeaderField("Content-Range")
                val rangeTotal = contentRange
                    ?.substringAfterLast('/')
                    ?.toLongOrNull()
                rangeTotal ?: (resumeFrom + connection.contentLengthLong).takeIf { it > 0L } ?: -1L
            } else {
                connection.contentLengthLong
            }
            val expectedSha256 = extractSha256FromHeaders(connection)

            if (totalBytes <= 0L) {
                throw IllegalStateException("Cannot determine file size")
            }

            if (resumeFrom >= totalBytes) {
                if (outFile.exists()) outFile.delete()
                if (!tmpFile.renameTo(outFile)) {
                    throw IllegalStateException("Failed to save model file: ${outFile.absolutePath}")
                }
                // 既に全量あり：検証してメタデータを書き直す（キャンセル可能）
                val actualSha256 = sha256Suspend(outFile)
                if (!expectedSha256.isNullOrBlank() && !actualSha256.equals(expectedSha256, ignoreCase = true)) {
                    Log.w(TAG, "Checksum mismatch against remote header hash after resume-complete. Using local measured hash.")
                }
                writeMetadata(outFile, totalBytes, actualSha256)
                onProgress?.invoke(totalBytes, totalBytes)
                return restartedFromZero
            }

            onProgress?.invoke(resumeFrom, totalBytes)
            Log.d(TAG, "Downloading: $resumeFrom / $totalBytes bytes")

            connection.inputStream.use { input ->
                val append = responseCode == HttpURLConnection.HTTP_PARTIAL && resumeFrom > 0L
                FileOutputStream(tmpFile, append).buffered(BUFFER_SIZE).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var read: Int
                    var downloaded = resumeFrom

                    while (input.read(buffer).also { read = it } > 0) {
                        coroutineContext.ensureActive()
                        output.write(buffer, 0, read)
                        downloaded += read
                        onProgress?.invoke(downloaded, totalBytes)

                        // タイムアウト検出
                        if (downloaded > totalBytes * 1.1) {
                            throw IllegalStateException("Downloaded more than expected")
                        }
                    }
                    output.flush()
                }
            }

            // ファイル整合性確認
            if (tmpFile.length() != totalBytes) {
                // サイズ不一致の部分ファイルは破損しており、残しておくと次回 Range 再開時に
                // さらにずれた位置から追記して壊れたまま再失敗する。ここで削除して次回は 0 から取り直させる。
                Log.w(TAG, "File size mismatch: ${tmpFile.length()} vs $totalBytes. Deleting corrupted partial file and restarting from zero.")
                tmpFile.delete()
                throw IllegalStateException(
                    "File size mismatch: ${tmpFile.length()} vs $totalBytes"
                )
            }
            if (tmpFile.length() <= 0L) {
                throw IllegalStateException("Downloaded file is empty")
            }

            // ファイルを確定
            if (outFile.exists()) outFile.delete()
            if (!tmpFile.renameTo(outFile)) {
                throw IllegalStateException("Failed to save model file: ${outFile.absolutePath}")
            }

            // ここが「検証中...」で止まって見える主因になりやすいので、キャンセル可能にして確実にメタデータを書く
            val actualSha256 = sha256Suspend(outFile)
            if (!expectedSha256.isNullOrBlank() && !actualSha256.equals(expectedSha256, ignoreCase = true)) {
                Log.w(TAG, "Checksum mismatch against remote header hash. Using local measured hash.")
            }
            writeMetadata(outFile, totalBytes, actualSha256)

        } finally {
            connection.disconnect()
        }
        return restartedFromZero
    }

    private fun getRemoteMetadata(urlString: String, token: String): RemoteMetadata? {
        return try {
            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                requestMethod = "HEAD"
                setRequestProperty("User-Agent", "nezumi-ai/1.0")
                if (token.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }
            connection.connect()
            val length = connection.contentLengthLong
            val etag = connection.getHeaderField("X-Linked-Etag")
                ?: connection.getHeaderField("ETag")
            connection.disconnect()
            val normalizedHash = normalizeSha256FromEtag(etag)
            // #17 fix: return null when Content-Length is unavailable (removes 500MB hardcode)
            if (length <= 0) {
                Log.w(TAG, "HEAD request succeeded but no Content-Length returned")
                return null
            }
            RemoteMetadata(
                contentLength = length,
                sha256 = normalizedHash
            )
        } catch (e: Exception) {
            Log.w(TAG, "Cannot determine content length", e)
            null  // #17 fix: return null on failure; caller skips storage check
        }
    }

    private fun normalizeSha256FromEtag(rawEtag: String?): String? {
        if (rawEtag.isNullOrBlank()) return null
        val cleaned = rawEtag
            .trim()
            .removePrefix("W/")
            .trim('"')
            .removePrefix("sha256:")
            .lowercase()
        return if (cleaned.matches(Regex("^[a-f0-9]{64}$"))) cleaned else null
    }

    private fun encodeRepoPath(repoId: String): String {
        return repoId.split('/')
            .filter { it.isNotBlank() }
            .joinToString("/") {
                URLEncoder.encode(it, "UTF-8").replace("+", "%20")
            }
    }

    private fun isDownloadableModelFile(path: String): Boolean {
        val lowered = path.lowercase()
        return lowered.endsWith(".gguf") ||
            lowered.endsWith(".task") ||
            lowered.endsWith(".litertlm") ||
            lowered.endsWith(".mmproj")
    }

    /**
     * Hugging Face から落とした重みがチャット用マルチモーダル GGUF ではなく、
     * Stable Diffusion 系（SDXL / UNet / safetensors 等）の可能性が高いとき true。
     * この場合は mmproj の自動取得をスキップする。
     */
    fun isProbableStableDiffusionWeights(modelId: String, filePath: String): Boolean {
        val mid = modelId.lowercase()
        val fp = filePath.lowercase()
        if (fp.endsWith(".safetensors")) return true
        if (mid.contains("stable-diffusion") || mid.contains("stablediffusion")) return true
        if (mid.contains("sdxl") || mid.contains("/flux") || mid.contains("diffusers")) return true
        if (fp.contains("/unet") || fp.contains("unet.") || fp.contains("diffusion_pytorch")) return true
        if (fp.contains("/vae") || fp.contains("vae.") || fp.contains("text_encoder")) return true
        if (fp.contains("sdxl") || fp.contains("sd-") || fp.contains("sd_")) return true
        return false
    }

    private fun httpGetText(context: Context, urlString: String): String =
        httpGetTextWithNextLink(context, urlString).first

    /**
     * GETリクエストを送り、レスポンスボディと Link ヘッダーから取得した
     * 次ページURL（rel="next"）のペアを返す。
     */
    private fun httpGetTextWithNextLink(context: Context, urlString: String): Pair<String, String?> {
        val token = HfAuthManager.getToken(context)
        val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "nezumi-ai/1.0")
            if (token.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
        }
        try {
            connection.connect()
            val code = connection.responseCode
            val input = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = input?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("Hugging Face API error (HTTP $code): $body")
            }
            // Link: <https://...>; rel="next", <https://...>; rel="prev" のパース
            val nextLink = connection.getHeaderField("Link")
                ?.split(",")
                ?.map { it.trim() }
                ?.firstOrNull { it.contains("""rel="next"""") }
                ?.let { Regex("""<([^>]+)>""").find(it)?.groupValues?.getOrNull(1) }
            return Pair(body, nextLink)
        } finally {
            connection.disconnect()
        }
    }

    private fun hasEnoughSpace(file: File, requiredBytes: Long): Boolean {
        val stat = StatFs(file.parentFile?.absolutePath ?: return false)
        val availableBytes = stat.availableBytes
        val required = requiredBytes + MIN_FREE_DISK_BYTES
        return availableBytes >= required
    }

    private fun cleanupTempFiles(baseFile: File) {
        try {
            val tmpFile = File("${baseFile.absolutePath}.download")
            if (tmpFile.exists()) {
                tmpFile.delete()
                Log.d(TAG, "Cleaned up temp file: ${tmpFile.absolutePath}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cleanup temp files", e)
        }
    }

    /**
     * 旧 `.litertlm` を削除せず `.task` へリネームしてダウンロードし直しを避ける。
     */
    private fun migrateLegacyLiteRtLmToTaskIfNeeded(taskFile: File, model: LocalModel) {
        val parent = taskFile.parentFile ?: return
        val legacyFilename = legacyLiteRtLmFilename(model)
        if (legacyFilename.isEmpty()) return  // Gemma4 etc. have no legacy file
        val legacy = File(parent, legacyFilename)
        if (!legacy.isFile) return
        if (isValidDownloadedFile(taskFile)) return

        if (legacy.length() <= 0L) {
            Log.w(TAG, "Legacy litertlm is empty; skipping migration: ${legacy.absolutePath}")
            return
        }

        if (taskFile.exists()) {
            taskFile.delete()
            metadataFile(taskFile).delete()
        }

        val legacyMeta = metadataFile(legacy)
        val destMeta = metadataFile(taskFile)
        if (!legacy.renameTo(taskFile)) {
            Log.w(TAG, "Failed to rename legacy litertlm to .task: ${legacy.name}")
            return
        }
        if (legacyMeta.exists()) {
            if (destMeta.exists()) destMeta.delete()
            if (!legacyMeta.renameTo(destMeta)) {
                runCatching {
                    legacyMeta.copyTo(destMeta, overwrite = true)
                    legacyMeta.delete()
                }.onFailure { Log.w(TAG, "Failed to copy legacy meta for bundled model", it) }
            }
        }
        Log.i(TAG, "Migrated bundled litertlm to .task: ${taskFile.name}")
    }

    /**
     * 検証済み `.task` があるときだけ旧拡張子の本体・メタを削除する（移行失敗時のデータ破棄を防ぐ）。
     */
    private fun cleanupLegacyLiteRtLmFiles(baseFile: File, model: LocalModel) {
        try {
            val legacyFilename = legacyLiteRtLmFilename(model)
            if (legacyFilename.isEmpty()) return  // Gemma4 etc. have no legacy file
            val legacy = File(baseFile.parentFile, legacyFilename)
            val legacyTmp = File("${legacy.absolutePath}.download")
            val legacyMeta = File("${legacy.absolutePath}.meta")
            val taskOk = isValidDownloadedFile(baseFile)
            if (taskOk) {
                if (legacy.exists()) legacy.delete()
                if (legacyMeta.exists()) legacyMeta.delete()
            }
            if (legacyTmp.exists()) legacyTmp.delete()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cleanup legacy litertlm files", e)
        }
    }

    private fun legacyLiteRtLmFilename(model: LocalModel): String {
        return when (model) {
            LocalModel.GEMMA3N_2B -> E2B_LEGACY_LITERTLM_FILENAME
            LocalModel.GEMMA3N_4B -> E4B_LEGACY_LITERTLM_FILENAME
            // Gemma4 has no legacy litertlm file; return empty string to avoid deleting Gemma3n files
            LocalModel.GEMMA4_2B -> ""
            LocalModel.GEMMA4_4B -> ""
        }
    }

    private fun isValidDownloadedFile(file: File): Boolean {
        if (!file.exists()) return false
        val fileLength = file.length()
        if (fileLength <= 0L) return false

        val metadata = readMetadata(file)
        if (metadata == null) {
            // サイズ下限は設けず、空ファイルのみ無効とする。
            // ダウンロード時は Content-Length との一致を別途検証する。
            return fileLength > 0L
        }

        // メタデータがある場合はサイズで検証
        // SHA256検証は読み込み時(validatedModelFileForLoad)で実施
        return fileLength == metadata.expectedBytes
    }

    private fun metadataFile(file: File): File = File("${file.absolutePath}.meta")
    private fun cancelMarkerFile(context: Context, model: LocalModel): File {
        val dir = File(context.filesDir, "models")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, ".${model.name.lowercase()}.cancel")
    }

    fun markCancelRequested(context: Context, model: LocalModel, requested: Boolean) {
        runCatching {
            val marker = cancelMarkerFile(context, model)
            if (requested) {
                marker.writeText(System.currentTimeMillis().toString())
            } else {
                if (marker.exists()) marker.delete()
            }
        }.onFailure {
            Log.w(TAG, "Failed to update cancel marker", it)
        }
    }

    fun isCancelRequested(context: Context, model: LocalModel): Boolean {
        return runCatching { cancelMarkerFile(context, model).exists() }.getOrDefault(false)
    }

    private fun readMetadata(file: File): ModelMetadata? {
        return try {
            val meta = metadataFile(file)
            if (!meta.exists()) return null
            val lines = meta.readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (lines.isEmpty()) return null
            val expectedBytes = lines.first().toLongOrNull() ?: return null
            val expectedSha = lines.getOrNull(1)
                ?.takeIf { it.matches(Regex("^[a-fA-F0-9]{64}$")) }
                ?.lowercase()
            ModelMetadata(expectedBytes, expectedSha)
        } catch (e: IOException) {
            Log.w(TAG, "Failed to read metadata: ${file.absolutePath}", e)
            null
        }
    }

    private fun writeMetadata(file: File, expectedBytes: Long, expectedSha256: String) {
        if (expectedBytes <= 0L) return
        try {
            metadataFile(file).writeText("$expectedBytes\n${expectedSha256.lowercase()}")
        } catch (e: IOException) {
            Log.w(TAG, "Failed to write metadata: ${file.absolutePath}", e)
        }
    }

    private fun extractSha256FromHeaders(connection: HttpURLConnection): String? {
        val candidates = listOf("X-Linked-ETag", "X-Linked-Etag", "ETag", "Content-Digest")
        val shaRegex = Regex("([a-fA-F0-9]{64})")
        for (name in candidates) {
            val value = connection.getHeaderField(name) ?: continue
            val normalized = value.replace("\"", "").replace("W/", "")
            val match = shaRegex.find(normalized)?.groupValues?.get(1)
            if (!match.isNullOrBlank()) {
                return match.lowercase()
            }
        }
        return null
    }

    private fun sha256Blocking(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(BUFFER_SIZE).use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private suspend fun sha256Suspend(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(BUFFER_SIZE).use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                coroutineContext.ensureActive()
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            }
    }

    private inline fun <T> withModelLock(context: Context, model: LocalModel, block: () -> T): T {
        val lockDir = File(context.filesDir, "models")
        if (!lockDir.exists()) lockDir.mkdirs()
        val lockFile = File(lockDir, ".${model.name.lowercase()}.lock")
        RandomAccessFile(lockFile, "rw").channel.use { channel ->
            val lock = channel.lock()
            try {
                return block()
            } finally {
                runCatching { lock.release() }
            }
        }
    }

    private inline fun <T> withModelTryLock(context: Context, model: LocalModel, block: () -> T): T? {
        val lockDir = File(context.filesDir, "models")
        if (!lockDir.exists()) lockDir.mkdirs()
        val lockFile = File(lockDir, ".${model.name.lowercase()}.lock")
        RandomAccessFile(lockFile, "rw").channel.use { channel ->
            val lock = channel.tryLock() ?: return null
            try {
                return block()
            } finally {
                runCatching { lock.release() }
            }
        }
    }

    private fun linkMmprojToModel(context: Context, mmprojFile: File, modelId: String) {
        val importedDir = mmprojFile.parentFile ?: return
        val repoQualifier = modelId.replace('/', '_')
        val modelFiles = importedDir.listFiles()?.filter {
            it.isFile && it.name.startsWith(repoQualifier) && 
            it.name.lowercase().endsWith(".gguf") && 
            !it.name.lowercase().contains("mmproj")
        } ?: return
        
        for (modelFile in modelFiles) {
            val caps = com.nezumi_ai.utils.ImportedModelCapabilityStore.get(context, modelFile.absolutePath)
            if (caps.mmprojPath == null) {
                com.nezumi_ai.utils.ImportedModelCapabilityStore.set(
                    context,
                    modelFile.absolutePath,
                    caps.copy(mmprojPath = mmprojFile.absolutePath, imageEnabled = true),
                    persistThinking = com.nezumi_ai.utils.ImportedModelCapabilityStore
                        .hasThinkingSetting(context, modelFile.absolutePath)
                )
                Log.d(TAG, "Linked mmproj ${mmprojFile.name} to model ${modelFile.name}")
            }
        }
    }
}
