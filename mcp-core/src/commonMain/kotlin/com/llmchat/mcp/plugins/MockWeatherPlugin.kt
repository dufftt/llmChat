package com.llmchat.mcp.plugins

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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Week 1 hardcoded mock MCP plugin demonstrating the exact stateless
 * MCP (`2026-07-28`) JSON-RPC 2.0 contract that Tier 1 JS and Tier 2 AIDL
 * plugins will implement in Weeks 2–4.
 */
class MockWeatherPlugin(
    private val cacheTtlMs: Long = 10 * 60 * 1000L,
) : McpPluginHandler {

    override val manifest: ExtensionManifest = ExtensionManifest(
        id = PLUGIN_ID,
        name = "Mock Weather (Built-in)",
        version = "1.0.0",
        tier = ExtensionTier.BUILTIN,
        permissions = emptySet(),
        description = "Hardcoded Week 1 mock MCP tool returning deterministic weather data.",
    )

    private val weatherByCity = mapOf(
        "tokyo" to CityWeather("Tokyo", 11, "Partly Cloudy", 58),
        "san francisco" to CityWeather("San Francisco", 15, "Coastal Fog", 74),
        "london" to CityWeather("London", 8, "Light Rain", 82),
        "bengaluru" to CityWeather("Bengaluru", 24, "Clear Sky", 49),
        "new york" to CityWeather("New York", 4, "Crisp & Sunny", 52),
        "paris" to CityWeather("Paris", 9, "Overcast", 71),
    )

    override suspend fun handleJsonRpc(request: JsonRpcRequest): JsonRpcResponse {
        return when (request.method) {
            McpSpec.METHOD_SERVER_DISCOVER -> {
                val discovery = ServerDiscovery(
                    name = manifest.name,
                    version = manifest.version,
                    supportedProtocolVersions = listOf(McpSpec.PROTOCOL_VERSION),
                    capabilities = buildJsonObject {
                        put("tools", buildJsonObject {
                            put("listChanged", false)
                        })
                    },
                )
                JsonRpcResponse.success(request.id, discovery.toJsonObject())
            }

            McpSpec.METHOD_TOOLS_LIST -> {
                val schema = ToolSchema(
                    name = TOOL_NAME,
                    description = "Look up current mock weather conditions for a city.",
                    pluginId = manifest.id,
                    inputSchema = buildJsonObject {
                        put("type", "object")
                        put("properties", buildJsonObject {
                            put("city", buildJsonObject {
                                put("type", "string")
                                put("description", "City name, e.g. Tokyo, Bengaluru, London")
                            })
                            put("unit", buildJsonObject {
                                put("type", "string")
                                put("enum", buildJsonArray {
                                    add(JsonPrimitive("celsius"))
                                    add(JsonPrimitive("fahrenheit"))
                                })
                                put("description", "Temperature unit (defaults to celsius)")
                            })
                        })
                        put("required", buildJsonArray {
                            add(JsonPrimitive("city"))
                        })
                    },
                )
                val result = ToolsListResult(
                    tools = listOf(schema),
                    cachePolicy = CachePolicy(
                        ttlMs = cacheTtlMs,
                        cacheScope = CacheScope.PUBLIC,
                    ),
                )
                JsonRpcResponse.success(request.id, result.toJsonObject())
            }

            McpSpec.METHOD_TOOLS_CALL -> handleToolCall(request)

            else -> JsonRpcResponse.failure(
                id = request.id,
                code = JsonRpcError.METHOD_NOT_FOUND,
                message = "Unsupported method '${request.method}'",
            )
        }
    }

    private fun handleToolCall(request: JsonRpcRequest): JsonRpcResponse {
        val toolName = request.params["name"]?.jsonPrimitive?.contentOrNull
        if (toolName != TOOL_NAME) {
            return JsonRpcResponse.failure(
                id = request.id,
                code = JsonRpcError.TOOL_NOT_FOUND,
                message = "Unknown tool '$toolName'",
            )
        }

        val args = request.params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
        val rawCity = args["city"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (rawCity.isEmpty()) {
            return JsonRpcResponse.failure(
                id = request.id,
                code = JsonRpcError.INVALID_PARAMS,
                message = "Parameter 'city' is required",
            )
        }

        val unit = args["unit"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: "celsius"
        val weather = weatherByCity[rawCity.lowercase()]
            ?: CityWeather(
                displayName = rawCity.replaceFirstChar { it.uppercase() },
                tempC = 20,
                condition = "Mild & Breezy (simulated)",
                humidityPct = 55,
            )

        val (tempValue, tempSuffix) = if (unit == "fahrenheit") {
            ((weather.tempC * 9) / 5 + 32) to "°F"
        } else {
            weather.tempC to "°C"
        }

        val payload = buildJsonObject {
            put("city", weather.displayName)
            put("temperature", tempValue)
            put("unit", unit)
            put("displayTemp", "$tempValue$tempSuffix")
            put("condition", weather.condition)
            put("humidityPercent", weather.humidityPct)
            put("source", "mock-builtin")
        }

        return JsonRpcResponse.success(
            id = request.id,
            result = ToolCallResult.text(payload.toString()).toJsonObject(),
        )
    }

    private data class CityWeather(
        val displayName: String,
        val tempC: Int,
        val condition: String,
        val humidityPct: Int,
    )

    companion object {
        const val PLUGIN_ID = "ext.mock.weather"
        const val TOOL_NAME = "get_weather"
        const val QUALIFIED_TOOL_NAME = "$PLUGIN_ID/$TOOL_NAME"
    }
}
