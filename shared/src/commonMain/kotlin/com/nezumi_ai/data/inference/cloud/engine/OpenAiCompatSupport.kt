package com.nezumi_ai.data.inference.cloud.engine

import com.nezumi_ai.data.inference.CloudInferenceParams
import com.nezumi_ai.data.inference.cloud.CloudChatMessage
import com.nezumi_ai.data.inference.cloud.CloudThinkingEffort
import com.nezumi_ai.data.inference.cloud.ImageEncoding
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** OpenAI 互換 API 共通ヘルパ (commonMain 版)。未使用の extractFullMessage は削除済み。 */
internal object OpenAiCompatSupport {

    /**
     * Phase 5: role 付きメッセージ配列から直接構築する。
     * OpenAI 互換 API は system / user / assistant ロールをそのまま受ける。
     * TOOL_RESULT (ツール呼び出し継続) は OpenAI 標準の tool ロールではなく、
     * 平文ツールブロックを採用している現行設計に合わせて user ロールとして送る。
     */
    fun buildRequestBody(
        model: String, messages: List<CloudChatMessage>, config: CloudInferenceParams,
        stream: Boolean = true, useDataUriForImages: Boolean = true
    ): JsonObject {
        return buildJsonObject {
            put("model", model); put("stream", stream)
            // gpt-5 / gpt-6 / o 系は max_tokens を拒否し max_completion_tokens を要求する。
            // チャットスナップショットも max_completion_tokens だが reasoning_effort は 400 になる。
            // reasoning が none 以外のときは temperature / top_p も 400（gpt-6-luna 等）。
            // LM Studio など名前がこの系統でないエンドポイントは max_tokens のまま。
            val effort = CloudThinkingEffort.openaiRequestEffort(
                model, config.enableThinking, config.thinkingEffort
            )
            val allowSampling = CloudThinkingEffort.openaiAllowsSamplingParams(
                model, config.enableThinking, config.thinkingEffort
            )
            if (CloudThinkingEffort.openaiUsesMaxCompletionTokens(model)) {
                config.maxTokens?.let { put("max_completion_tokens", it) }
            } else {
                config.maxTokens?.let { put("max_tokens", it) }
            }
            if (allowSampling) {
                put("temperature", config.temperature.toDouble())
                put("top_p", config.topP.toDouble())
            }
            if (effort != null) put("reasoning_effort", effort)
            if (allowSampling && effort == null && config.customStopTokens.isNotEmpty()) {
                putJsonArray("stop") { config.customStopTokens.forEach { add(it) } }
            }
            putJsonArray("messages") {
                messages.forEach { msg ->
                    val role = when (msg.role) {
                        CloudChatMessage.Role.SYSTEM -> "system"
                        CloudChatMessage.Role.ASSISTANT -> "assistant"
                        CloudChatMessage.Role.USER,
                        CloudChatMessage.Role.TOOL_RESULT -> "user"
                    }
                    if (msg.text.isBlank() && msg.images.isEmpty()) return@forEach
                    addJsonObject {
                        put("role", role)
                        if (msg.images.isEmpty()) put("content", msg.text)
                        else putJsonArray("content") {
                            if (msg.text.isNotBlank()) addJsonObject { put("type", "text"); put("text", msg.text) }
                            msg.images.forEach { jpeg ->
                                addJsonObject {
                                    put("type", "image_url")
                                    putJsonObject("image_url") {
                                        put("url", if (useDataUriForImages) ImageEncoding.encodeJpegDataUri(jpeg) else ImageEncoding.encodeJpegBase64(jpeg))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    data class DeltaPieces(val content: String?, val thinking: String?)

    fun extractDeltaContent(payload: String, jsonParser: (String) -> JsonElement?): String? =
        extractDeltaPieces(payload, jsonParser).content

    fun extractDeltaPieces(payload: String, jsonParser: (String) -> JsonElement?): DeltaPieces {
        val trimmed = payload.trim()
        if (trimmed.isEmpty() || trimmed == "[DONE]") return DeltaPieces(null, null)
        val root = jsonParser(trimmed) as? JsonObject ?: return DeltaPieces(null, null)
        val choices = root["choices"] as? JsonArray ?: return DeltaPieces(null, null)
        val first = choices.firstOrNull() as? JsonObject ?: return DeltaPieces(null, null)
        val delta = first["delta"] as? JsonObject ?: return DeltaPieces(null, null)
        val content = delta["content"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
        val thinking = delta["reasoning_content"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
            ?: (delta["reasoning"] as? JsonObject)?.get("content")?.let {
                runCatching { it.jsonPrimitive.content }.getOrNull()
            }
            ?: delta["reasoning"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
        return DeltaPieces(content, thinking)
    }
}
