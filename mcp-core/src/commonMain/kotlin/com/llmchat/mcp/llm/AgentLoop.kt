package com.llmchat.mcp.llm

import com.llmchat.mcp.router.ToolDispatchTrace
import com.llmchat.mcp.router.UnifiedMcpRouter

sealed interface AgentEvent {
    data class AssistantThought(val text: String) : AgentEvent
    data class ToolCallStarted(val call: ToolCallRequest) : AgentEvent
    data class ToolCallCompleted(val call: ToolCallRequest, val trace: ToolDispatchTrace) : AgentEvent
    data class FinalResponse(val message: ChatMessage) : AgentEvent
}

data class AgentTurnOutcome(
    val finalMessage: ChatMessage,
    val updatedHistory: List<ChatMessage>,
    val traces: List<ToolDispatchTrace>,
    val events: List<AgentEvent>,
)

/**
 * Coordinates the stateless tool-calling loop between [LlmEngine] and
 * [UnifiedMcpRouter]. The LLM never invokes plugins directly.
 */
class AgentLoop(
    private val llmEngine: LlmEngine,
    private val router: UnifiedMcpRouter,
    private val maxToolIterations: Int = DEFAULT_MAX_ITERATIONS,
) {
    suspend fun runTurn(
        conversationHistory: List<ChatMessage>,
        userInput: String,
        onEvent: (AgentEvent) -> Unit = {},
    ): AgentTurnOutcome {
        val workingHistory = conversationHistory.toMutableList()
        workingHistory += ChatMessage(role = ChatRole.USER, content = userInput)

        val traces = mutableListOf<ToolDispatchTrace>()
        val events = mutableListOf<AgentEvent>()

        fun emit(event: AgentEvent) {
            events += event
            onEvent(event)
        }

        // Read schemas from cache when fresh — never spins up plugin runtimes needlessly.
        val availableTools = router.listAllTools()

        repeat(maxToolIterations) {
            when (val step = llmEngine.generate(workingHistory, availableTools)) {
                is LlmTurnResult.FinalText -> {
                    val assistantMessage = ChatMessage(role = ChatRole.ASSISTANT, content = step.content)
                    workingHistory += assistantMessage
                    emit(AgentEvent.FinalResponse(assistantMessage))
                    return AgentTurnOutcome(
                        finalMessage = assistantMessage,
                        updatedHistory = workingHistory,
                        traces = traces,
                        events = events,
                    )
                }

                is LlmTurnResult.ToolCalls -> {
                    step.assistantThought?.let { emit(AgentEvent.AssistantThought(it)) }
                    workingHistory += ChatMessage(
                        role = ChatRole.ASSISTANT,
                        content = step.assistantThought.orEmpty(),
                        toolCalls = step.calls,
                    )

                    for (call in step.calls) {
                        emit(AgentEvent.ToolCallStarted(call))
                        val routed = router.callTool(
                            toolName = call.name,
                            arguments = call.arguments,
                        )
                        traces += routed.trace
                        emit(AgentEvent.ToolCallCompleted(call, routed.trace))

                        workingHistory += ChatMessage(
                            role = ChatRole.TOOL,
                            content = routed.result.text,
                            toolCallId = call.id,
                            toolName = call.name,
                        )
                    }
                }
            }
        }

        val fallback = ChatMessage(
            role = ChatRole.ASSISTANT,
            content = "Reached max tool-calling iterations ($maxToolIterations) without a final response.",
        )
        workingHistory += fallback
        emit(AgentEvent.FinalResponse(fallback))
        return AgentTurnOutcome(
            finalMessage = fallback,
            updatedHistory = workingHistory,
            traces = traces,
            events = events,
        )
    }

    companion object {
        const val DEFAULT_MAX_ITERATIONS = 4
    }
}
