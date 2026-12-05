package com.nezumi_ai.presentation.viewmodel.usecase

import android.content.Context
import android.util.Log
import com.nezumi_ai.data.database.entity.MessageEntity
import com.nezumi_ai.data.inference.Gemma4ThinkingParser
import com.nezumi_ai.data.inference.ToolPayloadSanitizer
import com.nezumi_ai.data.inference.ToolCallTags
import com.nezumi_ai.data.inference.ToolResultCard
import com.nezumi_ai.data.inference.prompt.ConversationInput
import com.nezumi_ai.data.inference.prompt.ConversationTurn
import com.nezumi_ai.data.inference.prompt.ModelNameHeuristics

/**
 * クラスタ C (プロンプト構築) を ChatViewModel から切り出した純粋ロジック層。
 *
 * Android 依存は [Context] を受け取る既存ビルダー ([PromptBuilder]) への橋渡しに限定し、
 * 文字列処理そのものはここに集約する。commonMain 化の際には Context 依存部分を
 * インターフェース越しに差し替える想定。
 * (ツール定義注入クラスタは今回の分割対象外のため、呼び出し元のインラインロジックは
 *  ChatViewModel 側に据え置きとする)
 */
class PromptBuildingUseCase {

    /** 1トークン ≈ 4文字の換算比率 (ChatViewModel から移管) */
    val tokenToCharRatio: Int = TOKEN_TO_CHAR_RATIO

    // ---- テキスト整形 / サニタイズ (純粋ロジック) ----

    fun trimPromptToWindow(prompt: String, contextWindowTokens: Int): String {
        val maxChars = contextWindowTokens * TOKEN_TO_CHAR_RATIO
        if (prompt.length <= maxChars) return prompt
        val trimmed = prompt.takeLast(maxChars)
        Log.d(TAG, "TRIM_PROMPT: contextWindow=$contextWindowTokens tokens (~${maxChars} chars) | original=${prompt.length} -> trimmed=${trimmed.length} chars")
        return trimmed
    }

    fun dropOldestConversationTurn(messages: List<MessageEntity>): List<MessageEntity> {
        val firstUser = messages.indexOfFirst { it.role == "user" }
        if (firstUser > 0) return messages.drop(firstUser)
        if (firstUser < 0) return messages
        val nextUser = messages.indexOfFirstAfter(firstUser) { it.role == "user" }
        return if (nextUser > 0) messages.drop(nextUser) else messages
    }

    private inline fun <T> List<T>.indexOfFirstAfter(index: Int, predicate: (T) -> Boolean): Int {
        for (i in index + 1 until size) if (predicate(this[i])) return i
        return -1
    }

    fun isGgufEngineModel(engineModelName: String): Boolean =
        engineModelName.lowercase().endsWith(".gguf")

    /** Remove only adjacent duplicate role-open markers from a rendered GGUF prompt. */
    fun normalizeGgufPromptRoleMarkers(prompt: String): String {
        if (prompt.isEmpty()) return prompt
        val markers = listOf(
            "<|im_start|>assistant",
            "<start_of_turn>model",
            "<|start_header_id|>assistant<|end_header_id|>"
        )
        return markers.fold(prompt) { current, marker ->
            val duplicate = Regex(
                "(?:${Regex.escape(marker)}\\s*){2,}",
                RegexOption.IGNORE_CASE
            )
            duplicate.replace(current) { marker + "\n" }
        }
    }

    fun isLikelyMarkdownTable(content: String): Boolean {
        if (!content.contains('|')) return false
        val lines = content.lines()
        if (lines.size < 2) return false
        return lines.zipWithNext().any { (a, b) ->
            a.contains('|') && (b.contains("|---") || b.contains("| :") || b.contains("|-"))
        }
    }

    fun mergeStreamingChunk(current: String, chunk: String): String {
        if (chunk.isEmpty()) return current
        if (current.isEmpty()) return chunk
        if (chunk == current) return current

        // 累積全文が届くケース
        if (chunk.startsWith(current)) return chunk
        // 既に反映済みの重複delta。短い chunk は通常単語にも出るので捨てない。
        if (chunk.length >= 8 && current.endsWith(chunk)) return current
        // 巻き戻った累積全文らしきケースは現状維持。
        if (chunk.length >= 32 && chunk.length >= current.length / 2 && current.startsWith(chunk)) {
            return current
        }

        // 保守的な重複検出
        val overlap = suffixPrefixOverlapConservative(current, chunk)
        if (overlap > 0) {
            val merged = current + chunk.substring(overlap)
            if (merged.length >= current.length) {
                return merged
            }
        }
        return current + chunk
    }

