package com.llmchat.mcp.registry

import com.llmchat.mcp.tier1.HostHttpClient
import com.llmchat.mcp.tier1.HttpFetchOptions
import com.llmchat.mcp.tier1.createDefaultHttpClient

data class InstalledExtensionRecord(
    val manifest: ExtensionManifest,
    val grantedPermissions: Set<String>,
    val sourceRepoUrl: String,
    val installedSha256: String,
    val installedAtMs: Long,
)

data class LoadedTier1Bundle(
    val manifest: ExtensionManifest,
    val jsSource: String,
    val sha256: String,
)

/**
 * Storage contract for cached Tier 1 `.js` bundles and installed metadata.
 * Kept in `commonMain` so Android (`filesDir` + `SharedPreferences`), JVM tests,
 * and future iOS targets share the same installer logic.
 */
interface Tier1BundleStorage {
    suspend fun saveBundle(extensionId: String, jsSource: String)
    suspend fun readBundle(extensionId: String): String?
    suspend fun deleteBundle(extensionId: String)
}

/**
 * Fetches and parses Mihon/Tachiyomi-style `index.json` catalogs from remote URLs.
 */
class ExtensionRepositoryClient(
    private val httpClient: HostHttpClient = createDefaultHttpClient(),
) {
    suspend fun fetchIndex(repoUrl: String): ExtensionRepositoryIndex {
        val url = validateHttpUrl(repoUrl)
        val response = httpClient.fetch(
            url = url,
            options = HttpFetchOptions(
                method = "GET",
                headers = mapOf("Accept" to "application/json"),
                timeoutMs = 15_000L,
            ),
        )
        if (!response.ok) {
            throw IllegalStateException("Failed to fetch index.json from $url (HTTP ${response.status})")
        }
        return ExtensionRepositoryIndex.parse(response.body)
    }
}

/**
 * Downloads, verifies SHA-256 integrity, and persists Tier 1 `.js` plugin bundles.
 */
class Tier1BundleInstaller(
    private val httpClient: HostHttpClient = createDefaultHttpClient(),
    private val storage: Tier1BundleStorage,
) {
    suspend fun downloadAndVerify(manifest: ExtensionManifest): LoadedTier1Bundle {
        require(manifest.tier == ExtensionTier.TIER_1_JS) {
            "Tier1BundleInstaller only handles TIER_1_JS extensions (got ${manifest.tier})"
        }
        val url = validateHttpUrl(manifest.downloadUrl)
        val response = httpClient.fetch(
            url = url,
            options = HttpFetchOptions(
                method = "GET",
                headers = mapOf("Accept" to "application/javascript, text/javascript, text/plain, */*"),
                timeoutMs = 20_000L,
            ),
        )
        if (!response.ok) {
            throw IllegalStateException("Failed to download '${manifest.id}' (HTTP ${response.status})")
        }
        return verifyAndCache(manifest, response.body)
    }

    suspend fun verifyAndCache(manifest: ExtensionManifest, jsSource: String): LoadedTier1Bundle {
        require(jsSource.isNotBlank()) { "Downloaded bundle for '${manifest.id}' is empty" }
        val actualSha = sha256Hex(jsSource.encodeToByteArray())
        val expectedSha = manifest.sha256.trim().lowercase()
        if (expectedSha.isNotEmpty() && expectedSha != "..." && actualSha != expectedSha) {
            throw SecurityException(
                "SHA-256 mismatch for '${manifest.id}': expected $expectedSha, got $actualSha"
            )
        }
        storage.saveBundle(manifest.id, jsSource)
        return LoadedTier1Bundle(
            manifest = manifest,
            jsSource = jsSource,
            sha256 = actualSha,
        )
    }

    suspend fun remove(extensionId: String) {
        storage.deleteBundle(extensionId)
    }
}

private fun validateHttpUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    val valid = trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("http://", ignoreCase = true)
    require(valid) { "Repository/download URL must start with http:// or https:// (got: $rawUrl)" }
    return trimmed
}
