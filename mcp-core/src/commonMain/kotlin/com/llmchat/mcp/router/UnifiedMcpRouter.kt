package com.llmchat.mcp.router

import com.llmchat.mcp.protocol.JsonRpcError
import com.llmchat.mcp.protocol.JsonRpcRequest
import com.llmchat.mcp.protocol.JsonRpcResponse
import com.llmchat.mcp.protocol.McpSpec
import com.llmchat.mcp.protocol.ServerDiscovery
import com.llmchat.mcp.protocol.ToolCallResult
import com.llmchat.mcp.protocol.ToolSchema
import com.llmchat.mcp.protocol.ToolsListResult
import com.llmchat.mcp.registry.ExtensionManifest
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.TimeSource

data class RegisteredPlugin(
    val manifest: ExtensionManifest,
    val discovery: ServerDiscovery,
    val grantedPermissions: Set<String>,
)

data class ToolDispatchTrace(
    val requestJson: String,
    val responseJson: String,
    val pluginId: String,
    val toolName: String,
    val durationMs: Long,
    val isError: Boolean,
)

data class RoutedToolCall(
    val result: ToolCallResult,
    val trace: ToolDispatchTrace,
)

/**
 * Single Unified MCP Tool Router that sits between the local LLM engine and
 * every plugin tier (Built-in/Mock, Tier 1 QuickJS, Tier 2 AIDL).
 *
 * Implements stateless MCP (`2026-07-28`):
 * - `server/discover` called once on registration/install
 * - `tools/list` cached according to `ttlMs` / `cacheScope`
 * - `tools/call` dispatched on demand with `_meta`, permission checks, and timeout
 */