    private fun suffixPrefixOverlapConservative(left: String, right: String): Int {
        val maxCheckSize = minOf(left.length, right.length, 50)
        val minCheckSize = 8
        if (maxCheckSize < minCheckSize) return 0

        for (size in maxCheckSize downTo minCheckSize) {
            if (left.regionMatches(left.length - size, right, 0, size, ignoreCase = false)) {
                return size
            }
        }
        return 0
    }

    /**
     * 可視本文用にシンキングブロックだけを取り除く。
     * 標準 `<think>...</think>` に加え、Qwen 3.5+ の非対称 `<|think|>...<|/think|>` も対象。
     */
    fun stripThinkSectionsForDisplay(raw: String): String {
        if (raw.isEmpty()) return raw
        var text = raw
        val pairs = listOf(
            "<think>" to "</think>",
            "<|think|>" to "<|/think|>"
        )
        for ((open, close) in pairs) {
            while (true) {
                val start = text.indexOf(open)
                if (start < 0) break
                val end = text.indexOf(close, start)
                text = if (end >= 0) {
                    text.removeRange(start, end + close.length)
                } else {
                    text.substring(0, start)
                }
            }
        }
        return text.trim()
    }

    fun sanitizeAssistantOutputForModel(engineModelName: String, text: String): String {
        val normalized = text.trim()
        if (normalized.isEmpty()) return ""
        if (!engineModelName.lowercase().endsWith(".gguf")) return normalized
        val noLoop = stripSyntheticRoleLoopTail(normalized)
        return stripEmbeddedAssistantWrapper(noLoop)
            .replace(Regex("^(?i)(?:Assistant|アシスタント)\\s*[:：]\\s*"), "")
            .trim()
    }

    private fun stripEmbeddedAssistantWrapper(content: String): String {
        var normalized = content.trim()
        val leadingWrappers = listOf(
            Regex("^<\\|im_start\\|>assistant\\s*", RegexOption.IGNORE_CASE),
            Regex("^<start_of_turn>model\\s*", RegexOption.IGNORE_CASE),
            Regex("^<\\|start_header_id\\|>assistant<\\|end_header_id\\|>\\s*", RegexOption.IGNORE_CASE)
        )
        leadingWrappers.forEach { wrapper ->
            while (wrapper.containsMatchIn(normalized)) {
                val stripped = normalized.replace(wrapper, "")
                if (stripped == normalized) break
                normalized = stripped.trimStart()
            }
        }
        val trailingWrappers = listOf("<|im_end|>", "<end_of_turn>")
        trailingWrappers.forEach { marker ->
            if (normalized.endsWith(marker, ignoreCase = true)) {
                normalized = normalized.dropLast(marker.length).trimEnd()
            }
        }
        return normalized
    }

    private val userTurnMarkerRegex = Regex("(?i)(?:^|[\\s\\n\\r])(?:User|ユーザー)\\s*[:：]")
    private val assistantTurnMarkerRegex = Regex("(?i)(?:^|[\\s\\n\\r])(?:Assistant|アシスタント)\\s*[:：]")
    private val roleTurnMarkerRegex =
        Regex("(?i)(?:^|[\\s\\n\\r])(?:User|Assistant|ユーザー|アシスタント)\\s*[:：]")

    fun stripSyntheticRoleLoopTail(text: String): String {
        val normalized = text.trim()
        if (normalized.isEmpty()) return ""

        val markers = roleTurnMarkerRegex.findAll(normalized).take(16).toList()
        if (markers.size < 2) return normalized

        val first = markers.first()
        val cutIndex = if (first.range.first <= 2) {
            markers.getOrNull(1)?.range?.first ?: return normalized
        } else {
            first.range.first
        }
        if (cutIndex <= 0) return normalized

        val tail = normalized.substring(cutIndex)
        val hasUserTurn = userTurnMarkerRegex.containsMatchIn(tail)
        val hasAssistantTurn = assistantTurnMarkerRegex.containsMatchIn(tail)
        if (!hasUserTurn && !hasAssistantTurn) return normalized

        val clipped = normalized.substring(0, cutIndex).trimEnd().trimEnd(':', '：')
        if (clipped.isEmpty()) return normalized
        return clipped
    }

