package com.llmchat.mcp

import com.llmchat.mcp.plugins.MockWeatherPlugin
import com.llmchat.mcp.protocol.CachePolicy
import com.llmchat.mcp.protocol.CacheScope
import com.llmchat.mcp.protocol.JsonRpcError
import com.llmchat.mcp.protocol.JsonRpcRequest
import com.llmchat.mcp.protocol.JsonRpcResponse
import com.llmchat.mcp.protocol.McpSpec
import com.llmchat.mcp.protocol.ServerDiscovery
import com.llmchat.mcp.protocol.ToolCallResult
import com.llmchat.mcp.protocol.ToolSchema
import com.llmchat.mcp.protocol.ToolsListResult
import com.llmchat.mcp.registry.ExtensionManifest
import com.llmchat.mcp.registry.ExtensionTier
import com.llmchat.mcp.router.McpPluginHandler
import com.llmchat.mcp.router.UnifiedMcpRouter
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class UnifiedMcpRouterTest {

    @Test
    fun discoverCalledOnceAndToolsListRespectsTtlCache() = runTest {
        var clockMs = 1_000L
        var discoverCalls = 0
        var listCalls = 0
        val handler = object : McpPluginHandler {
            override val manifest = ExtensionManifest(
                id = "ext.test.cache",
                name = "Cache Test",
                version = "1.0.0",
                tier = ExtensionTier.BUILTIN,
            )

            override suspend fun handleJsonRpc(request: JsonRpcRequest): JsonRpcResponse {
                return when (request.method) {
                    McpSpec.METHOD_SERVER_DISCOVER -> {
                        discoverCalls += 1
                        JsonRpcResponse.success(
                            request.id,
                            ServerDiscovery(
                                name = manifest.name,
                                version = manifest.version,
                                supportedProtocolVersions = listOf(McpSpec.PROTOCOL_VERSION),
                            ).toJsonObject(),
                        )
                    }
                    McpSpec.METHOD_TOOLS_LIST -> {
                        listCalls += 1
                        JsonRpcResponse.success(
                            request.id,
                            ToolsListResult(
                                tools = listOf(
                                    ToolSchema(
                                        name = "ping",
                                        description = "Ping tool",
                                        inputSchema = buildJsonObject { put("type", "object") },
                                        pluginId = manifest.id,
                                    )
                                ),
                                cachePolicy = CachePolicy(ttlMs = 5_000L, cacheScope = CacheScope.PUBLIC),
                            ).toJsonObject(),
                        )
                    }
                    else -> JsonRpcResponse.failure(request.id, JsonRpcError.METHOD_NOT_FOUND, "nope")
                }
            }
        }

        val router = UnifiedMcpRouter(nowMs = { clockMs })
        router.registerPlugin(handler)
        assertEquals(1, discoverCalls)
        assertEquals(1, listCalls)

        // Still within TTL -> served from cache.
        clockMs += 4_999L
        assertEquals(1, router.listAllTools().size)
        assertEquals(1, listCalls)

        // Past TTL -> re-queries plugin.
        clockMs += 1L
        assertEquals(1, router.listAllTools().size)
        assertEquals(2, listCalls)
        assertEquals(1, discoverCalls)
    }

    @Test
    fun cacheScopeNoneNeverCachesSchemas() = runTest {
        var listCalls = 0
        val handler = object : McpPluginHandler {
            override val manifest = ExtensionManifest(
                id = "ext.test.nocache",
                name = "No Cache",
                version = "1.0.0",
                tier = ExtensionTier.BUILTIN,
            )

            override suspend fun handleJsonRpc(request: JsonRpcRequest): JsonRpcResponse {
                return when (request.method) {
                    McpSpec.METHOD_SERVER_DISCOVER -> JsonRpcResponse.success(
                        request.id,
                        ServerDiscovery(
                            name = manifest.name,
                            version = manifest.version,
                            supportedProtocolVersions = listOf(McpSpec.PROTOCOL_VERSION),
                        ).toJsonObject(),
                    )
                    McpSpec.METHOD_TOOLS_LIST -> {
                        listCalls += 1
                        JsonRpcResponse.success(
                            request.id,
                            ToolsListResult(
                                tools = emptyList(),
                                cachePolicy = CachePolicy(ttlMs = 60_000L, cacheScope = CacheScope.NONE),
                            ).toJsonObject(),
                        )
                    }
                    else -> JsonRpcResponse.failure(request.id, JsonRpcError.METHOD_NOT_FOUND, "nope")
                }
            }
        }

        val router = UnifiedMcpRouter(nowMs = { 100L })
        router.registerPlugin(handler)
        assertEquals(1, listCalls)
        router.listAllTools()
        assertEquals(2, listCalls)
    }

    @Test
    fun toolCallIncludesStatelessMetaAndEnforcesPermissions() = runTest {
        var capturedRequest: JsonRpcRequest? = null
        var executed = false
        val handler = object : McpPluginHandler {
            override val manifest = ExtensionManifest(
                id = "ext.test.http",
                name = "HTTP Tool",
                version = "1.0.0",
                tier = ExtensionTier.TIER_1_JS,
                permissions = setOf("network:http"),
            )

            override suspend fun handleJsonRpc(request: JsonRpcRequest): JsonRpcResponse {
                return when (request.method) {
                    McpSpec.METHOD_SERVER_DISCOVER -> JsonRpcResponse.success(
                        request.id,
                        ServerDiscovery(
                            name = manifest.name,
                            version = manifest.version,
                            supportedProtocolVersions = listOf(McpSpec.PROTOCOL_VERSION),
                            requiredPermissions = setOf("network:http"),
                        ).toJsonObject(),
                    )
                    McpSpec.METHOD_TOOLS_LIST -> JsonRpcResponse.success(
                        request.id,
                        ToolsListResult(
                            tools = listOf(
                                ToolSchema(
                                    name = "fetch",
                                    description = "Fetches URL",
                                    inputSchema = buildJsonObject { put("type", "object") },
                                    pluginId = manifest.id,
                                    requiredPermissions = setOf("network:http"),
                                )
                            )
                        ).toJsonObject(),
                    )
                    McpSpec.METHOD_TOOLS_CALL -> {
                        capturedRequest = request
                        executed = true
                        JsonRpcResponse.success(request.id, ToolCallResult.text("ok").toJsonObject())
                    }
                    else -> JsonRpcResponse.failure(request.id, JsonRpcError.METHOD_NOT_FOUND, "nope")
                }
            }
        }

        val deniedRouter = UnifiedMcpRouter()
        deniedRouter.registerPlugin(handler, grantedPermissions = emptySet())
        val denied = deniedRouter.callTool("ext.test.http/fetch", buildJsonObject { })
        assertTrue(denied.result.isError)
        assertFalse(executed)
        assertTrue(denied.trace.responseJson.contains(JsonRpcError.PERMISSION_DENIED.toString()))

        val allowedRouter = UnifiedMcpRouter()
        allowedRouter.registerPlugin(handler, grantedPermissions = setOf("network:http"))
        val allowed = allowedRouter.callTool("ext.test.http/fetch", buildJsonObject { put("url", "https://example.com") })
        assertFalse(allowed.result.isError)
        assertTrue(executed)

        val meta = assertNotNull(capturedRequest?.params?.get("_meta")?.jsonObject)
        assertEquals(
            McpSpec.PROTOCOL_VERSION,
            meta[McpSpec.META_PROTOCOL_VERSION]?.jsonPrimitive?.content,
        )
        assertNotNull(meta[McpSpec.META_CLIENT_CAPABILITIES])
    }

    @Test
    fun timeoutReturnsJsonRpcTimeoutError() = runTest {
        val slowHandler = object : McpPluginHandler {
            override val manifest = ExtensionManifest(
                id = "ext.test.slow",
                name = "Slow Tool",
                version = "1.0.0",
                tier = ExtensionTier.TIER_1_JS,
            )

            override suspend fun handleJsonRpc(request: JsonRpcRequest): JsonRpcResponse {
                return when (request.method) {
                    McpSpec.METHOD_SERVER_DISCOVER -> JsonRpcResponse.success(
                        request.id,
                        ServerDiscovery(manifest.name, manifest.version, listOf(McpSpec.PROTOCOL_VERSION)).toJsonObject(),
                    )
                    McpSpec.METHOD_TOOLS_LIST -> JsonRpcResponse.success(
                        request.id,
                        ToolsListResult(
                            tools = listOf(
                                ToolSchema(
                                    name = "sleep",
                                    description = "Sleeps too long",
                                    inputSchema = buildJsonObject { put("type", "object") },
                                    pluginId = manifest.id,
                                )
                            )
                        ).toJsonObject(),
                    )
                    McpSpec.METHOD_TOOLS_CALL -> {
                        delay(5_000L)
                        JsonRpcResponse.success(request.id, ToolCallResult.text("done").toJsonObject())
                    }
                    else -> JsonRpcResponse.failure(request.id, JsonRpcError.METHOD_NOT_FOUND, "nope")
                }
            }
        }

        val router = UnifiedMcpRouter()
        router.registerPlugin(slowHandler)
        val result = router.callTool("sleep", buildJsonObject { }, timeoutMs = 50L)
        assertTrue(result.result.isError)
        assertTrue(result.trace.responseJson.contains(JsonRpcError.TIMEOUT.toString()))
    }

    @Test
    fun directJsonRpcDispatchRoutesMockWeatherTool() = runTest {
        val router = UnifiedMcpRouter()
        router.registerPlugin(MockWeatherPlugin())

        val listResponse = router.dispatch(
            JsonRpcRequest(id = "1", method = McpSpec.METHOD_TOOLS_LIST)
        )
        assertTrue(listResponse.isSuccess)
        assertTrue(listResponse.toJsonString().contains(MockWeatherPlugin.QUALIFIED_TOOL_NAME))

        val callResponse = router.dispatch(
            JsonRpcRequest(
                id = "2",
                method = McpSpec.METHOD_TOOLS_CALL,
                params = buildJsonObject {
                    put("name", MockWeatherPlugin.QUALIFIED_TOOL_NAME)
                    put("arguments", buildJsonObject {
                        put("city", "London")
                    })
                },
            )
        )
        assertTrue(callResponse.isSuccess)
        assertTrue(callResponse.toJsonString().contains("London"))
        assertTrue(callResponse.toJsonString().contains("8°C"))
    }
}
