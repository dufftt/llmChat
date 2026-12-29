package com.llmchat.ext.rag

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.llmchat.mcp.IMcpExtension
import com.llmchat.mcp.protocol.JsonRpcError
import com.llmchat.mcp.protocol.JsonRpcRequest
import com.llmchat.mcp.protocol.JsonRpcResponse
import com.llmchat.mcp.rag.LocalRagEngine
import kotlinx.coroutines.runBlocking

/**
 * Exported AIDL bound service exposing [LocalRagEngine] over process-isolated IPC
 * using the stateless MCP `2026-07-28` JSON-RPC 2.0 contract.
 */
class McpExtensionService : Service() {

    private lateinit var store: SqliteRagVectorStore
    private lateinit var ragEngine: LocalRagEngine

    private val binder = object : IMcpExtension.Stub() {
        override fun handleJsonRpc(jsonRequest: String): String {
            return try {
                val request = JsonRpcRequest.parse(jsonRequest)
                val response = runBlocking {
                    ragEngine.handleJsonRpc(request)
                }
                response.toJsonString()
            } catch (t: Throwable) {
                JsonRpcResponse.failure(
                    id = "",
                    code = JsonRpcError.INTERNAL_ERROR,
                    message = t.message ?: t::class.simpleName ?: "Tier 2 RAG service error",
                ).toJsonString()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = SqliteRagVectorStore(applicationContext)
        ragEngine = LocalRagEngine(store = store)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        store.close()
        super.onDestroy()
    }
}