    fun sanitizeMessageContentForPrompt(
        msg: MessageEntity,
        isGgufEngine: Boolean = false,
        isCurrentTurn: Boolean = false
    ): String {
        val normalized = msg.content.trim()
        if (msg.role == "assistant") {
            if (normalized.isEmpty()) return ""
            val visibleOnly = Gemma4ThinkingParser.answerOnlyForModelContext(normalized)
            if (visibleOnly.isEmpty()) return ""
            // 履歴に保存された assistant 本文には `<tool_response>` ブロックが含まれる。
            // 入口 (formatToolResults 各経路) での無害化以後に書かれた履歴は既に安全だが、
            // 無害化導入以前の古い履歴には生の外部コンテンツが残り得るため、再構築時にも
            // タグを不活性化する (二度がけは全角化ベースのため冪等)。
            return stripSyntheticRoleLoopTail(
                normalizeGgufPromptRoleMarkers(
                    ToolPayloadSanitizer.sanitizeToolTags(stripEmbeddedAssistantWrapper(visibleOnly))
                )
            )
                .replace(Regex("^(?i)(?:Assistant|アシスタント)\\s*[:：]\\s*"), "")
                .trim()
        } else {
            // nezumi://videoframes / nezumi://txtfile マーカーは「画像」ではないので枚数に数えない
            val imageCount = msg.imageUri
                ?.split(",")
                ?.map { it.trim() }
                ?.count {
                    it.isNotEmpty() &&
                        !com.nezumi_ai.data.media.VideoAttachmentEncoding.isMarker(it) &&
                        !com.nezumi_ai.data.media.TextFileAttachmentEncoding.isMarker(it)
                }
                ?: 0
            val imageTokens: String = when {
                imageCount <= 0 -> ""
                isGgufEngine && isCurrentTurn ->
                    List(imageCount) { "<__media__>" }.joinToString(separator = "\n")
                else ->
                    msg.imageDescription?.takeIf { it.isNotBlank() }
                        ?: "(image x$imageCount)"
            }
            // ユーザー入力・添付テキストの本文にもツールコール系タグを紛れ込ませない。
            // コピペしたログ等に `<tool_call>` が含まれると、モデルが過去の自分の発話と
            // 誤認してツール実行フローに入る恐れがあるため、入口で不活性化する。
            val safeBody = ToolPayloadSanitizer.sanitizeToolTags(normalized)
            return when {
                imageTokens.isNotEmpty() && safeBody.isNotEmpty() -> "$imageTokens\n$safeBody"
                imageTokens.isNotEmpty() -> imageTokens
                else -> safeBody
            }
        }
    }

    /** Lambda adapter for sanitizeMessageContentForPrompt */
    fun makeSanitizer(
        isGgufEngine: Boolean,
        currentTurnMessageId: Long?
    ): (MessageEntity) -> String = { msg ->
        sanitizeMessageContentForPrompt(
            msg,
            isGgufEngine = isGgufEngine,
            isCurrentTurn = (msg.id == currentTurnMessageId && msg.role == "user")
        )
    }

    // ---- コンテキスト有効性判定 (assistant 応答のエラー除外) ----

    fun isAssistantErrorLikeMessage(content: String): Boolean {
        val t = content.trim()
        if (t.isEmpty()) return false
        if (t.startsWith("エラー:", ignoreCase = true)) return true
        return t.contains("Status Code:", ignoreCase = true) ||
            t.contains("Failed to invoke the compiled model", ignoreCase = true) ||
            t.contains("モデルがロードされていません", ignoreCase = true) ||
            t.contains("応答開始がタイムアウト", ignoreCase = true) ||
            t.contains("生成を停止しました", ignoreCase = true) ||
            t.contains("応答を生成できませんでした", ignoreCase = true) ||
            t.contains("マルチモーダル推論を行うには「mmproj」", ignoreCase = true) ||
            t.contains("指定した mmproj がこのベース GGUF", ignoreCase = true) ||
            t.contains("本文が得られませんでした", ignoreCase = true) ||
            t.contains("ビジョンを初期化", ignoreCase = true)
    }

    fun shouldExcludeFromModelContext(msg: MessageEntity): Boolean {
        if (msg.role != "assistant") return false
        if (msg.isStreaming) return true
        return isAssistantErrorLikeMessage(msg.content)
    }

    fun appendMemoryBlockToSystemPrompt(systemPrompt: String, memoryBlock: String?): String {
        if (memoryBlock.isNullOrBlank()) return systemPrompt
        return buildString {
            if (systemPrompt.isNotBlank()) {
                append(systemPrompt.trim())
                append("\n\n")
            }
            append(memoryBlock)
        }
    }

