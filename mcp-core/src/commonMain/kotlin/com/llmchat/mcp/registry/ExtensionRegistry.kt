package com.llmchat.mcp.registry

import com.llmchat.mcp.protocol.DefaultJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Execution tier of an MCP extension.
 * - [BUILTIN]: Compiled-in or mock plugin used for local tests/defaults.
 * - [TIER_1_JS]: In-app QuickJS sandbox plugin (`quickjs-kt`).
 * - [TIER_2_APK]: Dedicated companion Android APK exposing an AIDL Bound Service.
 */
enum class ExtensionTier(val wireValue: String) {
    BUILTIN("BUILTIN"),
    TIER_1_JS("TIER_1_JS"),
    TIER_2_APK("TIER_2_APK"),
    ;

    companion object {
        fun fromWire(value: String): ExtensionTier =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) }
                ?: error("Unsupported extension tier: $value")
    }
}

/**
 * Entry inside an extension repository `index.json` (Mihon/Tachiyomi-style catalog).
 */
data class ExtensionManifest(
    val id: String,
    val name: String,
    val version: String,
    val tier: ExtensionTier,
    val downloadUrl: String = "",
    val sha256: String = "",
    val packageName: String? = null,
    val permissions: Set<String> = emptySet(),
    val description: String = "",
)

data class ExtensionRepositoryIndex(
    val repoName: String,
    val repoVersion: Int,
    val extensions: List<ExtensionManifest>,
) {
    companion object {
        fun parse(rawJson: String, json: Json = DefaultJson): ExtensionRepositoryIndex {
            val root = json.parseToJsonElement(rawJson).jsonObject
            val repoName = root["repoName"]?.jsonPrimitive?.contentOrNull
                ?: error("Repository index missing 'repoName'")
            val repoVersion = root["repoVersion"]?.jsonPrimitive?.intOrNull ?: 1
            val entries = (root["extensions"] as? JsonArray)?.map { element ->
                parseManifest(element.jsonObject)
            } ?: emptyList()
            return ExtensionRepositoryIndex(
                repoName = repoName,
                repoVersion = repoVersion,
                extensions = entries,
            )
        }

        private fun parseManifest(obj: JsonObject): ExtensionManifest {
            val id = obj["id"]?.jsonPrimitive?.contentOrNull
                ?: error("Extension entry missing 'id'")
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: id
            val version = obj["version"]?.jsonPrimitive?.contentOrNull ?: "0.0.0"
            val tierRaw = obj["tier"]?.jsonPrimitive?.contentOrNull
                ?: error("Extension '$id' missing 'tier'")
            val permissions = (obj["permissions"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?.toSet()
                ?: emptySet()
            return ExtensionManifest(
                id = id,
                name = name,
                version = version,
                tier = ExtensionTier.fromWire(tierRaw),
                downloadUrl = obj["downloadUrl"]?.jsonPrimitive?.contentOrNull ?: "",
                sha256 = obj["sha256"]?.jsonPrimitive?.contentOrNull ?: "",
                packageName = obj["packageName"]?.jsonPrimitive?.contentOrNull,
                permissions = permissions,
                description = obj["description"]?.jsonPrimitive?.contentOrNull ?: "",
            )
        }
    }
}
