package com.nezumi_ai.data.inference.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudThinkingEffortTest {

    @Test
    fun litertAndLmStudioHaveNoEffortLevels() {
        assertTrue(CloudThinkingEffort.levelsFor(CloudApiKeyStore.Provider.LM_STUDIO).isEmpty())
        assertTrue(CloudThinkingEffort.levelsForModel("/sdcard/model.litertlm").isEmpty())
        assertTrue(CloudThinkingEffort.levelsForModel("Gemma4-2B").isEmpty())
    }

    @Test
    fun eachCloudServiceExposesOnlyLevelsTheModelAccepts() {
        // 仕様未取得の Ollama には low/medium/high を出さない (送ると無視される)。
        assertTrue(CloudThinkingEffort.levelsForModel("cloud:ollama-local:qwen3").isEmpty())
        assertFalse(CloudThinkingEffort.controlForModel("cloud:ollama-local:qwen3").showToggle)
        assertEquals(
            listOf("low", "medium", "high"),
            CloudThinkingEffort.levelsForModel("cloud:ollama-local:gpt-oss:20b")
        )
        assertFalse(CloudThinkingEffort.controlForModel("cloud:ollama-local:gpt-oss:20b").canDisable)
        assertEquals(
            listOf("low", "medium", "high"),
            CloudThinkingEffort.levelsForModel("cloud:gemini:gemini-2.5-flash")
        )
        assertTrue(CloudThinkingEffort.controlForModel("cloud:gemini:gemini-2.5-flash").canDisable)
        assertFalse(CloudThinkingEffort.controlForModel("cloud:gemini:gemini-2.5-pro").canDisable)
        assertEquals(
            listOf("minimal", "low", "medium", "high"),
            CloudThinkingEffort.levelsForModel("cloud:gemini:gemini-3-flash")
        )
        assertEquals(
            listOf("low", "high"),
            CloudThinkingEffort.levelsForModel("cloud:gemini:gemini-3-pro")
        )
        assertFalse(CloudThinkingEffort.controlForModel("cloud:gemini:gemini-2.0-flash").showToggle)
        assertEquals(
            listOf("minimal", "low", "medium", "high"),
            CloudThinkingEffort.levelsForModel("cloud:openai:gpt-5")
        )
        assertFalse(CloudThinkingEffort.controlForModel("cloud:openai:gpt-5").canDisable)
        assertFalse(CloudThinkingEffort.controlForModel("cloud:openai:gpt-4o").showToggle)
        // Sonnet 4.5 は budget。Opus 4.5 は effort に max が無い。Haiku 3.5 は非対応。
        assertEquals(
            listOf("low", "medium", "high"),
            CloudThinkingEffort.levelsForModel("cloud:claude:claude-sonnet-4-5")
        )
        assertEquals(
            listOf("low", "medium", "high"),
            CloudThinkingEffort.levelsForModel("cloud:claude:claude-opus-4-5")
        )
        assertEquals(
            listOf("low", "medium", "high", "max"),
            CloudThinkingEffort.levelsForModel("cloud:claude:claude-opus-4-6")
        )
        assertFalse(CloudThinkingEffort.controlForModel("cloud:claude:claude-3-5-haiku-latest").showToggle)
        assertTrue(CloudThinkingEffort.levelsForModel("cloud:lmstudio:qwen3").isEmpty())
        assertFalse(CloudThinkingEffort.controlForModel("cloud:lmstudio:qwen3").showToggle)
    }

    @Test
    fun ollamaThinkValue_usesShowSpecNotGenericLevels() {
        val qwen = CloudThinkingEffort.OllamaThinkingSpec(listOf("true", "false"))
        assertEquals(false, CloudThinkingEffort.ollamaThinkValue(false, "high", qwen, "qwen3"))
        assertEquals(true, CloudThinkingEffort.ollamaThinkValue(true, "high", qwen, "qwen3"))
        val levels = CloudThinkingEffort.OllamaThinkingSpec(listOf("false", "low", "medium", "xhigh"), "medium")
        assertEquals(false, CloudThinkingEffort.ollamaThinkValue(false, "high", levels, "qwen3.8"))
        assertEquals("xhigh", CloudThinkingEffort.ollamaThinkValue(true, "xhigh", levels, "qwen3.8"))
        assertEquals("low", CloudThinkingEffort.ollamaThinkValue(true, "high", levels, "qwen3.8"))
        assertEquals(null, CloudThinkingEffort.ollamaThinkValue(true, "high", null, "qwen3"))
        assertEquals("high", CloudThinkingEffort.ollamaThinkValue(true, "high", null, "gpt-oss"))
    }

    @Test
    fun providerGates_doNotAttachUnsupportedParams() {
        assertFalse(CloudThinkingEffort.geminiSupportsThinkingLevel("gemini-2.0-flash"))
        assertFalse(CloudThinkingEffort.geminiSupportsThinkingLevel("gemini-2.5-flash"))
        assertTrue(CloudThinkingEffort.geminiSupportsThinkingLevel("gemini-3-flash"))
        assertFalse(CloudThinkingEffort.openaiSupportsReasoningEffort("gpt-4o"))
        assertTrue(CloudThinkingEffort.openaiSupportsReasoningEffort("gpt-5"))
        assertFalse(CloudThinkingEffort.openaiSupportsReasoningEffort("gpt-5-chat-latest"))
        assertFalse(CloudThinkingEffort.openaiSupportsReasoningEffort("gpt-image-1"))
        assertFalse(CloudThinkingEffort.claudeSupportsEffort("claude-3-5-haiku-latest"))
        assertFalse(CloudThinkingEffort.claudeSupportsEffort("claude-sonnet-4-5"))
        assertTrue(CloudThinkingEffort.claudeSupportsEffort("claude-opus-4-5"))
        assertTrue(CloudThinkingEffort.claudeSupportsEffort("claude-opus-4-6"))
        assertEquals(1023, CloudThinkingEffort.claudeBudgetTokens("high", 1024))
        assertEquals(0, CloudThinkingEffort.geminiBudgetTokens("gemini-2.5-flash", false, "high"))
        assertEquals(1024, CloudThinkingEffort.geminiBudgetTokens("gemini-2.5-pro", false, "low"))
    }

    @Test
    fun openaiEffortStagesMatchTheModelAndHideUnsupported() {
        assertEquals(
            listOf("low", "medium", "high"),
            CloudThinkingEffort.levelsForModel("cloud:openai:gpt-5.1")
        )
        assertTrue(CloudThinkingEffort.controlForModel("cloud:openai:gpt-5.1").canDisable)
        assertEquals(
            listOf("low", "medium", "high", "xhigh"),
            CloudThinkingEffort.levelsForModel("cloud:openai:gpt-5.2")
        )
        assertEquals(
            listOf("low", "medium", "high", "xhigh"),
            CloudThinkingEffort.levelsForModel("cloud:openai:gpt-5.4")
        )
        assertEquals(
            listOf("medium", "high", "xhigh"),
            CloudThinkingEffort.levelsForModel("cloud:openai:gpt-5.4-pro")
        )
        assertEquals(listOf("high"), CloudThinkingEffort.levelsForModel("cloud:openai:gpt-5-pro"))
        assertEquals(
            listOf("low", "medium", "high", "xhigh", "max"),
            CloudThinkingEffort.levelsForModel("cloud:openai:gpt-6-luna")
        )
        assertTrue(CloudThinkingEffort.controlForModel("cloud:openai:gpt-6-luna").canDisable)
        assertEquals(
            listOf("low", "medium", "high", "xhigh", "max"),
            CloudThinkingEffort.levelsForModel("cloud:openai:gpt-6-astra")
        )
        assertFalse(CloudThinkingEffort.controlForModel("cloud:openai:gpt-6-astra").canDisable)
        assertFalse(CloudThinkingEffort.controlForModel("cloud:openai:gpt-6.1-sol").canDisable)
        assertFalse(CloudThinkingEffort.controlForModel("cloud:openai:gpt-6.2-sol").canDisable)
        assertTrue(CloudThinkingEffort.controlForModel("cloud:openai:gpt-6.1-terra").canDisable)
        assertFalse(CloudThinkingEffort.controlForModel("cloud:openai:gpt-5-chat-latest").showToggle)
        assertTrue(CloudThinkingEffort.levelsForModel("cloud:openai:gpt-5-chat-latest").isEmpty())
        assertFalse(CloudThinkingEffort.controlForModel("cloud:openai:gpt-5.5-cyber").showToggle)
        assertFalse(CloudThinkingEffort.openaiSupportsReasoningEffort("o1-preview"))
        assertTrue(CloudThinkingEffort.openaiSupportsReasoningEffort("o3-mini"))
        assertFalse(CloudThinkingEffort.controlForModel("cloud:openai:o3-mini").canDisable)
        assertEquals("none", CloudThinkingEffort.openaiRequestEffort("gpt-6-luna", false, "high"))
        assertEquals("high", CloudThinkingEffort.openaiRequestEffort("gpt-6-luna", true, "high"))
        assertEquals("xhigh", CloudThinkingEffort.openaiRequestEffort("gpt-6-luna", true, "xhigh"))
        assertEquals("max", CloudThinkingEffort.openaiRequestEffort("gpt-6-luna", true, "max"))
        assertEquals("low", CloudThinkingEffort.openaiRequestEffort("gpt-6-astra", false, "none"))
        assertEquals("minimal", CloudThinkingEffort.openaiRequestEffort("gpt-5", true, "minimal"))
        assertEquals(null, CloudThinkingEffort.openaiRequestEffort("gpt-5-chat-latest", true, "high"))
        assertEquals(null, CloudThinkingEffort.openaiRequestEffort("gpt-4o", true, "high"))
        assertTrue(CloudThinkingEffort.openaiAllowsSamplingParams("gpt-6-luna", false, "high"))
        assertFalse(CloudThinkingEffort.openaiAllowsSamplingParams("gpt-6-luna", true, "high"))
        assertFalse(CloudThinkingEffort.openaiAllowsSamplingParams("gpt-6-astra", false, "low"))
        assertTrue(CloudThinkingEffort.openaiAllowsSamplingParams("gpt-4o", true, "high"))
        assertTrue(CloudThinkingEffort.openaiUsesMaxCompletionTokens("gpt-5-chat-latest"))
        assertTrue(CloudThinkingEffort.openaiUsesMaxCompletionTokens("gpt-6-luna"))
        assertFalse(CloudThinkingEffort.openaiUsesMaxCompletionTokens("gpt-4o"))
        assertFalse(CloudThinkingEffort.openaiUsesMaxCompletionTokens("qwen3"))
        assertFalse(CloudThinkingEffort.controlForModel("cloud:gemini:gemini-2.5-flash-image").showToggle)
        assertFalse(
            CloudThinkingEffort.controlForModel("cloud:gemini:gemini-2.5-flash-native-audio").showToggle
        )
    }
}