    fun buildMemorySearchQuery(messages: List<MessageEntity>): String {
        return messages.takeLast(4)
            .mapNotNull { msg ->
                val text = msg.content.trim().takeIf { it.isNotBlank() }
                when {
                    text.isNullOrBlank() -> null
                    msg.role == "assistant" -> "AI: $text"
                    msg.role == "user" -> "ユーザー: $text"
                    else -> null
                }
            }
            .joinToString(separator = "\n")
    }

    fun generateImageDescription(imageUris: List<String>): String {
        val count = imageUris.size
        val fileNames = imageUris.take(3)
            .mapNotNull { it.substringAfterLast("/").takeIf { name -> name.isNotEmpty() } }
            .joinToString(", ")
        return "Image: $fileNames (total $count image(s) shared)"
    }

    // ---- 部分終端補完 (停止時の表示崩れ防止) ----

    fun closePartialAssistantContent(content: String): String {
        if (content.isBlank()) return content
        var result = content
        val codeFenceCount = Regex("```").findAll(result).count()
        if (codeFenceCount % 2 == 1) {
            if (!result.endsWith("\n")) result += "\n"
            result += "```"
        }
        return result
    }

    fun closePartialThinking(thinking: String?): String? {
        if (thinking.isNullOrBlank()) return thinking
        var result = thinking
        val openCount = Regex("(?i)<think>").findAll(result).count()
        val closeCount = Regex("(?i)</think>").findAll(result).count()
        if (openCount > closeCount) {
            result += "</think>"
        }
        val openCount2 = Regex("<\\|think\\|>").findAll(result).count()
        val closeCount2 = Regex("<\\|/think\\|>").findAll(result).count()
        if (openCount2 > closeCount2) {
            result += "<|/think|>"
        }
        return result
    }

    // ---- Phase 6: ConversationInput 構築 (プロンプト構築の正規入口) ----

    /**
     * MessageEntity 列からエンジン非依存の [ConversationInput] を構築する。
     *
     * 旧来は GGUF / LiteRT / クラウドの各経路がそれぞれ messages + systemPrompt + ... を
     * 引き回していたが、ここで単一の正規入力に集約する (計画書 Phase 6)。
     * systemPrompt にはメモリブロック・ツール定義ブロック注入済みの最終文字列を渡す
     * (ツール定義は system 内連結の既存要件を維持するため toolsBlock 分離は行わない)。
     *
     * サニタイズは [sanitizeMessageContentForPrompt] を各ターンに適用し、
     * GGUF の現ターン (isCurrentTurn) では `<__media__>` トークンが content に含まれる。
     */
    fun buildConversationInput(
        messages: List<MessageEntity>,
        systemPrompt: String,
        enableThinking: Boolean,
        enableToolCalling: Boolean,
        currentTurnMessageId: Long?,
        isGgufEngine: Boolean,
    ): ConversationInput {
        val turns = messages.mapNotNull { msg ->
            val isCurrentTurn = msg.id == currentTurnMessageId && msg.role == "user"
            val content = sanitizeMessageContentForPrompt(
                msg,
                isGgufEngine = isGgufEngine,
                isCurrentTurn = isCurrentTurn
            ).trim()
            if (content.isBlank()) return@mapNotNull null
            val role = if (msg.role == "assistant") {
                ConversationTurn.Role.ASSISTANT
            } else {
                ConversationTurn.Role.USER
            }
            ConversationTurn(
                id = msg.id,
                role = role,
                content = content,
                isCurrentTurn = isCurrentTurn,
            )
        }
        return ConversationInput(
            systemInstruction = systemPrompt,
            history = turns,
            currentTurnId = currentTurnMessageId,
            toolsBlock = null,
            enableThinking = enableThinking,
            enableToolCalling = enableToolCalling,
        )
    }

