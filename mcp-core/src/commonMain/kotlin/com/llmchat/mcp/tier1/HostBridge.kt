package com.llmchat.mcp.tier1

/**
 * Capability-gated HTTP client abstraction injected into Tier 1 QuickJS plugins.
 * Kept in `commonMain` so Android, JVM, and future iOS targets share the same contract.
 */
data class HttpFetchOptions(
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    companion object {
        const val DEFAULT_TIMEOUT_MS = 10_000L
    }
}

data class HttpFetchResponse(
    val status: Int,
    val ok: Boolean,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String,
)

interface HostHttpClient {
    suspend fun fetch(url: String, options: HttpFetchOptions = HttpFetchOptions()): HttpFetchResponse
}

/**
 * Isolated per-plugin key-value store backing `host.storage.get/set/remove`.
 */
interface PluginKeyValueStore {
    suspend fun get(pluginId: String, key: String): String?
    suspend fun set(pluginId: String, key: String, value: String)
    suspend fun remove(pluginId: String, key: String)
}

class InMemoryPluginKeyValueStore : PluginKeyValueStore {
    private val store = LinkedHashMap<String, MutableMap<String, String>>()

    override suspend fun get(pluginId: String, key: String): String? =
        store[pluginId]?.get(key)

    override suspend fun set(pluginId: String, key: String, value: String) {
        val bucket = store.getOrPut(pluginId) { LinkedHashMap() }
        bucket[key] = value
    }

    override suspend fun remove(pluginId: String, key: String) {
        store[pluginId]?.remove(key)
    }
}

object McpPermissions {
    const val NETWORK_HTTP = "network:http"
    const val STORAGE_READ = "storage:read"
    const val STORAGE_WRITE = "storage:write"
}

/**
 * Platform factory for a default HTTP client (HttpURLConnection on JVM/Android).
 */
expect fun createDefaultHttpClient(): HostHttpClient
