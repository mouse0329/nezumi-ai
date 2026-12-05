package com.nezumi_ai.data.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

/**
 * `GgufToolCallParser.parse` のクロスフォーマット救済に関する regression テスト。
 *
 * モデルは学習データの影響で、指定された形式と逆のツールコール形式を出すことがある
 * (Gemma 4 が汎用 `<tool_call>` を出す / Qwen 等が `<|tool_call>` を出す)。
 * 優先形式で 1 件も確定できなかった場合に限り、もう一方の形式へ fallback する仕様を検証する。
 */
class GgufToolCallParserCrossFormatTest {

    @Test
    fun toolResultsAreAddedAsStructuredMessagesAcrossRounds() {
        val firstCall = com.google.ai.edge.litertlm.ToolCall(
            name = "web_search", arguments = mapOf("query" to "Tokyo")
        )
        val secondCall = com.google.ai.edge.litertlm.ToolCall(
            name = "get_current_time", arguments = emptyMap()
        )
        val first = GgufToolCallParser.appendToolMessages(
            """[{"role":"user","content":"Search"}]""",
            "Checking.",
            listOf(
                firstCall to ToolExecutionResult(true, mapOf("text" to "line 1\nline 2")),
                secondCall to ToolExecutionResult(true, mapOf("time" to "12:00"))
            ),
            0
        )
        val messages = JSONArray(first)
        val assistant = messages.getJSONObject(1)
        val calls = assistant.getJSONArray("tool_calls")
        assertEquals("Checking.", assistant.getString("content"))
        assertEquals("Tokyo", JSONObject(calls.getJSONObject(0).getJSONObject("function")
            .getString("arguments")).getString("query"))
        assertEquals(calls.getJSONObject(0).getString("id"), messages.getJSONObject(2).getString("tool_call_id"))
        assertEquals(calls.getJSONObject(1).getString("id"), messages.getJSONObject(3).getString("tool_call_id"))
        assertEquals("line 1\nline 2", JSONObject(messages.getJSONObject(2).getString("content")).getString("text"))

        val second = JSONArray(GgufToolCallParser.appendToolMessages(
            first, "", listOf(firstCall to ToolExecutionResult(false, mapOf("error" to "unavailable"))), 2
        ))
        assertEquals(6, second.length())
        val nextId = second.getJSONObject(4).getJSONArray("tool_calls").getJSONObject(0).getString("id")
        assertEquals("000000002", nextId)
        assertEquals(nextId, second.getJSONObject(5).getString("tool_call_id"))
    }

    @Test
    fun parse_gemma4Mode_fallsBackToGenericFormat() {
        val raw = """
            調べますね。
            <tool_call>
            {"name":"web_search","arguments":{"query":"東京 天気"}}
            </tool_call>
        """.trimIndent()
        val result = GgufToolCallParser.parse(raw, isGemma4 = true)
        assertEquals(1, result.toolCalls.size)
        assertEquals("web_search", result.toolCalls[0].name)
        assertTrue(result.fellBackToAlternateFormat)
    }

    @Test
    fun parse_genericMode_fallsBackToGemma4Format() {
        val raw = "<|tool_call>call:get_current_time{}<tool_call|>"
        val result = GgufToolCallParser.parse(raw, isGemma4 = false)
        assertEquals(1, result.toolCalls.size)
        assertEquals("get_current_time", result.toolCalls[0].name)
        assertTrue(result.fellBackToAlternateFormat)
    }

    @Test
    fun parse_gemma4Mode_prefersGemma4FormatWithoutFallback() {
        val raw = "<|tool_call>call:web_search{\"query\":\"test\"}<tool_call|>"
        val result = GgufToolCallParser.parse(raw, isGemma4 = true)
        assertEquals(1, result.toolCalls.size)
        assertFalse(result.fellBackToAlternateFormat)
    }

