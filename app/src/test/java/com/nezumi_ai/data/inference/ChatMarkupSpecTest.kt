package com.nezumi_ai.data.inference

import com.nezumi_ai.data.inference.prompt.ModelNameHeuristics
import com.nezumi_ai.data.inference.prompt.ModelNameHeuristics.ThinkingPromptStyle
import com.nezumi_ai.data.inference.prompt.ModelNameHeuristics.ToolCallFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMarkupSpecTest {

    @Test
    fun extract_qwenSoftSwitchTemplate_usesCommandStyle() {
        val template = """
            {% if enable_thinking %}
            {{ message.content }} /think
            {% else %}
            {{ message.content }} /no_think
            {% endif %}
            <think>
            </think>
        """.trimIndent()

        val spec = ChatMarkupSpec.fromChatTemplate(template)
        assertEquals(ThinkingPromptStyle.QWEN_COMMAND, spec.thinkingStyle)
        assertTrue(spec.supportsThinking)
        assertTrue(spec.containsThinkingOpen("<think>abc"))
        assertTrue(spec.containsThinkingClose("abc</think>answer"))
    }

    @Test
    fun extract_gemma4Template_usesChannelStyleAndGemmaToolTags() {
        val template = """
            {% if enable_thinking %}<|think|>{% endif %}
            <|channel>thought
            reasoning
            <channel|>
            <|tool_call>call:search{"q":"x"}<tool_call|>
        """.trimIndent()

        val spec = ChatMarkupSpec.fromChatTemplate(template)
        assertEquals(ThinkingPromptStyle.GEMMA4_CHANNEL, spec.thinkingStyle)
        assertEquals(ToolCallFormat.GEMMA4, spec.toolCallFormat)
        assertTrue(spec.supportsTools)
    }

    @Test
    fun extract_genericToolCallTemplate_usesGenericFormat() {
        val template = """
            {% if tools is defined %}
            <tools>{{ tools }}</tools>
            {% endif %}
            <tool_call>{"name":"search"}</tool_call>
        """.trimIndent()

        val spec = ChatMarkupSpec.fromChatTemplate(template)
        assertEquals(ToolCallFormat.GENERIC, spec.toolCallFormat)
        assertTrue(spec.supportsTools)
    }

    @Test
    fun parse_and_parseStreaming_agree_on_closed_block() {
        val raw = "<think>plan</think>hello"
        val a = Gemma4ThinkingParser.parse(raw)
        val b = Gemma4ThinkingParser.parseStreaming(raw)
        assertEquals(a.thinking, b.thinking)
        assertEquals(a.answer, b.answer)
        assertEquals("plan", a.thinking)
        assertEquals("hello", a.answer)
    }

    @Test
    fun sanitized_text_cannot_be_split_again_so_raw_must_be_kept() {
        val raw = "<think>secret plan</think>visible answer"
        val sanitized = Gemma4ThinkingParser.sanitizeVisibleText(raw)
        assertEquals("visible answer", sanitized)
        val wronglyGuessed = Gemma4ThinkingParser.parseStreaming(
            rawInput = sanitized,
            treatUnmarkedInputAsThinking = true,
        )
        assertEquals("visible answer", wronglyGuessed.thinking)
        assertEquals("", wronglyGuessed.answer)

        val fromRaw = Gemma4ThinkingParser.parse(raw)
        assertEquals("secret plan", fromRaw.thinking)
        assertEquals("visible answer", fromRaw.answer)
    }

    @Test
    fun fromChatTemplate_blank_isPlainNone_notGemma4Default() {
        val empty = ChatMarkupSpec.fromChatTemplate("")
        val missing = ChatMarkupSpec.fromChatTemplate(null)
        assertEquals(ThinkingPromptStyle.PLAIN_COMPLETION, empty.thinkingStyle)
        assertEquals(ThinkingPromptStyle.PLAIN_COMPLETION, missing.thinkingStyle)
        assertFalse(empty.supportsThinking)
        assertFalse(missing.supportsThinking)
        assertTrue(empty.thinkingPairs.isEmpty())
        assertTrue(missing.channelOpen == null)
    }

    @Test
    fun templateDeclaresThinking_requiresTemplateTokens() {
        assertFalse(ModelNameHeuristics.templateDeclaresThinking(""))
        assertFalse(ModelNameHeuristics.templateDeclaresThinking("user: {{ content }}"))
        assertTrue(ModelNameHeuristics.templateDeclaresThinking("{% if enable_thinking %}<think>{% endif %}"))
        assertTrue(ModelNameHeuristics.templateDeclaresThinking("<|think|>"))
        assertFalse(ModelNameHeuristics.templateDeclaresThinking("history: </think> stripped"))
        assertTrue(ModelNameHeuristics.templateDeclaresThinking("{{ content }} /think"))
        assertTrue(ModelNameHeuristics.templateDeclaresThinking("/no_think"))
        // LFM2 非 Thinking: List of tools と </think> strip だけで Thinking 扱いにしない
        assertFalse(
            ModelNameHeuristics.templateDeclaresThinking(
                "List of tools: [{% if \"</think>\" in content %}{% endif %}]"
            )
        )
        // 常時 Thinking: add_generation_prompt 分岐に <think> がある
        val alwaysOn = "{% if add_generation_prompt %}<|im_start|>assistant\n<think>{% endif %}"
        assertTrue(ModelNameHeuristics.templateDeclaresThinking(alwaysOn))
        assertFalse(ModelNameHeuristics.templateHasSwitchableThinking(alwaysOn))
        assertTrue(ModelNameHeuristics.templateForcesThinkingOn(alwaysOn))
        // 履歴にだけ <think> があり生成分岐に無い → 常時ではない
        val historyOnly =
            "{% if message.role == 'assistant' %}<think>{% endif %}" +
                "{% if add_generation_prompt %}<|im_start|>assistant\n{% endif %}"
        assertFalse(ModelNameHeuristics.templateForcesThinkingOn(historyOnly))
    }

    @Test
    fun renderedPromptDeterminesWhetherThinkingWasPrefilled() {
        val open = "<|im_start|>assistant\n<think>\n"
        val closed = "<|im_start|>assistant\n<think>\n\n</think>\n\n"
        val noPrefill = "<|im_start|>assistant\n"

        assertTrue(ModelNameHeuristics.promptEndsWithOpenThink(open))
        assertFalse(ModelNameHeuristics.promptEndsWithOpenThink(closed))
        assertFalse(ModelNameHeuristics.promptEndsWithOpenThink(noPrefill))
        val visible = Gemma4ThinkingParser.parseStreaming(
            rawInput = "Hello",
            treatUnmarkedInputAsThinking = ModelNameHeuristics.promptEndsWithOpenThink(noPrefill),
        )
        assertEquals("Hello", visible.answer)
        val thinking = Gemma4ThinkingParser.parseStreaming(
            rawInput = "Planning",
            treatUnmarkedInputAsThinking = ModelNameHeuristics.promptEndsWithOpenThink(open),
        )
        assertEquals("Planning", thinking.thinking)
        assertEquals("", thinking.answer)
    }

    @Test
    fun resolveThinkingPromptStyle_prefers_template_over_model_name() {
        val qwenNamed = "Qwen3-8B-Q4_K_M.gguf"
        val gemmaTemplate = "{% if enable_thinking %}<|think|>{% endif %}<|channel>thought\n<channel|>"
        val style = ModelNameHeuristics.resolveThinkingPromptStyle(
            modelPathOrName = qwenNamed,
            chatTemplate = gemmaTemplate,
        )
        assertEquals(ThinkingPromptStyle.GEMMA4_CHANNEL, style)
    }

    @Test
    fun resolveToolCallFormat_prefers_template_over_model_name() {
        val format = ModelNameHeuristics.resolveToolCallFormat(
            modelPathOrName = "gemma-4-4b.gguf",
            chatTemplate = "<tool_call>{\"name\":\"x\"}</tool_call>",
        )
        assertEquals(ToolCallFormat.GENERIC, format)
        assertFalse(format == ToolCallFormat.GEMMA4)
    }
}
