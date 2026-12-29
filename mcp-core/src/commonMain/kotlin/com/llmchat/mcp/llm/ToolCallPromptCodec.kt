package com.llmchat.mcp.llm

import com.llmchat.mcp.protocol.DefaultJson
import com.llmchat.mcp.protocol.ToolSchema
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Formats chat turns + MCP tool schemas into a compact instruct prompt and parses
 * `<tool_call>{...}</tool_call>` emissions (including unclosed tags emitted by
 * small quantized models) back into structured [ToolCallRequest]s.
 */
object ToolCallPromptCodec {
    private val TOOL_CALL_OPEN_REGEX = Regex("""<tool_call>\s*""", RegexOption.IGNORE_CASE)
    private val TOOL_CALL_FULL_REGEX = Regex(
        """<tool_call>\s*\{[\s\S]*?(?:</tool_call>|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val END_TOKEN_REGEX = Regex("""(<\|im_end\|>|<\|eot_id\|>|</s>|<end_of_turn>|<\|end\|>)""")

    private const val MAX_RECENT_MESSAGES = 8
    private const val MAX_CURRENT_TOOL_RESULT_CHARS = 1_800
    private const val MAX_OLD_TOOL_RESULT_CHARS = 320

    fun buildPrompt(
        messages: List<ChatMessage>,
        availableTools: List<ToolSchema>,
    ): String = buildString {
        appendLine("<|im_start|>system")
        appendLine("You are a helpful, concise local AI assistant.")
        if (availableTools.isNotEmpty()) {
            appendLine("Available MCP tools:")
            for (tool in availableTools) {
                val schemaCompact = compactSchema(tool.inputSchema)
                appendLine("- ${tool.qualifiedName}: ${tool.description} Args: $schemaCompact")
            }
            appendLine("To call a tool, reply ONLY with:")
            appendLine("""<tool_call>{"name":"<tool_name>","arguments":{...}}</tool_call>""")
            appendLine("Always close with </tool_call>. Otherwise answer directly in plain text.")
        }
        appendLine("<|im_end|>")

        // Keep the sliding window compact so small mobile n_ctx (2048) never fills up.
        val windowed = selectWindow(messages)
        val lastUserIdx = windowed.indexOfLast { it.role == ChatRole.USER }

        windowed.forEachIndexed { idx, msg ->
            when (msg.role) {
                ChatRole.SYSTEM -> {
                    appendLine("<|im_start|>system")
                    appendLine(msg.content)
                    appendLine("<|im_end|>")
                }
                ChatRole.USER -> {
                    appendLine("<|im_start|>user")
                    appendLine(msg.content)
                    appendLine("<|im_end|>")
                }
                ChatRole.ASSISTANT -> {
                    // Drop any stale malformed raw <tool_call> text from previous turns so the model doesn't imitate it.
                    if (msg.toolCalls.isEmpty() && msg.content.contains("<tool_call>", ignoreCase = true)) {
                        return@forEachIndexed
                    }
                    appendLine("<|im_start|>assistant")
                    if (msg.toolCalls.isNotEmpty()) {
                        for (tc in msg.toolCalls) {
                            appendLine("""<tool_call>{"name":"${tc.name}","arguments":${tc.arguments}}</tool_call>""")
                        }
                    } else {
                        appendLine(msg.content)
                    }
                    appendLine("<|im_end|>")
                }
                ChatRole.TOOL -> {
                    val isCurrentTurn = idx > lastUserIdx
                    val limit = if (isCurrentTurn) MAX_CURRENT_TOOL_RESULT_CHARS else MAX_OLD_TOOL_RESULT_CHARS
                    val compacted = compactToolPayload(msg.content, maxChars = limit)
                    appendLine("<|im_start|>user")
                    appendLine("Tool result (${msg.toolName ?: "tool"}): $compacted")
                    if (isCurrentTurn) {
                        appendLine("Answer the user clearly using the tool result above.")
                    }
                    appendLine("<|im_end|>")
                }
            }
        }
        append("<|im_start|>assistant\n")
    }

    fun parseResponse(rawOutput: String, callIdPrefix: String = "llm-call"): LlmTurnResult {
        val cleaned = rawOutput.replace(END_TOKEN_REGEX, "").trim()
        val parsedCalls = mutableListOf<ToolCallRequest>()

        // Primary path: extract every JSON object following `<tool_call>` (closing tag optional).
        var searchFrom = 0
        var seq = 0
        while (searchFrom < cleaned.length) {
            val openMatch = TOOL_CALL_OPEN_REGEX.find(cleaned, searchFrom) ?: break
            val jsonStart = openMatch.range.last + 1
            val jsonSlice = extractBalancedJsonObject(cleaned, jsonStart)
            if (jsonSlice == null) {
                searchFrom = openMatch.range.last + 1
                continue
            }
            val parsed = parseSingleToolCall(jsonSlice.first, "$callIdPrefix-${seq + 1}")
            if (parsed != null) {
                parsedCalls += parsed
                seq += 1
            }
            searchFrom = jsonSlice.second
        }

        // Fallback: some small models drop `<tool_call>` completely and emit bare JSON `{"name":"...","arguments":{...}}`.
        if (parsedCalls.isEmpty() && cleaned.startsWith("{") && cleaned.contains("\"name\"") && cleaned.contains("\"arguments\"")) {
            extractBalancedJsonObject(cleaned, 0)?.let { (jsonText, _) ->
                parseSingleToolCall(jsonText, "$callIdPrefix-1")?.let { parsedCalls += it }
            }
        }

        if (parsedCalls.isEmpty()) {
            return LlmTurnResult.FinalText(cleaned.ifEmpty { "(empty response)" })
        }
        val thought = cleaned
            .replace(TOOL_CALL_FULL_REGEX, "")
            .trim()
            .takeIf { it.isNotEmpty() && !it.startsWith("{") }
        return LlmTurnResult.ToolCalls(calls = parsedCalls, assistantThought = thought)
    }

    private fun parseSingleToolCall(jsonText: String, id: String): ToolCallRequest? =
        runCatching {
            val obj = DefaultJson.parseToJsonElement(jsonText).jsonObject
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (name.isEmpty()) return@runCatching null
            val args = obj["arguments"] as? JsonObject ?: JsonObject(emptyMap())
            ToolCallRequest(id = id, name = name, arguments = args)
        }.getOrNull()

    private fun extractBalancedJsonObject(text: String, startOffset: Int): Pair<String, Int>? {
        val openIdx = text.indexOf('{', startOffset)
        if (openIdx == -1) return null
        var depth = 0
        var inString = false
        var escape = false
        for (i in openIdx until text.length) {
            val ch = text[i]
            if (escape) {
                escape = false
                continue
            }
            if (ch == '\\' && inString) {
                escape = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (ch == '{') depth += 1
                else if (ch == '}') {
                    depth -= 1
                    if (depth == 0) {
                        return text.substring(openIdx, i + 1) to (i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun selectWindow(messages: List<ChatMessage>): List<ChatMessage> {
        if (messages.size <= MAX_RECENT_MESSAGES) return messages
        val lastUserIdx = messages.indexOfLast { it.role == ChatRole.USER }
        val tailStart = minOf(
            messages.size - MAX_RECENT_MESSAGES,
            if (lastUserIdx >= 0) lastUserIdx else messages.size - MAX_RECENT_MESSAGES,
        ).coerceAtLeast(0)
        return messages.subList(tailStart, messages.size)
    }

    private fun compactSchema(schema: JsonObject): String {
        val props = schema["properties"] as? JsonObject ?: return "{}"
        if (props.isEmpty()) return "{}"
        val required = schema["required"]?.jsonArray
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?.toSet()
            ?: emptySet()
        val fields = props.entries.joinToString(", ") { (key, value) ->
            val propObj = value as? JsonObject
            val type = propObj?.get("type")?.jsonPrimitive?.contentOrNull ?: "any"
            val mark = if (key in required) "*" else ""
            "$key$mark:$type"
        }
        return "{$fields}"
    }

    private fun compactToolPayload(raw: String, maxChars: Int): String {
        val trimmed = raw.trim()
        if (trimmed.length <= maxChars) return trimmed
        // For DuckDuckGo search JSON, keep top 3 concise results when compacting.
        runCatching {
            val obj = DefaultJson.parseToJsonElement(trimmed).jsonObject
            val results = obj["results"]?.jsonArray
            if (results != null && results.isNotEmpty()) {
                val lines = results.take(3).mapIndexed { idx, elem ->
                    val r = elem.jsonObject
                    val title = r["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val snippet = r["snippet"]?.jsonPrimitive?.contentOrNull.orEmpty().take(180)
                    val url = r["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    "${idx + 1}. $title — $snippet ($url)"
                }
                val joined = lines.joinToString("\n")
                return if (joined.length <= maxChars) joined else joined.take(maxChars) + "…"
            }
        }
        return trimmed.take(maxChars) + "…"
    }
}
