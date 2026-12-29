package com.llmchat.mcp.router

import com.llmchat.mcp.protocol.JsonRpcRequest
import com.llmchat.mcp.protocol.JsonRpcResponse
import com.llmchat.mcp.registry.ExtensionManifest

/**
 * Uniform runtime contract implemented by every plugin tier:
 * - Week 1: In-process mock/built-in plugins
 * - Week 2: Tier 1 QuickJS sandbox wrapper (`quickjs-kt`)
 * - Week 4: Tier 2 Android AIDL bound-service client
 *
 * All calls are stateless JSON-RPC 2.0 requests matching MCP `2026-07-28`.
 */
interface McpPluginHandler {
    val manifest: ExtensionManifest

    suspend fun handleJsonRpc(request: JsonRpcRequest): JsonRpcResponse
}
