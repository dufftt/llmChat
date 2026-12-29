package com.llmchat.mcp.llm

import com.llmchat.mcp.protocol.ToolSchema
import kotlinx.serialization.json.JsonObject

enum class ChatRole {
    SYSTEM,
    USER,
    ASSISTANT,
    TOOL,
}

data class ToolCallRequest(
    val id: String,
    val name: String,
    val arguments: JsonObject,
)

data class ChatMessage(
    val role: ChatRole,
    val content: String,
    val toolCalls: List<ToolCallRequest> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
)

sealed interface LlmTurnResult {
    data class FinalText(val content: String) : LlmTurnResult
    data class ToolCalls(
        val calls: List<ToolCallRequest>,
        val assistantThought: String? = null,
    ) : LlmTurnResult
}

/**
 * Abstraction for the local multimodal inference engine.
 * - Week 1: [MockLocalLlmEngine]
 * - Later: native `llama.cpp`, `whisper.cpp`, and `stable-diffusion.cpp` bindings
 */
interface LlmEngine {
    val modelName: String

    suspend fun generate(
        messages: List<ChatMessage>,
        availableTools: List<ToolSchema>,
    ): LlmTurnResult
}
