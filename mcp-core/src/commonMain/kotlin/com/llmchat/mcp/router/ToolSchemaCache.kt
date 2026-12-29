package com.llmchat.mcp.router

import com.llmchat.mcp.protocol.CachePolicy
import com.llmchat.mcp.protocol.CacheScope
import com.llmchat.mcp.protocol.ToolSchema

data class CachedPluginTools(
    val pluginId: String,
    val tools: List<ToolSchema>,
    val cachePolicy: CachePolicy,
    val cachedAtMs: Long,
) {
    fun isExpired(nowMs: Long): Boolean {
        if (cachePolicy.cacheScope == CacheScope.NONE || cachePolicy.ttlMs <= 0L) return true
        return (nowMs - cachedAtMs) >= cachePolicy.ttlMs
    }
}

/**
 * Lightweight schema cache honoring MCP `ttlMs` and `cacheScope` metadata so
 * system prompts can be built without spinning up Tier 1 QuickJS runtimes or
 * binding Tier 2 AIDL services on every turn.
 *
 * Backed by memory in Week 1; will be persisted via Room/SQLite in Week 3.
 */
class ToolSchemaCache(
    private val nowMs: () -> Long,
) {
    private val entries = LinkedHashMap<String, CachedPluginTools>()

    fun getValid(pluginId: String): CachedPluginTools? {
        val cached = entries[pluginId] ?: return null
        if (cached.isExpired(nowMs())) {
            entries.remove(pluginId)
            return null
        }
        return cached
    }

    fun put(pluginId: String, tools: List<ToolSchema>, cachePolicy: CachePolicy) {
        if (cachePolicy.cacheScope == CacheScope.NONE || cachePolicy.ttlMs <= 0L) {
            entries.remove(pluginId)
            return
        }
        entries[pluginId] = CachedPluginTools(
            pluginId = pluginId,
            tools = tools,
            cachePolicy = cachePolicy,
            cachedAtMs = nowMs(),
        )
    }

    fun invalidate(pluginId: String) {
        entries.remove(pluginId)
    }

    fun clear() {
        entries.clear()
    }

    fun snapshot(): Map<String, CachedPluginTools> {
        val now = nowMs()
        return entries.filterValues { !it.isExpired(now) }.toMap()
    }
}