    /**
     * シンキングの推論エフォート (low / medium / high) をプロンプトへ反映する (実配線済み)。
     *
     * IBM Granite 4 系の chat_template が採用する `{reasoning effort: low}` パターンを、
     * テンプレートの解釈条件 (`reasoning_effort == "low"` のときのみ) と同等に
     * 最終プロンプトへ挿入する。ネイティブレンダラ (llama.cpp minja) への
     * `reasoning_effort` 変数受け渡し経路は別途配線済みで、テンプレートが自前で
     * マーカーを挿入した場合はここでは二重挿入しない (マーカー検出で判定)。
     *
     * 値のガード: BINARY 粒度のモデルでは "low" 以外 (medium / high 等) は
     * テンプレート上「指定なし」と同一のため何も挿入しない。保存済み設定値が
     * モデル非対応のレベルでもクラッシュや不正プロンプトにはならない。
     */
    fun applyReasoningEffort(
        prompt: String,
        effortLevel: String,
        supportsEffort: Boolean = true,
    ): String {
        if (!supportsEffort) return prompt
        if (effortLevel.isBlank()) return prompt
        // Granite 系テンプレートの解釈に倣い "low" のときのみマーカーを挿入する。
        if (effortLevel.trim().lowercase() != "low") return prompt
        if (prompt.contains(REASONING_EFFORT_LOW_MARKER)) return prompt
        return prompt.trimEnd() + "\n\n" + REASONING_EFFORT_LOW_MARKER
    }


    // ---- ストリーミング表示用のツールカード復元 (ChatViewModel から移管) ----

    /** ストリーム途中テキストにツール呼び出しマークアップが含まれるか。 */
    fun hasStreamingToolCallMarkup(text: String): Boolean {
        val n = ToolCallTags.normalizeFullwidthToolTagDelimiters(text)
        return ToolCallTags.TOOL_CALL_OPEN in n ||
            ToolCallTags.GEMMA4_TOOL_CALL_OPEN in n ||
            n.contains("<function", ignoreCase = true)
    }

    /**
     * ネイティブ partial パーサーが content="" を返したとき、生の累積テキストから
     * インラインツールカード用の本文を復元する。思考ブロックは除き、未完の
     * `<tool_call>` は残す。
     */
    fun restoreStreamingContentForToolCards(
        engineModelName: String,
        rawAnswer: String
    ): String {
        val rawAccumulated = Gemma4ThinkingParser.sanitizeVisibleText(
            stripThinkSectionsForDisplay(rawAnswer),
            preserveToolCallTags = true
        )
        if (rawAccumulated.isBlank()) return ""
        if (hasStreamingToolCallMarkup(rawAccumulated)) {
            return sanitizeAssistantOutputForModel(engineModelName, rawAccumulated)
        }
        val visibleOutsideToolBlocks = rawAccumulated
            .replace(Regex("(?s)<tool_call>.*?</tool_call>"), "")
            .replace(Regex("(?s)<tool_response>.*?</tool_response>"), "")
            .substringBefore("<tool_call>")
            .trim()
        return if (visibleOutsideToolBlocks.isNotEmpty()) {
            sanitizeAssistantOutputForModel(engineModelName, rawAccumulated)
        } else {
            ""
        }
    }


    /**
     * ユーザー停止時に toolResultsJson へ user_stop カードを付与する。
     * @param stopMessage UI 表示文言 (R.string.vm_user_stopped_generation 等)
     */
    fun withUserStopCard(toolResultsJson: String?, stopMessage: String): String {
        val existingCards = if (!toolResultsJson.isNullOrBlank() && toolResultsJson != "[]") {
            ToolResultCard.listFromJsonArray(toolResultsJson)
        } else {
            emptyList()
        }
        if (existingCards.any { it.toolName == "user_stop" }) {
            return ToolResultCard.listToJsonArray(existingCards)
        }
        val stopCard = ToolResultCard(
            toolName = "user_stop",
            success = true,
            payload = mapOf(
                "message" to kotlinx.serialization.json.JsonPrimitive(stopMessage),
                "icon" to kotlinx.serialization.json.JsonPrimitive("")
            )
        )
        return ToolResultCard.listToJsonArray(existingCards + stopCard)
    }

    // ---- モデル名判定 (ModelNameHeuristics への委譲。旧 PromptBuilder 呼び出しの移行先) ----

    fun isGemma4Model(engineModelName: String): Boolean =
        ModelNameHeuristics.isGemma4Model(engineModelName)

    fun usesAssistantThinkingPrefill(engineModelName: String): Boolean =
        ModelNameHeuristics.usesAssistantThinkingPrefill(engineModelName)

    fun resolveModelNameForGemmaCheck(engineModelName: String): String =
        ModelNameHeuristics.resolveModelNameForCheck(engineModelName)

    companion object {
        private const val TAG = "PromptBuildingUseCase"
        private const val TOKEN_TO_CHAR_RATIO = 4

        /** Granite 系 chat_template が low effort 時に追記するマーカー文字列。 */
        private const val REASONING_EFFORT_LOW_MARKER = "{reasoning effort: low}"
    }
}
