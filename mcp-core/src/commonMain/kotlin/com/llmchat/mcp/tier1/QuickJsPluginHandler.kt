package com.llmchat.mcp.tier1

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.define
import com.llmchat.mcp.protocol.DefaultJson
import com.llmchat.mcp.protocol.JsonRpcError
import com.llmchat.mcp.protocol.JsonRpcRequest
import com.llmchat.mcp.protocol.JsonRpcResponse
import com.llmchat.mcp.registry.ExtensionManifest
import com.llmchat.mcp.router.McpPluginHandler
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Tier 1 in-app QuickJS plugin runtime implementing the stateless MCP
 * `2026-07-28` JSON-RPC 2.0 contract via `handleRpc(request)`.
 *
 * Key lifecycle guarantees from AGENTS.md:
 * - Lazy spin-up on demand (never created until first RPC call)
 * - Capability-gated `host.httpFetch` (`network:http`) & isolated `host.storage`
 * - Per-call coroutine timeout (~15s default)
 * - Automatic idle disposal to free RAM for local LLM inference
 */
class QuickJsPluginHandler(
    override val manifest: ExtensionManifest,
    private val jsSource: String,
    private val grantedPermissions: Set<String> = manifest.permissions,
    private val httpClient: HostHttpClient = createDefaultHttpClient(),
    private val keyValueStore: PluginKeyValueStore = InMemoryPluginKeyValueStore(),
    private val callTimeoutMs: Long = DEFAULT_CALL_TIMEOUT_MS,
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val lifecycleScope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatcher),
) : McpPluginHandler {

    private val mutex = Mutex()
    private var runtime: QuickJs? = null
    private var idleDisposeJob: Job? = null

    val isRuntimeActive: Boolean
        get() = runtime != null

    override suspend fun handleJsonRpc(request: JsonRpcRequest): JsonRpcResponse {
        return mutex.withLock {
            idleDisposeJob?.cancel()
            try {
                val qjs = getOrCreateRuntime()
                val rawRequest = request.toJsonString()
                val encodedRequest = DefaultJson.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(rawRequest))
                val script = """
                    globalThis.__mcpLastResult = null;
                    globalThis.__mcpLastError = null;
                    (async () => {
                        try {
                            const req = JSON.parse($encodedRequest);
                            if (typeof globalThis.__mcpHandleRpc !== "function") {
                                throw new Error("Plugin did not export async function handleRpc(request)");
                            }
                            const res = await globalThis.__mcpHandleRpc(req);
                            globalThis.__mcpLastResult = JSON.stringify(res);
                        } catch (e) {
                            globalThis.__mcpLastError = (e && e.message) ? String(e.message) : String(e);
                        }
                    })();
                """.trimIndent()

                val rawResponse = withTimeout(callTimeoutMs) {
                    qjs.evaluate<Any?>(script)
                    val jsError = qjs.evaluate<String?>("globalThis.__mcpLastError")
                    if (jsError != null) {
                        throw RuntimeException(jsError)
                    }
                    qjs.evaluate<String?>("globalThis.__mcpLastResult")
                        ?: throw RuntimeException("Plugin handleRpc resolved to undefined/null")
                }
                parsePluginResponse(request.id, rawResponse)
            } catch (_: TimeoutCancellationException) {
                // Force-dispose stuck runtime so subsequent calls start clean.
                disposeLocked()
                JsonRpcResponse.failure(
                    id = request.id,
                    code = JsonRpcError.TIMEOUT,
                    message = "Tier 1 JS plugin '${manifest.id}' timed out after ${callTimeoutMs}ms",
                )
            } catch (t: Throwable) {
                val message = t.message ?: t::class.simpleName ?: "QuickJS execution error"
                val code = if (message.startsWith("PermissionDenied:")) {
                    JsonRpcError.PERMISSION_DENIED
                } else {
                    JsonRpcError.INTERNAL_ERROR
                }
                JsonRpcResponse.failure(id = request.id, code = code, message = message)
            } finally {
                scheduleIdleDisposeLocked()
            }
        }
    }

    suspend fun dispose() {
        mutex.withLock {
            disposeLocked()
        }
    }

    private suspend fun getOrCreateRuntime(): QuickJs {
        runtime?.let { return it }

        val qjs = QuickJs.create(dispatcher)
        installHostBridge(qjs)
        loadPluginModule(qjs)
        runtime = qjs
        return qjs
    }

    private fun installHostBridge(qjs: QuickJs) {
        qjs.define("__mcpHost") {
            asyncFunction("httpFetchJson") { args ->
                val url = args.getOrNull(0)?.toString()
                    ?: throw IllegalArgumentException("host.httpFetch requires a URL string")
                val optionsJson = args.getOrNull(1)?.toString().orEmpty()
                handleHttpFetch(url, optionsJson)
            }
            asyncFunction("storageGet") { args ->
                val key = args.getOrNull(0)?.toString()
                    ?: throw IllegalArgumentException("host.storage.get requires a key")
                keyValueStore.get(manifest.id, key)
            }
            asyncFunction("storageSet") { args ->
                val key = args.getOrNull(0)?.toString()
                    ?: throw IllegalArgumentException("host.storage.set requires a key")
                val value = args.getOrNull(1)?.toString()
                if (value == null) {
                    keyValueStore.remove(manifest.id, key)
                } else {
                    keyValueStore.set(manifest.id, key, value)
                }
                null
            }
            asyncFunction("storageRemove") { args ->
                val key = args.getOrNull(0)?.toString()
                    ?: throw IllegalArgumentException("host.storage.remove requires a key")
                keyValueStore.remove(manifest.id, key)
                null
            }
        }
    }

    private suspend fun loadPluginModule(qjs: QuickJs) {
        // Expose capability-gated `globalThis.host` matching AGENTS.md contract.
        qjs.evaluate<Any?>(HOST_SHIM_JS)

        val isEsModule = jsSource.contains(Regex("""\bexport\s+(async\s+)?function\s+handleRpc\b""")) ||
            jsSource.contains(Regex("""\bexport\s*\{[^}]*\bhandleRpc\b"""))

        if (isEsModule) {
            qjs.addModule(name = PLUGIN_MODULE_NAME, code = jsSource)
            qjs.evaluate<Any?>(
                """
                    import { handleRpc } from "$PLUGIN_MODULE_NAME";
                    globalThis.__mcpHandleRpc = handleRpc;
                """.trimIndent(),
                asModule = true,
            )
        } else {
            qjs.evaluate<Any?>(jsSource)
            qjs.evaluate<Any?>(
                """
                    if (typeof handleRpc === "function") {
                        globalThis.__mcpHandleRpc = handleRpc;
                    }
                """.trimIndent()
            )
        }
    }

    private suspend fun handleHttpFetch(url: String, optionsJson: String): String {
        if (McpPermissions.NETWORK_HTTP !in grantedPermissions) {
            throw SecurityException(
                "PermissionDenied: plugin '${manifest.id}' does not have '${McpPermissions.NETWORK_HTTP}'"
            )
        }

        val normalizedUrl = url.trim()
        val isAllowedScheme = normalizedUrl.startsWith("https://", ignoreCase = true) ||
            normalizedUrl.startsWith("http://", ignoreCase = true)
        if (!isAllowedScheme) {
            throw IllegalArgumentException(
                "Blocked URL scheme for '${manifest.id}': only http/https allowed"
            )
        }

        val options = parseFetchOptions(optionsJson)
        val response = httpClient.fetch(normalizedUrl, options)
        return buildJsonObject {
            put("status", response.status)
            put("ok", response.ok)
            put("url", response.url)
            put("headers", buildJsonObject {
                response.headers.forEach { (k, v) -> put(k, v) }
            })
            put("body", response.body)
        }.toString()
    }

    private fun parseFetchOptions(raw: String): HttpFetchOptions {
        if (raw.isBlank() || raw == "null" || raw == "undefined") return HttpFetchOptions()
        return runCatching {
            val obj = DefaultJson.parseToJsonElement(raw).jsonObject
            val method = obj["method"]?.jsonPrimitive?.contentOrNull ?: "GET"
            val body = obj["body"]?.jsonPrimitive?.contentOrNull
            val timeoutMs = obj["timeoutMs"]?.jsonPrimitive?.longOrNull
                ?: HttpFetchOptions.DEFAULT_TIMEOUT_MS
            val headers = (obj["headers"] as? JsonObject)?.entries
                ?.mapNotNull { (k, v) -> v.jsonPrimitive.contentOrNull?.let { k to it } }
                ?.toMap()
                ?: emptyMap()
            HttpFetchOptions(
                method = method,
                headers = headers,
                body = body,
                timeoutMs = timeoutMs,
            )
        }.getOrDefault(HttpFetchOptions())
    }

    private fun parsePluginResponse(requestId: String, rawJson: String): JsonRpcResponse {
        val obj = DefaultJson.parseToJsonElement(rawJson).jsonObject
        // Support both full JSON-RPC 2.0 envelopes and bare MCP result payloads.
        return if (obj.containsKey("result") || obj.containsKey("error")) {
            val parsed = JsonRpcResponse.parse(rawJson)
            if (parsed.id.isBlank()) parsed.copy(id = requestId) else parsed
        } else {
            JsonRpcResponse.success(requestId, obj)
        }
    }

    private fun scheduleIdleDisposeLocked() {
        idleDisposeJob?.cancel()
        if (idleTimeoutMs <= 0L || runtime == null) return
        idleDisposeJob = lifecycleScope.launch {
            delay(idleTimeoutMs)
            mutex.withLock {
                disposeLocked()
            }
        }
    }

    private fun disposeLocked() {
        idleDisposeJob?.cancel()
        idleDisposeJob = null
        runtime?.let { qjs ->
            runCatching { qjs.close() }
        }
        runtime = null
    }

    companion object {
        const val DEFAULT_CALL_TIMEOUT_MS = 15_000L
        const val DEFAULT_IDLE_TIMEOUT_MS = 30_000L
        private const val PLUGIN_MODULE_NAME = "plugin:main"

        private val HOST_SHIM_JS = """
            globalThis.host = {
                async httpFetch(url, options) {
                    const optsJson = options ? JSON.stringify(options) : "{}";
                    const raw = await __mcpHost.httpFetchJson(String(url), optsJson);
                    return JSON.parse(raw);
                },
                storage: {
                    get(key) {
                        return __mcpHost.storageGet(String(key));
                    },
                    set(key, value) {
                        return __mcpHost.storageSet(String(key), value == null ? null : String(value));
                    },
                    remove(key) {
                        return __mcpHost.storageRemove(String(key));
                    }
                }
            };
        """.trimIndent()
    }
}
