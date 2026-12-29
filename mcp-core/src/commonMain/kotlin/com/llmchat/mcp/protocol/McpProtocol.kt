package com.llmchat.mcp.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Constants and models for the stateless MCP specification (`2026-07-28`):
 * - No persistent sessions
 * - No `initialize`/`initialized` handshake
 * - No `Mcp-Session-Id` header
 * - Per-request `_meta` carries protocolVersion & clientCapabilities
 */
object McpSpec {
    const val PROTOCOL_VERSION = "2026-07-28"

    const val METHOD_SERVER_DISCOVER = "server/discover"
    const val METHOD_TOOLS_LIST = "tools/list"
    const val METHOD_TOOLS_CALL = "tools/call"

    const val META_PROTOCOL_VERSION = "io.modelcontextprotocol/protocolVersion"
    const val META_CLIENT_CAPABILITIES = "clientCapabilities"

    fun buildRequestMeta(
        protocolVersion: String = PROTOCOL_VERSION,
        clientCapabilities: JsonObject = buildJsonObject {
            put("tools", buildJsonObject { })
        },
    ): JsonObject = buildJsonObject {
        put(META_PROTOCOL_VERSION, protocolVersion)
        put(META_CLIENT_CAPABILITIES, clientCapabilities)
    }
}

enum class CacheScope(val wireValue: String) {
    PUBLIC("public"),
    PRIVATE("private"),
    NONE("none"),
    ;

    companion object {
        fun fromWire(value: String?): CacheScope =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: PRIVATE
    }
}

data class CachePolicy(
    val ttlMs: Long = DEFAULT_TTL_MS,
    val cacheScope: CacheScope = CacheScope.PRIVATE,
) {
    fun toJsonObject(): JsonObject = buildJsonObject {
        put("ttlMs", ttlMs)
        put("cacheScope", cacheScope.wireValue)
    }

    companion object {
        const val DEFAULT_TTL_MS = 5 * 60 * 1000L

        fun fromJsonObject(obj: JsonObject?): CachePolicy {
            if (obj == null) return CachePolicy()
            val ttl = obj["ttlMs"]?.jsonPrimitive?.longOrNull ?: DEFAULT_TTL_MS
            val scope = CacheScope.fromWire(obj["cacheScope"]?.jsonPrimitive?.contentOrNull)
            return CachePolicy(ttlMs = ttl.coerceAtLeast(0L), cacheScope = scope)
        }
    }
}

data class ServerDiscovery(
    val name: String,
    val version: String,
    val supportedProtocolVersions: List<String>,
    val capabilities: JsonObject = JsonObject(emptyMap()),
    val requiredPermissions: Set<String> = emptySet(),
) {
    fun toJsonObject(): JsonObject = buildJsonObject {
        put("serverInfo", buildJsonObject {
            put("name", name)
            put("version", version)
        })
        put("supportedProtocolVersions", buildJsonArray {
            supportedProtocolVersions.forEach { add(JsonPrimitive(it)) }
        })
        put("capabilities", capabilities)
        if (requiredPermissions.isNotEmpty()) {
            put("requiredPermissions", buildJsonArray {
                requiredPermissions.forEach { add(JsonPrimitive(it)) }
            })
        }
    }

    companion object {
        fun fromJsonObject(obj: JsonObject): ServerDiscovery {
            val info = obj["serverInfo"]?.jsonObject ?: obj
            val name = info.stringOrNull("name") ?: "Unknown MCP Extension"
            val version = info.stringOrNull("version") ?: "0.0.0"
            val versions = obj["supportedProtocolVersions"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?: listOf(McpSpec.PROTOCOL_VERSION)
            val capabilities = obj["capabilities"]?.jsonObject ?: JsonObject(emptyMap())
            val perms = obj["requiredPermissions"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?.toSet()
                ?: emptySet()
            return ServerDiscovery(
                name = name,
                version = version,
                supportedProtocolVersions = versions,
                capabilities = capabilities,
                requiredPermissions = perms,
            )
        }
    }
}

data class ToolSchema(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val pluginId: String = "",
    val requiredPermissions: Set<String> = emptySet(),
) {
    /** Globally unique name used when routing across multiple plugins. */
    val qualifiedName: String
        get() = if (pluginId.isBlank()) name else "$pluginId/$name"

    fun toJsonObject(): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        put("inputSchema", inputSchema)
        if (requiredPermissions.isNotEmpty()) {
            put("requiredPermissions", buildJsonArray {
                requiredPermissions.forEach { add(JsonPrimitive(it)) }
            })
        }
    }

    companion object {
        fun fromJsonObject(obj: JsonObject, pluginId: String): ToolSchema {
            val name = obj.stringOrNull("name") ?: error("Tool schema missing 'name'")
            val description = obj.stringOrNull("description") ?: ""
            val inputSchema = obj["inputSchema"]?.jsonObject ?: buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject { })
            }
            val perms = obj["requiredPermissions"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?.toSet()
                ?: emptySet()
            return ToolSchema(
                name = name,
                description = description,
                inputSchema = inputSchema,
                pluginId = pluginId,
                requiredPermissions = perms,
            )
        }
    }
}

data class ToolsListResult(
    val tools: List<ToolSchema>,
    val cachePolicy: CachePolicy = CachePolicy(),
) {
    fun toJsonObject(): JsonObject = buildJsonObject {
        put("tools", buildJsonArray {
            tools.forEach { add(it.toJsonObject()) }
        })
        put("ttlMs", cachePolicy.ttlMs)
        put("cacheScope", cachePolicy.cacheScope.wireValue)
    }

    companion object {
        fun fromJsonObject(obj: JsonObject, pluginId: String): ToolsListResult {
            val tools = (obj["tools"] as? JsonArray)
                ?.map { ToolSchema.fromJsonObject(it.jsonObject, pluginId) }
                ?: emptyList()
            val cachePolicy = CachePolicy.fromJsonObject(
                obj["cachePolicy"]?.jsonObject ?: obj
            )
            return ToolsListResult(tools = tools, cachePolicy = cachePolicy)
        }
    }
}

data class ToolContent(
    val type: String = "text",
    val text: String,
) {
    fun toJsonObject(): JsonObject = buildJsonObject {
        put("type", type)
        put("text", text)
    }

    companion object {
        fun fromJsonObject(obj: JsonObject): ToolContent = ToolContent(
            type = obj.stringOrNull("type") ?: "text",
            text = obj.stringOrNull("text") ?: obj.toString(),
        )
    }
}

data class ToolCallResult(
    val content: List<ToolContent>,
    val isError: Boolean = false,
    val rawResponseJson: String = "",
) {
    val text: String get() = content.joinToString("\n") { it.text }

    fun toJsonObject(): JsonObject = buildJsonObject {
        put("content", buildJsonArray {
            content.forEach { add(it.toJsonObject()) }
        })
        put("isError", isError)
    }

    companion object {
        fun text(value: String, isError: Boolean = false): ToolCallResult =
            ToolCallResult(content = listOf(ToolContent(text = value)), isError = isError)

        fun fromJsonObject(obj: JsonObject, rawResponseJson: String = ""): ToolCallResult {
            val contentList = (obj["content"] as? JsonArray)
                ?.map { ToolContent.fromJsonObject(it.jsonObject) }
                ?: emptyList()
            val isError = obj["isError"]?.jsonPrimitive?.booleanOrNull ?: false
            return ToolCallResult(
                content = contentList,
                isError = isError,
                rawResponseJson = rawResponseJson,
            )
        }
    }
}
