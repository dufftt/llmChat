package com.llmchat.mcp

import com.llmchat.mcp.llm.ChatMessage
import com.llmchat.mcp.llm.ChatRole
import com.llmchat.mcp.llm.LlmTurnResult
import com.llmchat.mcp.llm.ToolCallPromptCodec
import com.llmchat.mcp.protocol.ToolSchema
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ToolCallPromptCodecTest {

    @Test
    fun buildPromptIncludesToolSchemasAndToolResults() {
        val tools = listOf(
            ToolSchema(
                name = "web_search",
                description = "Search the web",
                pluginId = "ext.search.duckduckgo",
                inputSchema = buildJsonObject { put("type", "object") },
            )
        )
        val prompt = ToolCallPromptCodec.buildPrompt(
            messages = listOf(
                ChatMessage(role = ChatRole.USER, content = "Search Kotlin"),
                ChatMessage(
                    role = ChatRole.TOOL,
                    content = """{"results":["Kotlin 2.2"]}""",
                    toolName = "ext.search.duckduckgo/web_search",
                ),
            ),
            availableTools = tools,
        )
        assertTrue(prompt.contains("ext.search.duckduckgo/web_search"))
        assertTrue(prompt.contains("<tool_call>"))
        assertTrue(prompt.contains("Kotlin 2.2"))
        assertTrue(prompt.endsWith("<|im_start|>assistant\n"))
    }

    @Test
    fun parseResponseExtractsToolCallAndStripsStopTokens() {
        val raw = """
            <tool_call>{"name":"ext.search.duckduckgo/web_search","arguments":{"query":"Kotlin"}}</tool_call><|im_end|>
        """.trimIndent()
        val parsed = ToolCallPromptCodec.parseResponse(raw, callIdPrefix = "t")
        val toolCalls = assertIs<LlmTurnResult.ToolCalls>(parsed)
        assertEquals(1, toolCalls.calls.size)
        assertEquals("ext.search.duckduckgo/web_search", toolCalls.calls[0].name)
        assertEquals("Kotlin", toolCalls.calls[0].arguments["query"]?.jsonPrimitive?.content)
    }

    @Test
    fun parseResponseFallsBackToFinalTextWhenPlainOrMalformed() {
        val plain = ToolCallPromptCodec.parseResponse("Hello world!<|eot_id|>")
        val plainResult = assertIs<LlmTurnResult.FinalText>(plain)
        assertEquals("Hello world!", plainResult.content)

        val malformed = ToolCallPromptCodec.parseResponse("<tool_call>{not valid json}</tool_call>")
        assertIs<LlmTurnResult.FinalText>(malformed)
    }

    @Test
    fun parseResponseHandlesMissingClosingToolCallTagAndNestedArgs() {
        // Exact real output captured from logcat!
        val raw = """
            <tool_call>{"name":"ext.mock.weather/get_weather","arguments":{"city":"Tokyo","unit":"celsius"}}
        """.trimIndent()
        val parsed = ToolCallPromptCodec.parseResponse(raw, callIdPrefix = "log")
        val toolCalls = assertIs<LlmTurnResult.ToolCalls>(parsed)
        assertEquals(1, toolCalls.calls.size)
        assertEquals("ext.mock.weather/get_weather", toolCalls.calls[0].name)
        assertEquals("Tokyo", toolCalls.calls[0].arguments["city"]?.jsonPrimitive?.content)
        assertEquals("celsius", toolCalls.calls[0].arguments["unit"]?.jsonPrimitive?.content)
    }

    @Test
    fun buildPromptCompactsLongToolPayloadsAndOldMessages() {
        val hugeSnippet = "A".repeat(800)
        val searchJson = """
            {"query":"test","results":[
              {"title":"Res 1","url":"https://a.example","snippet":"$hugeSnippet"},
              {"title":"Res 2","url":"https://b.example","snippet":"$hugeSnippet"},
              {"title":"Res 3","url":"https://c.example","snippet":"$hugeSnippet"},
              {"title":"Res 4","url":"https://d.example","snippet":"$hugeSnippet"}
            ]}
        """.trimIndent()

        val history = listOf(
            ChatMessage(role = ChatRole.USER, content = "Search old"),
            ChatMessage(role = ChatRole.TOOL, content = searchJson, toolName = "ext.search.duckduckgo/web_search"),
            ChatMessage(role = ChatRole.ASSISTANT, content = "Old answer"),
            ChatMessage(role = ChatRole.ASSISTANT, content = """<tool_call>{"name":"bad","arguments":{}}"""),
            ChatMessage(role = ChatRole.USER, content = "Weather in Tokyo?"),
        )
        val prompt = ToolCallPromptCodec.buildPrompt(history, emptyList())
        assertTrue(prompt.length < 1_500, "Expected compact prompt, got ${prompt.length} chars")
        assertTrue(!prompt.contains("\"name\":\"bad\""))
        assertTrue(prompt.contains("Weather in Tokyo?"))
    }
}