class UnifiedMcpRouter(
    private val defaultTimeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val nowMs: () -> Long = defaultMonotonicMs(),
) {
    private val mutex = Mutex()
    private val handlers = LinkedHashMap<String, McpPluginHandler>()
    private val registered = LinkedHashMap<String, RegisteredPlugin>()
    private val schemaCache = ToolSchemaCache(nowMs)
    private var requestCounter = 0L

    /**
     * Registers a plugin, runs stateless `server/discover` once, and eagerly
     * populates the tool schema cache via `tools/list`.
     */
    suspend fun registerPlugin(
        handler: McpPluginHandler,
        grantedPermissions: Set<String> = handler.manifest.permissions,
    ): RegisteredPlugin {
        val pluginId = handler.manifest.id

        val discoverRequest = buildStatelessRequest(
            method = McpSpec.METHOD_SERVER_DISCOVER,
            params = buildJsonObject {
                put("_meta", McpSpec.buildRequestMeta())
            },
        )
        val discoverResponse = executeWithTimeout(discoverRequest, handler)
        val discovery = if (discoverResponse.isSuccess) {
            ServerDiscovery.fromJsonObject(discoverResponse.result!!)
        } else {
            val err = discoverResponse.error
            throw IllegalStateException(
                "server/discover failed for '$pluginId': [${err?.code}] ${err?.message}"
            )
        }

        val info = RegisteredPlugin(
            manifest = handler.manifest,
            discovery = discovery,
            grantedPermissions = grantedPermissions,
        )

        mutex.withLock {
            handlers[pluginId] = handler
            registered[pluginId] = info
            schemaCache.invalidate(pluginId)
        }

        // Prime cache right after discovery so the first LLM turn needs zero runtime spin-up.
        listToolsForPlugin(pluginId, forceRefresh = true)
        return info
    }

    suspend fun unregisterPlugin(pluginId: String) {
        mutex.withLock {
            handlers.remove(pluginId)
            registered.remove(pluginId)
            schemaCache.invalidate(pluginId)
        }
    }

    suspend fun listPlugins(): List<RegisteredPlugin> = mutex.withLock {
        registered.values.toList()
    }

    /**
     * Returns all active tool schemas across registered plugins, serving from
     * [ToolSchemaCache] whenever the entry is still fresh.
     */
    suspend fun listAllTools(forceRefresh: Boolean = false): List<ToolSchema> {
        val pluginIds = mutex.withLock { handlers.keys.toList() }
        val collected = mutableListOf<ToolSchema>()
        for (pluginId in pluginIds) {
            collected += listToolsForPlugin(pluginId, forceRefresh = forceRefresh)
        }
        return collected
    }

    suspend fun listToolsForPlugin(
        pluginId: String,
        forceRefresh: Boolean = false,
    ): List<ToolSchema> {
        val handler = mutex.withLock {
            if (!forceRefresh) {
                schemaCache.getValid(pluginId)?.let { return it.tools }
            }
            handlers[pluginId] ?: error("Plugin not registered: $pluginId")
        }

        val request = buildStatelessRequest(
            method = McpSpec.METHOD_TOOLS_LIST,
            params = buildJsonObject {
                put("_meta", McpSpec.buildRequestMeta())
            },
        )
        val response = executeWithTimeout(request, handler)
        if (!response.isSuccess) {
            val err = response.error
            throw IllegalStateException(
                "tools/list failed for '$pluginId': [${err?.code}] ${err?.message}"
            )
        }

        val result = ToolsListResult.fromJsonObject(response.result!!, pluginId = pluginId)
        mutex.withLock {
            schemaCache.put(pluginId, result.tools, result.cachePolicy)
        }
        return result.tools
    }

    /**
     * Calls a tool by either qualified name (`pluginId/toolName`) or unique
     * unqualified name (`toolName`). Enforces declared permissions and timeout.
     */
    suspend fun callTool(
        toolName: String,
        arguments: JsonObject,
        timeoutMs: Long = defaultTimeoutMs,
    ): RoutedToolCall {
        val startMs = nowMs()
        val (plugin, handler, toolSchema) = resolveTool(toolName)
            ?: return missingToolResult(toolName, startMs)

        // Capability-gated permission check before invoking plugin runtime.
        val missingPermissions = (toolSchema.requiredPermissions + plugin.manifest.permissions) -
            plugin.grantedPermissions
        if (missingPermissions.isNotEmpty()) {
            val req = buildToolCallRequest(toolSchema.name, arguments)
            val errResp = JsonRpcResponse.failure(
                id = req.id,
                code = JsonRpcError.PERMISSION_DENIED,
                message = "Missing required permission(s): ${missingPermissions.sorted().joinToString()}",
            )
            val result = ToolCallResult.text(errResp.error!!.message, isError = true)
            return RoutedToolCall(
                result = result,
                trace = ToolDispatchTrace(
                    requestJson = req.toJsonString(),
                    responseJson = errResp.toJsonString(),
                    pluginId = plugin.manifest.id,
                    toolName = toolSchema.name,
                    durationMs = (nowMs() - startMs).coerceAtLeast(0L),
                    isError = true,
                ),
            )
        }

        val request = buildToolCallRequest(toolSchema.name, arguments)
        val response = executeWithTimeout(request, handler, timeoutMs)
        val durationMs = (nowMs() - startMs).coerceAtLeast(0L)
        val rawResponse = response.toJsonString()

        val result = if (response.isSuccess) {
            ToolCallResult.fromJsonObject(response.result!!, rawResponseJson = rawResponse)
        } else {
            val err = response.error
            ToolCallResult(
                content = listOf(
                    com.llmchat.mcp.protocol.ToolContent(
                        text = "Error [${err?.code}]: ${err?.message}"
                    )
                ),
                isError = true,
                rawResponseJson = rawResponse,
            )
        }

        return RoutedToolCall(
            result = result,
            trace = ToolDispatchTrace(
                requestJson = request.toJsonString(),
                responseJson = rawResponse,
                pluginId = plugin.manifest.id,
                toolName = toolSchema.name,
                durationMs = durationMs,
                isError = result.isError,
            ),
        )
    }

    /**
     * Direct stateless JSON-RPC 2.0 dispatch entry point for external callers.
     */
    suspend fun dispatch(request: JsonRpcRequest): JsonRpcResponse {
        return when (request.method) {
            McpSpec.METHOD_TOOLS_LIST -> {
                val tools = listAllTools()
                JsonRpcResponse.success(
                    id = request.id,
                    result = buildJsonObject {
                        put("tools", kotlinx.serialization.json.buildJsonArray {
                            tools.forEach { tool ->
                                add(
                                    buildJsonObject {
                                        put("name", tool.qualifiedName)
                                        put("description", tool.description)
                                        put("inputSchema", tool.inputSchema)
                                    }
                                )
                            }
                        })
                    },
                )
            }
            McpSpec.METHOD_TOOLS_CALL -> {
                val name = request.params["name"]
                    ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                    ?: return JsonRpcResponse.failure(
                        request.id,
                        JsonRpcError.INVALID_PARAMS,
                        "Missing required parameter 'name'",
                    )
                val args = (request.params["arguments"] as? JsonObject) ?: JsonObject(emptyMap())
                val routed = callTool(name, args)
                JsonRpcResponse.success(request.id, routed.result.toJsonObject())
            }
            else -> JsonRpcResponse.failure(
                request.id,
                JsonRpcError.METHOD_NOT_FOUND,
                "Router does not handle method '${request.method}'",
            )
        }
    }

    suspend fun cacheSnapshot(): Map<String, CachedPluginTools> = mutex.withLock {
        schemaCache.snapshot()
    }

    private suspend fun resolveTool(
        nameOrQualified: String,
    ): Triple<RegisteredPlugin, McpPluginHandler, ToolSchema>? {
        val allTools = listAllTools()
        val matched = allTools.firstOrNull { it.qualifiedName == nameOrQualified }
            ?: allTools.firstOrNull { it.name == nameOrQualified }
            ?: return null

        return mutex.withLock {
            val plugin = registered[matched.pluginId] ?: return@withLock null
            val handler = handlers[matched.pluginId] ?: return@withLock null
            Triple(plugin, handler, matched)
        }
    }

    private suspend fun missingToolResult(toolName: String, startMs: Long): RoutedToolCall {
        val req = buildToolCallRequest(toolName, JsonObject(emptyMap()))
        val errResp = JsonRpcResponse.failure(
            id = req.id,
            code = JsonRpcError.TOOL_NOT_FOUND,
            message = "Tool not found: $toolName",
        )
        return RoutedToolCall(
            result = ToolCallResult.text(errResp.error!!.message, isError = true),
            trace = ToolDispatchTrace(
                requestJson = req.toJsonString(),
                responseJson = errResp.toJsonString(),
                pluginId = "router",
                toolName = toolName,
                durationMs = (nowMs() - startMs).coerceAtLeast(0L),
                isError = true,
            ),
        )
    }

    private suspend fun buildToolCallRequest(toolName: String, arguments: JsonObject): JsonRpcRequest =
        buildStatelessRequest(
            method = McpSpec.METHOD_TOOLS_CALL,
            params = buildJsonObject {
                put("name", toolName)
                put("arguments", arguments)
                put("_meta", McpSpec.buildRequestMeta())
            },
        )

    private suspend fun buildStatelessRequest(
        method: String,
        params: JsonObject,
    ): JsonRpcRequest {
        val nextId = mutex.withLock {
            requestCounter += 1
            "req-$requestCounter"
        }
        return JsonRpcRequest(id = nextId, method = method, params = params)
    }

    private suspend fun executeWithTimeout(
        request: JsonRpcRequest,
        handler: McpPluginHandler,
        timeoutMs: Long = defaultTimeoutMs,
    ): JsonRpcResponse {
        return try {
            withTimeout(timeoutMs) {
                handler.handleJsonRpc(request)
            }
        } catch (_: TimeoutCancellationException) {
            JsonRpcResponse.failure(
                id = request.id,
                code = JsonRpcError.TIMEOUT,
                message = "Plugin '${handler.manifest.id}' timed out after ${timeoutMs}ms",
            )
        } catch (t: Throwable) {
            JsonRpcResponse.failure(
                id = request.id,
                code = JsonRpcError.INTERNAL_ERROR,
                message = t.message ?: t::class.simpleName ?: "Plugin execution error",
            )
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 15_000L

        private fun defaultMonotonicMs(): () -> Long {
            val mark = TimeSource.Monotonic.markNow()
            return { mark.elapsedNow().inWholeMilliseconds }
        }
    }
}
