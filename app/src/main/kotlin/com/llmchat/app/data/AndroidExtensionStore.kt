package com.llmchat.app.data

import android.content.Context
import com.llmchat.mcp.protocol.DefaultJson
import com.llmchat.mcp.registry.ExtensionManifest
import com.llmchat.mcp.registry.ExtensionRepositoryClient
import com.llmchat.mcp.registry.ExtensionRepositoryIndex
import com.llmchat.mcp.registry.ExtensionTier
import com.llmchat.mcp.registry.InstalledExtensionRecord
import com.llmchat.mcp.registry.LoadedTier1Bundle
import com.llmchat.mcp.registry.Tier1BundleInstaller
import com.llmchat.mcp.registry.Tier1BundleStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * Persistent local storage for:
 * - User-added extension repository URLs (`index.json`)
 * - Installed Tier 1 extension manifests & granted permissions
 * - Cached `.js` bundles in `context.filesDir/mcp_extensions/` (atomic writes)
 *
 * Also supports `asset://` URLs strictly for the bundled sample catalog so
 * Install / SHA-256 verification / Uninstall work even offline.
 */
class AndroidExtensionStore(
    private val context: Context,
) : Tier1BundleStorage {

    private val prefs by lazy {
        context.getSharedPreferences("mcp_extension_store", Context.MODE_PRIVATE)
    }

    private val bundlesDir: File by lazy {
        File(context.filesDir, "mcp_extensions").apply { mkdirs() }
    }

    private val repoClient = ExtensionRepositoryClient()
    private val bundleInstaller = Tier1BundleInstaller(storage = this)

    override suspend fun saveBundle(extensionId: String, jsSource: String) =
        withContext(Dispatchers.IO) {
            val target = bundleFile(extensionId)
            val tmp = File(bundlesDir, "${target.name}.tmp")
            tmp.writeText(jsSource, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }

    override suspend fun readBundle(extensionId: String): String? =
        withContext(Dispatchers.IO) {
            val file = bundleFile(extensionId)
            if (file.exists()) file.readText(Charsets.UTF_8) else null
        }

    override suspend fun deleteBundle(extensionId: String) =
        withContext(Dispatchers.IO) {
            val file = bundleFile(extensionId)
            if (file.exists()) file.delete()
            Unit
        }

    suspend fun loadRepoUrls(): List<String> = withContext(Dispatchers.IO) {
        val raw = prefs.getString(KEY_REPO_URLS, null)
        val parsed = runCatching {
            if (raw.isNullOrBlank()) emptyList()
            else DefaultJson.parseToJsonElement(raw).jsonArray
                .mapNotNull { it.jsonPrimitive.contentOrNull }
        }.getOrDefault(emptyList())

        if (parsed.isEmpty()) listOf(SAMPLE_REPO_URL) else parsed
    }

    suspend fun saveRepoUrls(urls: List<String>) = withContext(Dispatchers.IO) {
        val arr = buildJsonArray {
            urls.distinct().forEach { add(JsonPrimitive(it)) }
        }
        prefs.edit().putString(KEY_REPO_URLS, arr.toString()).apply()
    }

    suspend fun fetchRepository(repoUrl: String): ExtensionRepositoryIndex {
        return if (repoUrl.startsWith(ASSET_PREFIX)) {
            val assetPath = repoUrl.removePrefix(ASSET_PREFIX)
            val raw = withContext(Dispatchers.IO) {
                context.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
            ExtensionRepositoryIndex.parse(raw)
        } else {
            repoClient.fetchIndex(repoUrl)
        }
    }

    suspend fun installTier1(
        manifest: ExtensionManifest,
        grantedPermissions: Set<String>,
        sourceRepoUrl: String,
    ): LoadedTier1Bundle {
        val loaded = if (manifest.downloadUrl.startsWith(ASSET_PREFIX)) {
            val assetPath = manifest.downloadUrl.removePrefix(ASSET_PREFIX)
            val source = withContext(Dispatchers.IO) {
                context.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
            bundleInstaller.verifyAndCache(manifest, source)
        } else {
            bundleInstaller.downloadAndVerify(manifest)
        }

        val current = loadInstalledRecords().filterNot { it.manifest.id == manifest.id }
        val record = InstalledExtensionRecord(
            manifest = manifest,
            grantedPermissions = grantedPermissions,
            sourceRepoUrl = sourceRepoUrl,
            installedSha256 = loaded.sha256,
            installedAtMs = System.currentTimeMillis(),
        )
        saveInstalledRecords(current + record)
        return loaded
    }

    suspend fun uninstall(extensionId: String) {
        bundleInstaller.remove(extensionId)
        val updated = loadInstalledRecords().filterNot { it.manifest.id == extensionId }
        saveInstalledRecords(updated)
    }

    suspend fun loadInstalledRecords(): List<InstalledExtensionRecord> =
        withContext(Dispatchers.IO) {
            val raw = prefs.getString(KEY_INSTALLED_RECORDS, null) ?: return@withContext emptyList()
            runCatching {
                DefaultJson.parseToJsonElement(raw).jsonArray.map { elem ->
                    parseRecord(elem.jsonObject)
                }
            }.getOrDefault(emptyList())
        }

    private suspend fun saveInstalledRecords(records: List<InstalledExtensionRecord>) =
        withContext(Dispatchers.IO) {
            val arr = buildJsonArray {
                records.forEach { add(encodeRecord(it)) }
            }
            prefs.edit().putString(KEY_INSTALLED_RECORDS, arr.toString()).apply()
        }

    private fun bundleFile(extensionId: String): File {
        val safe = extensionId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(bundlesDir, "$safe.js")
    }

    private fun encodeRecord(record: InstalledExtensionRecord): JsonObject = buildJsonObject {
        put("id", record.manifest.id)
        put("name", record.manifest.name)
        put("version", record.manifest.version)
        put("tier", record.manifest.tier.wireValue)
        put("downloadUrl", record.manifest.downloadUrl)
        put("sha256", record.manifest.sha256)
        record.manifest.packageName?.let { put("packageName", it) }
        put("description", record.manifest.description)
        put("permissions", buildJsonArray {
            record.manifest.permissions.forEach { add(JsonPrimitive(it)) }
        })
        put("grantedPermissions", buildJsonArray {
            record.grantedPermissions.forEach { add(JsonPrimitive(it)) }
        })
        put("sourceRepoUrl", record.sourceRepoUrl)
        put("installedSha256", record.installedSha256)
        put("installedAtMs", record.installedAtMs)
    }

    private fun parseRecord(obj: JsonObject): InstalledExtensionRecord {
        val manifest = ExtensionManifest(
            id = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            version = obj["version"]?.jsonPrimitive?.contentOrNull ?: "0.0.0",
            tier = ExtensionTier.fromWire(obj["tier"]?.jsonPrimitive?.contentOrNull ?: "TIER_1_JS"),
            downloadUrl = obj["downloadUrl"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            sha256 = obj["sha256"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            packageName = obj["packageName"]?.jsonPrimitive?.contentOrNull,
            permissions = (obj["permissions"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?.toSet()
                ?: emptySet(),
            description = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        )
        val granted = (obj["grantedPermissions"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?.toSet()
            ?: emptySet()
        return InstalledExtensionRecord(
            manifest = manifest,
            grantedPermissions = granted,
            sourceRepoUrl = obj["sourceRepoUrl"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            installedSha256 = obj["installedSha256"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            installedAtMs = obj["installedAtMs"]?.jsonPrimitive?.longOrNull ?: 0L,
        )
    }

    companion object {
        const val ASSET_PREFIX = "asset://"
        const val SAMPLE_REPO_URL = "asset://sample-repo/index.json"
        private const val KEY_REPO_URLS = "repo_urls_v1"
        private const val KEY_INSTALLED_RECORDS = "installed_records_v1"
    }
}
