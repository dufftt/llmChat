package com.llmchat.app.tier2

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.llmchat.mcp.IMcpExtension
import com.llmchat.mcp.McpExtensionConstants
import com.llmchat.mcp.protocol.JsonRpcError
import com.llmchat.mcp.protocol.JsonRpcRequest
import com.llmchat.mcp.protocol.JsonRpcResponse
import com.llmchat.mcp.registry.ExtensionManifest
import com.llmchat.mcp.router.McpPluginHandler
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Host-side [McpPluginHandler] bridging stateless MCP JSON-RPC 2.0 calls over
 * Android AIDL (`IMcpExtension`) to an isolated Tier 2 companion APK service.
 */
class AidlPluginHandler(
    private val context: Context,
    private val componentName: ComponentName,
    override val manifest: ExtensionManifest,
    private val bindTimeoutMs: Long = 5_000L,
) : McpPluginHandler {

    private val mutex = Mutex()
    private var service: IMcpExtension? = null
    private var isBound = false
    private var pendingBind: CompletableDeferred<IMcpExtension>? = null

    val isConnected: Boolean
        get() = service != null && isBound

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val stub = IMcpExtension.Stub.asInterface(binder)
            service = stub
            pendingBind?.complete(stub)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            isBound = false
            pendingBind?.completeExceptionally(
                IllegalStateException("Tier 2 service disconnected: ${componentName.flattenToShortString()}")
            )
        }
    }

    override suspend fun handleJsonRpc(request: JsonRpcRequest): JsonRpcResponse {
        return try {
            val proxy = ensureBound()
            val rawResponse = withContext(Dispatchers.IO) {
                proxy.handleJsonRpc(request.toJsonString())
            }
            JsonRpcResponse.parse(rawResponse)
        } catch (t: Throwable) {
            JsonRpcResponse.failure(
                id = request.id,
                code = JsonRpcError.INTERNAL_ERROR,
                message = "AIDL IPC error (${componentName.packageName}): ${t.message ?: t::class.simpleName}",
            )
        }
    }

    fun unbind() {
        if (isBound) {
            runCatching { context.unbindService(connection) }
        }
        service = null
        isBound = false
        pendingBind = null
    }

    private suspend fun ensureBound(): IMcpExtension = mutex.withLock {
        service?.let { return@withLock it }

        val deferred = CompletableDeferred<IMcpExtension>()
        pendingBind = deferred

        val intent = Intent(McpExtensionConstants.ACTION_EXTENSION_SERVICE).apply {
            component = componentName
        }

        val bound = withContext(Dispatchers.Main) {
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }
        if (!bound) {
            pendingBind = null
            throw IllegalStateException("Failed to bind to Tier 2 service: ${componentName.flattenToShortString()}")
        }
        isBound = true

        try {
            withTimeout(bindTimeoutMs) {
                deferred.await()
            }
        } catch (t: Throwable) {
            unbind()
            throw t
        } finally {
            pendingBind = null
        }
    }
}
