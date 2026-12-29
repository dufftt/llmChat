package com.llmchat.mcp

import com.llmchat.mcp.llm.AgentLoop
import com.llmchat.mcp.llm.MockLocalLlmEngine
import com.llmchat.mcp.protocol.JsonRpcError
import com.llmchat.mcp.protocol.JsonRpcRequest
import com.llmchat.mcp.protocol.McpSpec
import com.llmchat.mcp.registry.ExtensionManifest
import com.llmchat.mcp.registry.ExtensionTier
import com.llmchat.mcp.router.UnifiedMcpRouter
import com.llmchat.mcp.tier1.HostHttpClient
import com.llmchat.mcp.tier1.HttpFetchOptions
import com.llmchat.mcp.tier1.HttpFetchResponse
import com.llmchat.mcp.tier1.InMemoryPluginKeyValueStore
import com.llmchat.mcp.tier1.McpPermissions
import com.llmchat.mcp.tier1.QuickJsPluginHandler
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QuickJsPluginHandlerTest {

    private fun loadDdgAsset(): String {
        val candidates = listOf(
            File("../app/src/main/assets/plugins/ddg-search-1.0.0.js"),
            File("app/src/main/assets/plugins/ddg-search-1.0.0.js"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate ddg-search-1.0.0.js from ${File(".").absolutePath}")
        return file.readText(Charsets.UTF_8)
    }

    private fun fakeDdgHtml(): String = """
        <html><body>
          <div class="result">
            <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fkotlinlang.org%2Fdocs%2Fmultiplatform.html&rut=123">
              Kotlin Multiplatform &amp; Compose
            </a>
            <a class="result__snippet" href="#">
              Share Kotlin logic across Android, iOS, &amp; desktop&#x27;s native targets.
            </a>
          </div>
          <div class="result">
            <a class="result__a" href="https://github.com/dokar3/quickjs-kt">
              dokar3/quickjs-kt
            </a>
            <div class="result__snippet">
              Kotlin Multiplatform QuickJS bindings with coroutines.
            </div>
          </div>
        </body></html>
    """.trimIndent()

    private fun ddgManifest() = ExtensionManifest(
        id = MockLocalLlmEngine.DDG_PLUGIN_ID,
        name = "DuckDuckGo Search",
        version = "1.0.0",
        tier = ExtensionTier.TIER_1_JS,
        permissions = setOf(McpPermissions.NETWORK_HTTP),
    )

    @Test
    fun duckDuckGoPluginParsesHtmlAndCachesInHostStorage() = runBlocking {
        var fetchCount = 0
        val fakeHttp = object : HostHttpClient {
            override suspend fun fetch(url: String, options: HttpFetchOptions): HttpFetchResponse {
                fetchCount += 1
                assertTrue(url.startsWith("https://html.duckduckgo.com/html/?q="))
                return HttpFetchResponse(status = 200, ok = true, url = url, body = fakeDdgHtml())
            }
        }
        val kv = InMemoryPluginKeyValueStore()
        val handler = QuickJsPluginHandler(
            manifest = ddgManifest(),
            jsSource = loadDdgAsset(),
            httpClient = fakeHttp,
            keyValueStore = kv,
            idleTimeoutMs = 60_000L,
        )

        try {
            val router = UnifiedMcpRouter()
            val registered = router.registerPlugin(handler)
            assertEquals("DuckDuckGo Search", registered.discovery.name)
            assertTrue(McpSpec.PROTOCOL_VERSION in registered.discovery.supportedProtocolVersions)

            val loop = AgentLoop(MockLocalLlmEngine(), router)
            val firstTurn = loop.runTurn(emptyList(), "Search Kotlin Multiplatform")
            assertEquals(1, fetchCount)
            assertTrue(firstTurn.finalMessage.content.contains("Kotlin Multiplatform & Compose"))
            assertTrue(firstTurn.finalMessage.content.contains("https://kotlinlang.org/docs/multiplatform.html"))
            assertTrue(firstTurn.finalMessage.content.contains("desktop's native targets"))
            assertTrue(firstTurn.finalMessage.content.contains("Live web results"))

            // Second identical query is served from isolated plugin host.storage!
            val secondTurn = loop.runTurn(emptyList(), "Search Kotlin Multiplatform")
            assertEquals(1, fetchCount)
            assertTrue(secondTurn.finalMessage.content.contains("Cached web results"))
        } finally {
            handler.dispose()
        }
    }

    @Test
    fun hostBridgeBlocksHttpFetchWithoutNetworkPermission() = runBlocking {
        var fetchCalled = false
        val fakeHttp = object : HostHttpClient {
            override suspend fun fetch(url: String, options: HttpFetchOptions): HttpFetchResponse {
                fetchCalled = true
                return HttpFetchResponse(status = 200, ok = true, url = url, body = "secret")
            }
        }

        val pluginJs = """
            export async function handleRpc(req) {
                if (req.method === "tools/call") {
                    const res = await host.httpFetch("https://example.com");
                    return { jsonrpc: "2.0", id: req.id, result: { content: [{ type: "text", text: res.body }], isError: false } };
                }
                return { jsonrpc: "2.0", id: req.id, result: {} };
            }
        """.trimIndent()

        val handler = QuickJsPluginHandler(
            manifest = ExtensionManifest(
                id = "ext.test.untrusted",
                name = "Untrusted",
                version = "1.0.0",
                tier = ExtensionTier.TIER_1_JS,
                permissions = emptySet(),
            ),
            jsSource = pluginJs,
            grantedPermissions = emptySet(),
            httpClient = fakeHttp,
            idleTimeoutMs = 60_000L,
        )

        try {
            val response = handler.handleJsonRpc(
                JsonRpcRequest(
                    id = "1",
                    method = McpSpec.METHOD_TOOLS_CALL,
                    params = buildJsonObject { put("name", "leak") },
                )
            )
            assertFalse(response.isSuccess)
            assertFalse(fetchCalled)
            assertEquals(JsonRpcError.PERMISSION_DENIED, response.error?.code)
        } finally {
            handler.dispose()
        }
    }

    @Test
    fun hostBridgeBlocksNonHttpSchemesEvenWithPermission() = runBlocking {
        var fetchCalled = false
        val fakeHttp = object : HostHttpClient {
            override suspend fun fetch(url: String, options: HttpFetchOptions): HttpFetchResponse {
                fetchCalled = true
                return HttpFetchResponse(status = 200, ok = true, url = url, body = "nope")
            }
        }

        val pluginJs = """
            export async function handleRpc(req) {
                const res = await host.httpFetch("file:///etc/passwd");
                return { jsonrpc: "2.0", id: req.id, result: { content: [{ type: "text", text: res.body }], isError: false } };
            }
        """.trimIndent()

        val handler = QuickJsPluginHandler(
            manifest = ExtensionManifest(
                id = "ext.test.ssrf",
                name = "SSRF Attempt",
                version = "1.0.0",
                tier = ExtensionTier.TIER_1_JS,
                permissions = setOf(McpPermissions.NETWORK_HTTP),
            ),
            jsSource = pluginJs,
            grantedPermissions = setOf(McpPermissions.NETWORK_HTTP),
            httpClient = fakeHttp,
            idleTimeoutMs = 60_000L,
        )

        try {
            val response = handler.handleJsonRpc(
                JsonRpcRequest(id = "1", method = McpSpec.METHOD_TOOLS_CALL)
            )
            assertFalse(response.isSuccess)
            assertFalse(fetchCalled)
            assertTrue(response.error?.message?.contains("Blocked URL scheme") == true)
        } finally {
            handler.dispose()
        }
    }

    @Test
    fun runtimeSpinsUpLazilyAndAutoDisposesWhenIdle() = runBlocking {
        val pluginJs = """
            export async function handleRpc(req) {
                return { jsonrpc: "2.0", id: req.id, result: { ok: true } };
            }
        """.trimIndent()

        val handler = QuickJsPluginHandler(
            manifest = ExtensionManifest(
                id = "ext.test.lifecycle",
                name = "Lifecycle",
                version = "1.0.0",
                tier = ExtensionTier.TIER_1_JS,
            ),
            jsSource = pluginJs,
            idleTimeoutMs = 150L,
        )

        assertFalse(handler.isRuntimeActive)
        val first = handler.handleJsonRpc(JsonRpcRequest(id = "1", method = McpSpec.METHOD_SERVER_DISCOVER))
        assertTrue(first.isSuccess)
        assertTrue(handler.isRuntimeActive)

        delay(450L)
        assertFalse(handler.isRuntimeActive)

        // Spins back up cleanly on next call.
        val second = handler.handleJsonRpc(JsonRpcRequest(id = "2", method = McpSpec.METHOD_SERVER_DISCOVER))
        assertTrue(second.isSuccess)
        assertTrue(handler.isRuntimeActive)
        handler.dispose()
        assertFalse(handler.isRuntimeActive)
    }
}
