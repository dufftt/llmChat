package com.llmchat.mcp.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Stateless JSON-RPC 2.0 envelope types shared across the Unified MCP Router,
 * Tier 1 QuickJS plugins, and Tier 2 AIDL bound-service extensions.
 */
data class JsonRpcRequest(
    val id: String,
    val method: String,
    val params: JsonObject = JsonObject(emptyMap()),
    val jsonrpc: String = JSON_RPC_VERSION,
) {
    fun toJsonObject(): JsonObject = buildJsonObject {
        put("jsonrpc", jsonrpc)
        put("id", id)
        put("method", method)
        put("params", params)
    }

    fun toJsonString(json: Json = DefaultJson): String =
        json.encodeToString(JsonObject.serializer(), toJsonObject())

    companion object {
        const val JSON_RPC_VERSION = "2.0"

        fun parse(raw: String, json: Json = DefaultJson): JsonRpcRequest {
            val obj = json.parseToJsonElement(raw).jsonObject
            val version = obj["jsonrpc"]?.jsonPrimitive?.content ?: JSON_RPC_VERSION
            val idElement = obj["id"] ?: error("Missing JSON-RPC 'id'")
            val id = idElement.jsonPrimitive.content
            val method = obj["method"]?.jsonPrimitive?.content
                ?: error("Missing JSON-RPC 'method'")
            val params = obj["params"]?.jsonObject ?: JsonObject(emptyMap())
            return JsonRpcRequest(id = id, method = method, params = params, jsonrpc = version)
        }
    }
}

data class JsonRpcError(
    val code: Int,
    val message: String,
    val data: JsonElement? = null,
) {
    fun toJsonObject(): JsonObject = buildJsonObject {
        put("code", code)
        put("message", message)
        if (data != null) put("data", data)
    }

    companion object {
        const val PARSE_ERROR = -32700
        const val INVALID_REQUEST = -32600
        const val METHOD_NOT_FOUND = -32601
        const val INVALID_PARAMS = -32602
        const val INTERNAL_ERROR = -32603
        const val PERMISSION_DENIED = -32001
        const val TOOL_NOT_FOUND = -32002
        const val TIMEOUT = -32003

        fun fromJsonObject(obj: JsonObject): JsonRpcError = JsonRpcError(
            code = obj["code"]?.jsonPrimitive?.intOrNull ?: INTERNAL_ERROR,
            message = obj["message"]?.jsonPrimitive?.content ?: "Unknown JSON-RPC error",
            data = obj["data"]?.takeUnless { it is JsonNull },
        )
    }
}

data class JsonRpcResponse(
    val id: String,
    val result: JsonObject? = null,
    val error: JsonRpcError? = null,
    val jsonrpc: String = JsonRpcRequest.JSON_RPC_VERSION,
) {
    val isSuccess: Boolean get() = error == null && result != null

    fun toJsonObject(): JsonObject = buildJsonObject {
        put("jsonrpc", jsonrpc)
        put("id", id)
        if (error != null) {
            put("error", error.toJsonObject())
        } else {
            put("result", result ?: JsonObject(emptyMap()))
        }
    }

    fun toJsonString(json: Json = DefaultJson): String =
        json.encodeToString(JsonObject.serializer(), toJsonObject())

    companion object {
        fun success(id: String, result: JsonObject): JsonRpcResponse =
            JsonRpcResponse(id = id, result = result, error = null)

        fun failure(id: String, code: Int, message: String, data: JsonElement? = null): JsonRpcResponse =
            JsonRpcResponse(id = id, result = null, error = JsonRpcError(code, message, data))

        fun parse(raw: String, json: Json = DefaultJson): JsonRpcResponse {
            val obj = json.parseToJsonElement(raw).jsonObject
            val version = obj["jsonrpc"]?.jsonPrimitive?.content ?: JsonRpcRequest.JSON_RPC_VERSION
            val id = obj["id"]?.jsonPrimitive?.content ?: ""
            val errorObj = obj["error"]?.takeUnless { it is JsonNull }?.jsonObject
            val resultObj = obj["result"]?.takeUnless { it is JsonNull }?.jsonObject
            return JsonRpcResponse(
                id = id,
                result = resultObj,
                error = errorObj?.let { JsonRpcError.fromJsonObject(it) },
                jsonrpc = version,
            )
        }
    }
}

internal fun JsonObject.stringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

val DefaultJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    prettyPrint = false
}
