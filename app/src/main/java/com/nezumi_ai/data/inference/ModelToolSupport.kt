package com.nezumi_ai.data.inference

import android.content.ComponentName
import android.content.Context
import com.nezumi_ai.data.inference.remote.GgufInferenceService
import com.nezumi_ai.data.inference.remote.LiteRtEngineService
import com.nezumi_ai.data.inference.remote.RemoteEngineConnection
import com.nezumi_ai.utils.ImportedModelCapabilityStore
import com.nezumi_ai.utils.GgufMetadataReader
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

object ModelToolSupport {
    private const val PREFS = "model_tool_support"

    private fun cacheIdentity(context: Context, modelId: String): Pair<String, String>? {
        if (!modelId.endsWith(".gguf", true) && !modelId.endsWith(".litertlm", true)) return null
        val file = File(modelId)
        if (!file.isFile) return null
        val selection = if (modelId.endsWith(".gguf", true)) {
            PromptTemplateStore.getSelection(context, modelId)
        } else null
        val fingerprint = listOf(file.length(), file.lastModified(), selection?.mode, selection?.customTemplate)
            .joinToString("\u0000")
        val digest = MessageDigest.getInstance("SHA-256").digest(fingerprint.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return file.canonicalPath to digest
    }

    fun cached(context: Context, modelId: String): Boolean? {
        val (path, fingerprint) = cacheIdentity(context, modelId) ?: return null
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(path, null) ?: return null
        val value = try {
            JSONObject(raw)
        } catch (e: org.json.JSONException) {
            android.util.Log.w("ModelToolSupport", "Invalid cached tool support for $modelId", e)
            return null
        }
        return if (value.optString("fingerprint") == fingerprint && value.has("supported")) {
            value.getBoolean("supported")
        } else null
    }

    suspend fun isSupported(context: Context, modelId: String): Boolean =
        isSupportedWithProbe(context, modelId, ::probe)

    internal suspend fun isSupportedWithProbe(
        context: Context,
        modelId: String,
        probe: suspend (Context, Boolean, String, String?) -> Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        val identity = cacheIdentity(context, modelId)
        cached(context, modelId)?.let { return@withContext it }
        val supported = resolve(context, modelId) { isGguf, path, template ->
            probe(context, isGguf, path, template)
        }
        if (identity != null) {
            val (path, fingerprint) = identity
            val value = JSONObject().put("fingerprint", fingerprint).put("supported", supported)
            check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(path, value.toString()).commit()) { "Failed to cache model tool support" }
        }
        supported
    }

    internal suspend fun resolve(
        context: Context,
        modelId: String,
        probe: suspend (isGguf: Boolean, modelPath: String, template: String?) -> Boolean
    ): Boolean {
        val isGguf = modelId.endsWith(".gguf", ignoreCase = true)
        val isLiteRtLm = modelId.endsWith(".litertlm", ignoreCase = true)
        if (!isGguf && !isLiteRtLm) {
            return if (com.nezumi_ai.data.inference.cloud.CloudModelId.isCloud(modelId)) {
                true
            } else if (modelId.contains('/') || modelId.contains('\\')) {
                ImportedModelCapabilityStore.get(context, modelId).toolCallingEnabled
            } else true
        }
        return withContext(Dispatchers.IO) {
            val file = File(modelId)
            require(file.isFile) { "Model file not found: $modelId" }
            val template = if (isGguf) {
                val selected = GgufFormatResolver.resolveChatTemplateText(context, modelId)
                val mode = PromptTemplateStore.getSelection(context, modelId).mode
                if (!selected.isNullOrBlank() && mode == PromptTemplateStore.MODE_AUTO) {
                    GgufMetadataReader.readToolChatTemplate(file) ?: selected
                } else selected
            } else null
            if (isGguf && template.isNullOrBlank()) return@withContext false
            probe(isGguf, modelId, template)
        }
    }

    private suspend fun probe(context: Context, isGguf: Boolean, path: String, template: String?): Boolean {
        val service = if (isGguf) GgufInferenceService::class.java else LiteRtEngineService::class.java
        val connection = RemoteEngineConnection(
            context.applicationContext,
            ComponentName(context.applicationContext, service),
            "ModelToolSupport"
        )
        try {
            return withTimeout(15_000) {
                connection.probeToolCallingSupport(path, template.orEmpty())
            }
        } finally {
            withContext(NonCancellable) { connection.disconnect() }
        }
    }
}
