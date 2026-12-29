package com.llmchat.mcp.llm

import com.llmchat.mcp.plugins.MockWeatherPlugin
import com.llmchat.mcp.protocol.DefaultJson
import com.llmchat.mcp.protocol.ToolSchema
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Deterministic simulated local LLM used in Week 1 to validate the end-to-end
 * tool-calling loop with [com.llmchat.mcp.router.UnifiedMcpRouter] before
 * linking native `llama.cpp`.
 */
class MockLocalLlmEngine(
    override val modelName: String = "mock-llama-local (Week 1 stub)",
) : LlmEngine {

    private var callSeq = 0

    override suspend fun generate(
        messages: List<ChatMessage>,
        availableTools: List<ToolSchema>,
    ): LlmTurnResult {
        val last = messages.lastOrNull()
            ?: return LlmTurnResult.FinalText("Hi! Ask me anything or try asking about the weather in Tokyo.")

        // Second pass: synthesize a natural answer from the returned MCP tool result.
        if (last.role == ChatRole.TOOL) {
            return LlmTurnResult.FinalText(formatToolSynthesis(last))
        }

        val userPrompt = last.content.trim()
        val ragIndexTool = availableTools.firstOrNull {
            it.name == RAG_INDEX_TOOL || it.qualifiedName == RAG_QUALIFIED_INDEX
        }
        val ragSearchTool = availableTools.firstOrNull {
            it.name == RAG_SEARCH_TOOL || it.qualifiedName == RAG_QUALIFIED_SEARCH
        }
        val ragListTool = availableTools.firstOrNull {
            it.name == RAG_LIST_TOOL || it.qualifiedName == RAG_QUALIFIED_LIST
        }
        val wikiTool = availableTools.firstOrNull {
            it.name == WIKI_TOOL_NAME || it.qualifiedName == WIKI_QUALIFIED_TOOL_NAME
        }
        val searchTool = availableTools.firstOrNull {
            it.name == WEB_SEARCH_TOOL_NAME || it.qualifiedName == DDG_QUALIFIED_TOOL_NAME
        }
        val weatherTool = availableTools.firstOrNull {
            it.name == MockWeatherPlugin.TOOL_NAME || it.qualifiedName == MockWeatherPlugin.QUALIFIED_TOOL_NAME
        }

        if (ragIndexTool != null && looksLikeRagIndex(userPrompt)) {
            val noteText = userPrompt
                .replace(Regex("^(remember|save note|index note)[:\\s]+", RegexOption.IGNORE_CASE), "")
                .trim()
            val docId = "note-${noteText.hashCode().toUInt()}"
            callSeq += 1
            return LlmTurnResult.ToolCalls(
                assistantThought = "Storing note in Tier 2 Local SQLite RAG via ${ragIndexTool.qualifiedName}.",
                calls = listOf(
                    ToolCallRequest(
                        id = "call-$callSeq",
                        name = ragIndexTool.qualifiedName,
                        arguments = buildJsonObject {
                            put("docId", docId)
                            put("title", noteText.take(40))
                            put("text", noteText)
                        },
                    )
                ),
            )
        }

        if (ragListTool != null && looksLikeRagList(userPrompt)) {
            callSeq += 1
            return LlmTurnResult.ToolCalls(
                assistantThought = "Listing documents from Tier 2 Local SQLite RAG via ${ragListTool.qualifiedName}.",
                calls = listOf(
                    ToolCallRequest(
                        id = "call-$callSeq",
                        name = ragListTool.qualifiedName,
                        arguments = buildJsonObject { },
                    )
                ),
            )
        }

        if (ragSearchTool != null && looksLikeRagSearch(userPrompt)) {
            val query = userPrompt
                .replace(Regex("^(rag|search notes|ask notes|recall)[:\\s]+", RegexOption.IGNORE_CASE), "")
                .trim()
            callSeq += 1
            return LlmTurnResult.ToolCalls(
                assistantThought = "Searching Tier 2 Local SQLite RAG via ${ragSearchTool.qualifiedName}.",
                calls = listOf(
                    ToolCallRequest(
                        id = "call-$callSeq",
                        name = ragSearchTool.qualifiedName,
                        arguments = buildJsonObject {
                            put("query", query)
                            put("topK", 4)
                        },
                    )
                ),
            )
        }

        if (wikiTool != null && looksLikeWikiQuery(userPrompt)) {
            val topic = extractWikiTopic(userPrompt)
            callSeq += 1
            return LlmTurnResult.ToolCalls(
                assistantThought = "Detected a Wikipedia lookup; invoking ${wikiTool.qualifiedName} inside QuickJS.",
                calls = listOf(
                    ToolCallRequest(
                        id = "call-$callSeq",
                        name = wikiTool.qualifiedName,
                        arguments = buildJsonObject {
                            put("topic", topic)
                        },
                    )
                ),
            )
        }

        if (searchTool != null && looksLikeSearchQuery(userPrompt)) {
            val query = extractSearchQuery(userPrompt)
            callSeq += 1
            return LlmTurnResult.ToolCalls(
                assistantThought = "Detected a web search request; invoking ${searchTool.qualifiedName} inside the QuickJS sandbox.",
                calls = listOf(
                    ToolCallRequest(
                        id = "call-$callSeq",
                        name = searchTool.qualifiedName,
                        arguments = buildJsonObject {
                            put("query", query)
                            put("maxResults", 4)
                        },
                    )
                ),
            )
        }

        if (weatherTool != null && looksLikeWeatherQuery(userPrompt)) {
            val city = extractCity(userPrompt)
            val unit = if (containsFahrenheitHint(userPrompt)) "fahrenheit" else "celsius"
            callSeq += 1
            return LlmTurnResult.ToolCalls(
                assistantThought = "Detected a weather request; invoking ${weatherTool.qualifiedName} via Unified MCP Router.",
                calls = listOf(
                    ToolCallRequest(
                        id = "call-$callSeq",
                        name = weatherTool.qualifiedName,
                        arguments = buildJsonObject {
                            put("city", city)
                            put("unit", unit)
                        },
                    )
                ),
            )
        }

        val toolSummary = if (availableTools.isEmpty()) {
            "No MCP tools are currently registered."
        } else {
            "Registered MCP tools: ${availableTools.joinToString { it.qualifiedName }}."
        }

        return LlmTurnResult.FinalText(
            "I'm running in local mock mode ($modelName).\n" +
                "You said: \"$userPrompt\"\n\n" +
                "$toolSummary\n" +
                "Try asking: \"Search Kotlin Multiplatform\" or \"What's the weather in Tokyo?\" to watch the stateless MCP 2026-07-28 tool-calling loop in action."
        )
    }

    private fun formatToolSynthesis(toolMessage: ChatMessage): String {
        val tool = toolMessage.toolName.orEmpty()
        if (tool.endsWith(RAG_INDEX_TOOL)) {
            return formatRagIndexSynthesis(toolMessage)
        }
        if (tool.endsWith(RAG_SEARCH_TOOL)) {
            return formatRagSearchSynthesis(toolMessage)
        }
        if (tool.endsWith(RAG_LIST_TOOL)) {
            return formatRagListSynthesis(toolMessage)
        }
        if (tool.endsWith(WIKI_TOOL_NAME)) {
            return formatWikiSynthesis(toolMessage)
        }
        if (tool.endsWith(WEB_SEARCH_TOOL_NAME)) {
            return formatSearchSynthesis(toolMessage)
        }
        return runCatching {
            val obj = DefaultJson.parseToJsonElement(toolMessage.content).jsonObject
            val city = obj["city"]?.jsonPrimitive?.contentOrNull ?: "that city"
            val temp = obj["displayTemp"]?.jsonPrimitive?.contentOrNull ?: "?"
            val condition = obj["condition"]?.jsonPrimitive?.contentOrNull ?: "unknown"
            val humidity = obj["humidityPercent"]?.jsonPrimitive?.contentOrNull ?: "?"
            "Weather in $city (via ${toolMessage.toolName}): $temp, $condition, humidity $humidity%."
        }.getOrElse {
            "Tool '${toolMessage.toolName}' returned: ${toolMessage.content}"
        }
    }

    private fun formatSearchSynthesis(toolMessage: ChatMessage): String {
        return runCatching {
            val obj = DefaultJson.parseToJsonElement(toolMessage.content).jsonObject
            val query = obj["query"]?.jsonPrimitive?.contentOrNull ?: "your query"
            val cached = obj["cached"]?.jsonPrimitive?.booleanOrNull ?: false
            val results = obj["results"]?.jsonArray.orEmpty()
            if (results.isEmpty()) {
                return@runCatching "No web results found for \"$query\" via ${toolMessage.toolName}."
            }
            val header = if (cached) {
                "Cached web results for \"$query\" (via ${toolMessage.toolName}):"
            } else {
                "Live web results for \"$query\" (via ${toolMessage.toolName}):"
            }
            val lines = results.mapIndexed { idx, elem ->
                val item = elem.jsonObject
                val title = item["title"]?.jsonPrimitive?.contentOrNull ?: "Untitled"
                val url = item["url"]?.jsonPrimitive?.contentOrNull ?: ""
                val snippet = item["snippet"]?.jsonPrimitive?.contentOrNull.orEmpty()
                buildString {
                    append("${idx + 1}. $title")
                    if (snippet.isNotBlank()) append("\n   $snippet")
                    if (url.isNotBlank()) append("\n   $url")
                }
            }
            header + "\n\n" + lines.joinToString("\n\n")
        }.getOrElse {
            "Search tool '${toolMessage.toolName}' returned: ${toolMessage.content}"
        }
    }

    private fun formatRagIndexSynthesis(toolMessage: ChatMessage): String = runCatching {
        val obj = DefaultJson.parseToJsonElement(toolMessage.content).jsonObject
        val docId = obj["docId"]?.jsonPrimitive?.contentOrNull ?: "note"
        val chunks = obj["chunksIndexed"]?.jsonPrimitive?.contentOrNull ?: "0"
        "Indexed '$docId' ($chunks chunk(s)) into Local SQLite RAG via ${toolMessage.toolName}."
    }.getOrElse { "RAG index returned: ${toolMessage.content}" }

    private fun formatRagSearchSynthesis(toolMessage: ChatMessage): String = runCatching {
        val obj = DefaultJson.parseToJsonElement(toolMessage.content).jsonObject
        val query = obj["query"]?.jsonPrimitive?.contentOrNull ?: ""
        val hits = obj["hits"]?.jsonArray.orEmpty()
        if (hits.isEmpty()) {
            return@runCatching "No matching notes found for \"$query\" in Local SQLite RAG."
        }
        val lines = hits.mapIndexed { idx, elem ->
            val h = elem.jsonObject
            val title = h["title"]?.jsonPrimitive?.contentOrNull ?: "Note"
            val score = h["score"]?.jsonPrimitive?.contentOrNull ?: "0"
            val text = h["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
            "${idx + 1}. $title (score $score)\n   $text"
        }
        "RAG matches for \"$query\" (via ${toolMessage.toolName}):\n\n" + lines.joinToString("\n\n")
    }.getOrElse { "RAG search returned: ${toolMessage.content}" }

    private fun formatRagListSynthesis(toolMessage: ChatMessage): String = runCatching {
        val obj = DefaultJson.parseToJsonElement(toolMessage.content).jsonObject
        val docs = obj["documents"]?.jsonArray.orEmpty()
        if (docs.isEmpty()) return@runCatching "No documents indexed in Local SQLite RAG yet."
        val lines = docs.map { elem ->
            val d = elem.jsonObject
            "• ${d["title"]?.jsonPrimitive?.contentOrNull} (${d["chunkCount"]?.jsonPrimitive?.contentOrNull} chunks)"
        }
        "Indexed RAG documents:\n" + lines.joinToString("\n")
    }.getOrElse { "RAG list returned: ${toolMessage.content}" }

    private fun looksLikeRagIndex(prompt: String): Boolean {
        val lower = prompt.lowercase()
        return lower.startsWith("remember ") || lower.startsWith("save note ") || lower.startsWith("index note ")
    }

    private fun looksLikeRagSearch(prompt: String): Boolean {
        val lower = prompt.lowercase()
        return lower.startsWith("rag ") || lower.startsWith("search notes ") || lower.startsWith("ask notes ") || lower.startsWith("recall ")
    }

    private fun looksLikeRagList(prompt: String): Boolean {
        val lower = prompt.lowercase()
        return lower == "list notes" || lower == "list docs" || lower == "list rag"
    }

    private fun formatWikiSynthesis(toolMessage: ChatMessage): String {
        return runCatching {
            val obj = DefaultJson.parseToJsonElement(toolMessage.content).jsonObject
            val title = obj["title"]?.jsonPrimitive?.contentOrNull ?: "Topic"
            val extract = obj["extract"]?.jsonPrimitive?.contentOrNull ?: ""
            val url = obj["url"]?.jsonPrimitive?.contentOrNull ?: ""
            val cached = obj["cached"]?.jsonPrimitive?.booleanOrNull ?: false
            val tag = if (cached) "cached" else "live"
            buildString {
                append("$title ($tag via ${toolMessage.toolName})")
                if (extract.isNotBlank()) append("\n\n$extract")
                if (url.isNotBlank()) append("\n\n$url")
            }
        }.getOrElse {
            "Wikipedia tool '${toolMessage.toolName}' returned: ${toolMessage.content}"
        }
    }

    private fun looksLikeWikiQuery(prompt: String): Boolean {
        val lower = prompt.lowercase()
        return lower.startsWith("wiki ") || lower.startsWith("wiki:") || lower.startsWith("wikipedia ")
    }

    private fun extractWikiTopic(prompt: String): String {
        return prompt
            .replace(Regex("^(wiki|wikipedia)[:\\s]+", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifEmpty { prompt.trim() }
    }

    private fun looksLikeSearchQuery(prompt: String): Boolean {
        val lower = prompt.lowercase()
        return listOf("search ", "search:", "look up ", "find info", "google ", "duckduckgo ", "latest news")
            .any { lower.contains(it) }
    }

    private fun extractSearchQuery(prompt: String): String {
        return prompt
            .replace(Regex("^(please\\s+)?(search|look up|google|duckduckgo)(\\s+for)?[:\\s]+", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifEmpty { prompt.trim() }
    }

    private fun looksLikeWeatherQuery(prompt: String): Boolean {
        val lower = prompt.lowercase()
        return listOf("weather", "temperature", "forecast", "how hot", "how cold", "rain in")
            .any { it in lower }
    }

    private fun containsFahrenheitHint(prompt: String): Boolean {
        val lower = prompt.lowercase()
        return "fahrenheit" in lower || "°f" in lower || " in f" in lower
    }

    private fun extractCity(prompt: String): String {
        val knownCities = listOf("San Francisco", "New York", "Tokyo", "London", "Bengaluru", "Paris")
        val lower = prompt.lowercase()
        knownCities.firstOrNull { it.lowercase() in lower }?.let { return it }

        val cleaned = prompt
            .replace(Regex("[?!.,]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val match = Regex("\\bin\\s+([A-Za-z][A-Za-z\\s]{1,30})", RegexOption.IGNORE_CASE)
            .find(cleaned)
        if (match != null) {
            return match.groupValues[1]
                .replace(Regex("\\b(fahrenheit|celsius|today|now|please|right now)\\b", RegexOption.IGNORE_CASE), "")
                .trim()
                .ifEmpty { "Tokyo" }
        }
        return "Tokyo"
    }

    companion object {
        const val DDG_PLUGIN_ID = "ext.search.duckduckgo"
        const val WEB_SEARCH_TOOL_NAME = "web_search"
        const val DDG_QUALIFIED_TOOL_NAME = "$DDG_PLUGIN_ID/$WEB_SEARCH_TOOL_NAME"

        const val WIKI_PLUGIN_ID = "ext.knowledge.wikipedia"
        const val WIKI_TOOL_NAME = "wiki_summary"
        const val WIKI_QUALIFIED_TOOL_NAME = "$WIKI_PLUGIN_ID/$WIKI_TOOL_NAME"

        const val RAG_PLUGIN_ID = "ext.rag.sqlite"
        const val RAG_INDEX_TOOL = "rag_index"
        const val RAG_SEARCH_TOOL = "rag_search"
        const val RAG_LIST_TOOL = "rag_list_docs"
        const val RAG_QUALIFIED_INDEX = "$RAG_PLUGIN_ID/$RAG_INDEX_TOOL"
        const val RAG_QUALIFIED_SEARCH = "$RAG_PLUGIN_ID/$RAG_SEARCH_TOOL"
        const val RAG_QUALIFIED_LIST = "$RAG_PLUGIN_ID/$RAG_LIST_TOOL"
    }
}
