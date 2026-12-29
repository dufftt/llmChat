package com.llmchat.mcp

import com.llmchat.mcp.llm.AgentLoop
import com.llmchat.mcp.llm.ChatMessage
import com.llmchat.mcp.llm.LlmEngine
import com.llmchat.mcp.llm.LlmTurnResult
import com.llmchat.mcp.llm.MockLocalLlmEngine
import com.llmchat.mcp.llm.ToolCallRequest
import com.llmchat.mcp.plugins.MockWeatherPlugin
import com.llmchat.mcp.protocol.ToolSchema
import com.llmchat.mcp.router.UnifiedMcpRouter
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AgentLoopTest {

    @Test
    fun weatherPromptTriggersToolCallAndSynthesizesReply() = runTest {
        val router = UnifiedMcpRouter()
        router.registerPlugin(MockWeatherPlugin())
        val loop = AgentLoop(MockLocalLlmEngine(), router)

        val outcome = loop.runTurn(
            conversationHistory = emptyList(),
            userInput = "What's the weather in Tokyo?",
        )

        assertEquals(1, outcome.traces.size)
        assertEquals(MockWeatherPlugin.PLUGIN_ID, outcome.traces.first().pluginId)
        assertEquals(MockWeatherPlugin.TOOL_NAME, outcome.traces.first().toolName)
        assertTrue(outcome.finalMessage.content.contains("Tokyo"))
        assertTrue(outcome.finalMessage.content.contains("11°C"))
        assertTrue(outcome.traces.first().requestJson.contains("2026-07-28"))
    }

    @Test
    fun fahrenheitHintPassedThroughToMockWeatherTool() = runTest {
        val router = UnifiedMcpRouter()
        router.registerPlugin(MockWeatherPlugin())
        val loop = AgentLoop(MockLocalLlmEngine(), router)

        val outcome = loop.runTurn(
            conversationHistory = emptyList(),
            userInput = "Weather in Bengaluru in Fahrenheit",
        )

        assertEquals(1, outcome.traces.size)
        assertTrue(outcome.finalMessage.content.contains("°F"))
        assertTrue(outcome.finalMessage.content.contains("Bengaluru"))
    }

    @Test
    fun generalPromptReturnsDirectResponseWithoutToolCalls() = runTest {
        val router = UnifiedMcpRouter()
        router.registerPlugin(MockWeatherPlugin())
        val loop = AgentLoop(MockLocalLlmEngine(), router)

        val outcome = loop.runTurn(
            conversationHistory = emptyList(),
            userInput = "Hello there!",
        )

        assertTrue(outcome.traces.isEmpty())
        assertTrue(outcome.finalMessage.content.contains(MockWeatherPlugin.QUALIFIED_TOOL_NAME))
    }

    @Test
    fun maxIterationsStopsInfiniteToolLoop() = runTest {
        val router = UnifiedMcpRouter()
        router.registerPlugin(MockWeatherPlugin())
        val loopingEngine = object : LlmEngine {
            override val modelName = "infinite-loop-stub"
            override suspend fun generate(
                messages: List<ChatMessage>,
                availableTools: List<ToolSchema>,
            ): LlmTurnResult = LlmTurnResult.ToolCalls(
                calls = listOf(
                    ToolCallRequest(
                        id = "loop-1",
                        name = MockWeatherPlugin.QUALIFIED_TOOL_NAME,
                        arguments = buildJsonObject { put("city", "Paris") },
                    )
                )
            )
        }

        val loop = AgentLoop(loopingEngine, router, maxToolIterations = 2)
        val outcome = loop.runTurn(emptyList(), "loop forever")
        assertEquals(2, outcome.traces.size)
        assertTrue(outcome.finalMessage.content.contains("max tool-calling iterations"))
    }
}