    @Test
    fun parse_noToolCall_returnsPrimaryResultWithoutFallback() {
        val raw = "ツールを使わない普通の回答です。"
        val r1 = GgufToolCallParser.parse(raw, isGemma4 = true)
        val r2 = GgufToolCallParser.parse(raw, isGemma4 = false)
        assertTrue(r1.toolCalls.isEmpty())
        assertFalse(r1.fellBackToAlternateFormat)
        assertTrue(r2.toolCalls.isEmpty())
        assertFalse(r2.fellBackToAlternateFormat)
    }

    @Test
    fun hasToolCalls_detectsBothFormatsRegardlessOfModelFlag() {
        val gemma4Style = "<|tool_call>call:web_search{\"query\":\"a\"}<tool_call|>"
        val genericStyle = "<tool_call>{\"name\":\"web_search\",\"arguments\":{}}</tool_call>"
        assertTrue(GgufToolCallParser.hasToolCalls(gemma4Style, isGemma4 = false))
        assertTrue(GgufToolCallParser.hasToolCalls(gemma4Style, isGemma4 = true))
        assertTrue(GgufToolCallParser.hasToolCalls(genericStyle, isGemma4 = true))
        assertTrue(GgufToolCallParser.hasToolCalls(genericStyle, isGemma4 = false))
    }

    @Test
    fun parse_gemma4_keepsNarrativeBetweenMultipleToolCalls() {
        val raw = """
            天気を調べますね。
            <|tool_call>call:get_weather{"location":"Tokyo"}<tool_call|>
            続いてニュースも確認します。
            <|tool_call>call:get_news{"topic":"tech"}<tool_call|>
            以上です。
        """.trimIndent()
        val parsed = GgufToolCallParser.parse(raw, isGemma4 = true)
        assertEquals(2, parsed.toolCalls.size)
        assertEquals("get_weather", parsed.toolCalls[0].name)
        assertEquals("get_news", parsed.toolCalls[1].name)
        assertFalse(parsed.fellBackToAlternateFormat)
        assertTrue(parsed.textBeforeTools.contains("天気を調べますね"))
        assertTrue(parsed.textAfterTools.contains("続いてニュースも確認します"))
        assertTrue(parsed.textAfterTools.contains("以上です"))
    }

    @Test
    fun parse_genericMode_keepsNarrativeWhenFallingBackFromMixedLooksLikeGenericOnly() {
        val raw = """
            先に時間を見ます。
            <tool_call>
            {"name":"get_current_time","arguments":{}}
            </tool_call>
            次に電池も見ます。
            <tool_call>
            {"name":"get_battery_level","arguments":{}}
            </tool_call>
        """.trimIndent()
        val parsed = GgufToolCallParser.parse(raw, isGemma4 = false)
        assertEquals(2, parsed.toolCalls.size)
        assertTrue(parsed.textBeforeTools.contains("先に時間を見ます"))
        assertTrue(parsed.textAfterTools.contains("次に電池も見ます"))
    }

    @Test
    fun parse_genericMode_handlesMiniCpm5XmlFunctionCall() {
        val raw = """
            <think>
            ツールを呼び出す必要があります。
            </think>
            <function name="get_weather">
              <param name="location">東京</param>
              <param name="unit"><![CDATA[摂氏 & °C]]></param>
            </function>
        """.trimIndent()
        val parsed = GgufToolCallParser.parse(raw, isGemma4 = false)
        assertEquals(1, parsed.toolCalls.size)
        assertEquals("get_weather", parsed.toolCalls[0].name)
        assertEquals("東京", parsed.toolCalls[0].arguments["location"])
        assertEquals("摂氏 & °C", parsed.toolCalls[0].arguments["unit"])
        assertTrue(parsed.textBeforeTools.contains("<think>"))
        assertTrue(parsed.textAfterTools.isEmpty())
    }

    @Test
    fun hasToolCalls_detectsMiniCpm5XmlFunctionCall() {
        assertTrue(
            GgufToolCallParser.hasToolCalls(
                "<function name=\"get_weather\"><param name=\"location\">東京</param></function>"
            )
        )
    }
}
