package com.nezumi_ai.data.inference

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.nezumi_ai.R
import com.nezumi_ai.speech.TtsModelCatalog
import com.nezumi_ai.speech.TtsModelFamily
import com.nezumi_ai.speech.TtsModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

class TtsModelDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val repo = inputData.getString(KEY_REPOSITORY).orEmpty().trim()
        val family = TtsModelFamily.fromId(inputData.getString(KEY_FAMILY))
            ?: return@withContext failure("Unsupported TTS model family")
        if (!REPOSITORY_PATTERN.matches(repo)) {
            return@withContext failure("HF repository must use owner/repository format")
        }
        if (repo == TtsModelCatalog.KOKORO_FP16_REPOSITORY) {
            return@withContext failure("This Kokoro model is not compatible with sherpa-onnx (missing metadata)")
        }

        var modelDir: File? = null
        try {
            ensureNotificationChannel()
            setProgress(workDataOf(KEY_REPOSITORY to repo, KEY_FAMILY to family.id))
            val files = listRepositoryFiles(repo).map { remote ->
                RemoteFile(repo, remote.path, remote.path, remote.size)
            }.toMutableList()
            if (repo == TtsModelCatalog.KOKORO_FP16_REPOSITORY) {
                files += listRepositoryFiles(TtsModelCatalog.KOKORO_SUPPORT_REPOSITORY)
                    .filter { isKokoroSupportAsset(it.path) }
                    .map { remote ->
                        RemoteFile(
                            TtsModelCatalog.KOKORO_SUPPORT_REPOSITORY,
                            remote.path,
                            "support/${remote.path}",
                            remote.size
                        )
                    }
            }
            if (files.isEmpty()) throw IllegalStateException("No supported model files found in $repo")
            val totalBytes = files.sumOf { it.size }.coerceAtLeast(1L)
            if (totalBytes > MAX_TOTAL_BYTES) {
                throw IllegalArgumentException("Model repository is too large to download (${formatBytes(totalBytes)}; limit is 1 GB)")
            }

            val targetDir = TtsModelStore.modelDirectory(applicationContext, repo)
            modelDir = targetDir
            if (!targetDir.exists() && !targetDir.mkdirs()) {
                throw IllegalStateException("Could not create TTS model directory")
            }
            setForeground(foregroundInfo(repo, 0L, totalBytes))

            var completedBytes = 0L
            files.forEachIndexed { index, remote ->
                if (isStopped) throw CancellationException("TTS model download cancelled")
                val destination = safeChild(targetDir, remote.destinationPath)
                if (destination.isFile && remote.size > 0L && destination.length() == remote.size) {
                    completedBytes += destination.length()
                    return@forEachIndexed
                }
                destination.parentFile?.let {
                    if (!it.exists() && !it.mkdirs()) throw IllegalStateException("Could not create model directory")
                }
                val actualBytes = downloadFile(
                    remote.repository,
                    remote.path,
                    destination,
                    MAX_TOTAL_BYTES - completedBytes
                ) { downloaded ->
                    val progress = completedBytes + downloaded
                    val data = progressData(repo, family, progress, totalBytes, index + 1, files.size)
                    setProgress(data)
                    setForeground(foregroundInfo(repo, progress, totalBytes))
                }
                completedBytes += actualBytes
                setProgress(progressData(repo, family, completedBytes, totalBytes, index + 1, files.size))
            }

            requireCompatibleAssets(targetDir, family)
            TtsModelStore.writeManifest(applicationContext, family, repo)
            Result.success(
                workDataOf(
                    KEY_REPOSITORY to repo,
                    KEY_FAMILY to family.id,
                    KEY_TOTAL_BYTES to completedBytes
                )
            )
        } catch (e: CancellationException) {
            modelDir?.deleteRecursively()
            throw e
        } catch (e: Exception) {
            modelDir?.deleteRecursively()
            Result.failure(
                workDataOf(
                    KEY_ERROR to (e.message ?: "TTS model download failed"),
                    KEY_REPOSITORY to repo,
                    KEY_FAMILY to family.id
                )
            )
        }
    }

    private fun listRepositoryFiles(repo: String): List<RemoteFile> {
        val token = HfAuthManager.getToken(applicationContext)
        val pendingDirectories = ArrayDeque<String>()
        val visitedDirectories = HashSet<String>()
        val files = LinkedHashMap<String, RemoteFile>()
        pendingDirectories.add("")

        while (pendingDirectories.isNotEmpty()) {
            if (isStopped) throw CancellationException("TTS model download cancelled")
            val directory = pendingDirectories.removeFirst()
            if (!visitedDirectories.add(directory)) continue
            if (visitedDirectories.size > MAX_DIRECTORIES) {
                throw IllegalArgumentException("HF repository has too many directories")
            }

            val pathSuffix = directory.takeIf(String::isNotEmpty)
                ?.let { "/" + encodePath(it) }
                .orEmpty()
            val connection = URL(
                "https://huggingface.co/api/models/$repo/tree/main$pathSuffix?expand=true"
            ).openConnection() as HttpURLConnection
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            if (token.isNotBlank()) connection.setRequestProperty("Authorization", "Bearer $token")
            try {
                val code = connection.responseCode
                if (code !in 200..299) {
                    throw httpException(code, "HF repository listing failed")
                }
                val json = connection.inputStream.bufferedReader().use { it.readText() }
                val entries = JSONArray(json)
                for (i in 0 until entries.length()) {
                    val entry = entries.getJSONObject(i)
                    val rawPath = entry.optString("path").trim()
                    if (rawPath.isBlank()) continue
                    val path = if (directory.isBlank() || rawPath.startsWith("$directory/") || rawPath == directory) {
                        rawPath
                    } else {
                        "$directory/$rawPath"
                    }
                    if (!isSafeRelativePath(path)) continue
                    when (entry.optString("type")) {
                        "directory" -> pendingDirectories.add(path)
                        "file" -> if (shouldDownload(path)) {
                            val lfsSize = entry.optJSONObject("lfs")?.optLong("size", 0L) ?: 0L
                            val size = lfsSize.takeIf { it > 0L } ?: entry.optLong("size", 0L)
                            files[path] = RemoteFile("", path, path, size)
                            if (files.size > MAX_FILES) {
                                throw IllegalArgumentException("HF repository has too many files")
                            }
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
        }
        return files.values.sortedBy { it.path }
    }

    private fun shouldDownload(path: String): Boolean {
        val name = path.substringAfterLast('/').lowercase()
        if (name.startsWith(".") || name in IGNORED_FILES) return false
        if (path.startsWith("espeak-ng-data/") || path.startsWith("dict/")) return true
        return ASSET_EXTENSIONS.any(name::endsWith)
    }

    private fun isKokoroSupportAsset(path: String): Boolean {
        val name = path.substringAfterLast('/').lowercase()
        return path.startsWith("espeak-ng-data/") ||
            path.startsWith("dict/") ||
            name == "tokens.txt" ||
            name.startsWith("lexicon-") ||
            name.endsWith(".fst")
    }

    private suspend fun downloadFile(
        repo: String,
        path: String,
        destination: File,
        maxBytes: Long,
        onProgress: suspend (Long) -> Unit
    ): Long {
        val token = HfAuthManager.getToken(applicationContext)
        val url = "https://huggingface.co/$repo/resolve/main/${encodePath(path)}?download=true"
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", USER_AGENT)
        if (token.isNotBlank()) connection.setRequestProperty("Authorization", "Bearer $token")
        val temporary = File(destination.parentFile, "${destination.name}.download")
        var downloaded = 0L
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw httpException(code, "HF model file download failed: $path")
            connection.inputStream.use { input ->
                temporary.outputStream().buffered().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var lastReportedBytes = 0L
                    var lastReportedTime = SystemClock.elapsedRealtime()
                    while (true) {
                        if (isStopped) throw CancellationException("TTS model download cancelled")
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (downloaded + read > maxBytes) {
                            throw IllegalArgumentException("Downloaded files exceed the 1 GB model limit")
                        }
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = SystemClock.elapsedRealtime()
                        if (downloaded - lastReportedBytes >= PROGRESS_INTERVAL_BYTES ||
                            now - lastReportedTime >= PROGRESS_INTERVAL_MS
                        ) {
                            onProgress(downloaded)
                            lastReportedBytes = downloaded
                            lastReportedTime = now
                        }
                    }
                }
            }
            if (downloaded == 0L) {
                throw IllegalStateException("Downloaded model file is empty: $path")
            }
            if (connection.getHeaderFieldLong("Content-Length", -1L) > 0L &&
                downloaded != connection.getHeaderFieldLong("Content-Length", -1L)
            ) {
                throw IllegalStateException("Incomplete model file download: $path")
            }
            if (!temporary.isFile || temporary.length() == 0L) {
                throw IllegalStateException("Downloaded model file is empty: $path")
            }
            if (destination.exists() && !destination.delete()) {
                throw IllegalStateException("Could not replace the previous model file: $path")
            }
            if (!temporary.renameTo(destination)) {
                temporary.copyTo(destination, overwrite = true)
                if (!temporary.delete()) temporary.deleteOnExit()
            }
            onProgress(downloaded)
            return downloaded
        } catch (e: Exception) {
            temporary.delete()
            throw e
        } finally {
            connection.disconnect()
        }
    }

    private fun requireCompatibleAssets(directory: File, family: TtsModelFamily) {
        val files = directory.walkTopDown().filter(File::isFile).toList()
        require(files.any { it.extension.equals("onnx", true) }) { "No ONNX model found" }
        require(files.any { it.name.equals("tokens.txt", true) }) { "tokens.txt is missing" }
        require(directory.walkTopDown().any {
            it.isDirectory && it.name.equals("espeak-ng-data", ignoreCase = true)
        }) { "espeak-ng-data is missing" }
        if (family != TtsModelFamily.PIPER) {
            require(files.any { it.name.equals("voices.bin", true) }) { "voices.bin is missing" }
        }
    }

    private fun safeChild(root: File, relativePath: String): File {
        require(isSafeRelativePath(relativePath)) { "Invalid model file path" }
        val rootCanonical = root.canonicalFile
        val target = File(root, relativePath.replace('/', File.separatorChar)).canonicalFile
        require(target.path.startsWith(rootCanonical.path + File.separator)) {
            "Model file path escapes the repository directory"
        }
        return target
    }

    private fun isSafeRelativePath(path: String): Boolean =
        path.isNotBlank() &&
            !path.startsWith('/') &&
            path.split('/').none { it.isBlank() || it == "." || it == ".." || '\\' in it }

    private fun httpException(code: Int, message: String): Exception = when (code) {
        401, 403 -> IllegalStateException("$message (HTTP $code). Check Hugging Face access and token.")
        else -> IllegalStateException("$message (HTTP $code)")
    }

    private fun progressData(
        repo: String,
        family: TtsModelFamily,
        downloaded: Long,
        total: Long,
        currentFile: Int,
        fileCount: Int
    ) = workDataOf(
        KEY_REPOSITORY to repo,
        KEY_FAMILY to family.id,
        KEY_DOWNLOADED_BYTES to downloaded,
        KEY_TOTAL_BYTES to total,
        KEY_CURRENT_FILE to currentFile,
        KEY_FILE_COUNT to fileCount
    )

    private fun foregroundInfo(repo: String, downloaded: Long, total: Long): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("TTSモデルをダウンロード中")
            .setContentText(repo)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, ((downloaded * 100L) / total.coerceAtLeast(1L)).toInt(), false)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "TTSモデル", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun failure(message: String): Result =
        Result.failure(workDataOf(KEY_ERROR to message))

    private fun formatBytes(bytes: Long): String =
        String.format("%.1f MB", bytes / (1024.0 * 1024.0))

    private fun encodePath(path: String): String =
        path.split('/').joinToString("/") { URLEncoder.encode(it, Charsets.UTF_8.name()).replace("+", "%20") }

    private data class RemoteFile(
        val repository: String,
        val path: String,
        val destinationPath: String,
        val size: Long
    )

    companion object {
        const val TAG = "tts_hf_model_download"
        const val TAG_REPOSITORY_PREFIX = "tts_repo:"
        const val TAG_FAMILY_PREFIX = "tts_family:"
        const val KEY_REPOSITORY = "tts_repository"
        const val KEY_FAMILY = "tts_family"
        const val KEY_DOWNLOADED_BYTES = "tts_downloaded_bytes"
        const val KEY_TOTAL_BYTES = "tts_total_bytes"
        const val KEY_CURRENT_FILE = "tts_current_file"
        const val KEY_FILE_COUNT = "tts_file_count"
        const val KEY_ERROR = "tts_error"

        private const val CHANNEL_ID = "tts_model_download"
        private const val NOTIFICATION_ID = 8601
        private const val USER_AGENT = "nezumi-ai/1.0"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 120_000
        private const val MAX_DIRECTORIES = 500
        private const val MAX_FILES = 1_500
        private const val MAX_TOTAL_BYTES = 1024L * 1024L * 1024L
        private const val PROGRESS_INTERVAL_BYTES = 256L * 1024L
        private const val PROGRESS_INTERVAL_MS = 750L
        private val REPOSITORY_PATTERN = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")
        private val IGNORED_FILES = setOf(".gitattributes", "readme.md", "model_card.md")
        private val ASSET_EXTENSIONS = arrayOf(
            ".onnx",
            ".onnx_data",
            ".bin",
            ".txt",
            ".fst",
            ".json",
            ".yaml",
            ".yml",
            ".cfg",
            ".model",
            ".tokens",
            ".license"
        )

        fun enqueue(context: Context, family: TtsModelFamily, repository: String): Boolean {
            val repo = repository.trim()
            if (!REPOSITORY_PATTERN.matches(repo)) return false
            if (TtsModelStore.listInstalled(context).any { it.repository == repo && it.family == family }) {
                return false
            }
            val workManager = WorkManager.getInstance(context)
            val uniqueName = "tts_model_${sha256("${family.id}|$repo")}"
            val request = OneTimeWorkRequestBuilder<TtsModelDownloadWorker>()
                .setInputData(workDataOf(KEY_REPOSITORY to repo, KEY_FAMILY to family.id))
                .addTag(TAG)
                .addTag("$TAG_REPOSITORY_PREFIX$repo")
                .addTag("$TAG_FAMILY_PREFIX${family.id}")
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            workManager.enqueueUniqueWork(uniqueName, ExistingWorkPolicy.KEEP, request)
            return true
        }

        fun cancel(context: Context, family: TtsModelFamily, repository: String) {
            val uniqueName = "tts_model_${sha256("${family.id}|${repository.trim()}")}"
            WorkManager.getInstance(context).cancelUniqueWork(uniqueName)
        }

        private fun sha256(value: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
