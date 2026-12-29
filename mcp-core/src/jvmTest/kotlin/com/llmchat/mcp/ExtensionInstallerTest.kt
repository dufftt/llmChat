package com.llmchat.mcp

import com.llmchat.mcp.llm.AgentLoop
import com.llmchat.mcp.llm.MockLocalLlmEngine
import com.llmchat.mcp.registry.ExtensionManifest
import com.llmchat.mcp.registry.ExtensionRepositoryClient
import com.llmchat.mcp.registry.ExtensionRepositoryIndex
import com.llmchat.mcp.registry.ExtensionTier
import com.llmchat.mcp.registry.Tier1BundleInstaller
import com.llmchat.mcp.registry.Tier1BundleStorage
import com.llmchat.mcp.registry.sha256Hex
import com.llmchat.mcp.router.UnifiedMcpRouter
import com.llmchat.mcp.tier1.HostHttpClient
import com.llmchat.mcp.tier1.HttpFetchOptions
import com.llmchat.mcp.tier1.HttpFetchResponse
import com.llmchat.mcp.tier1.InMemoryPluginKeyValueStore
import com.llmchat.mcp.tier1.McpPermissions
import com.llmchat.mcp.tier1.QuickJsPluginHandler
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExtensionInstallerTest {

    private class InMemoryBundleStorage : Tier1BundleStorage {
        val bundles = mutableMapOf<String, String>()
        override suspend fun saveBundle(extensionId: String, jsSource: String) {
            bundles[extensionId] = jsSource
        }
        override suspend fun readBundle(extensionId: String): String? = bundles[extensionId]
        override suspend fun deleteBundle(extensionId: String) {
            bundles.remove(extensionId)
        }
    }

    private fun assetFile(relativePath: String): File {
        val candidates = listOf(
            File("../app/src/main/assets/$relativePath"),
            File("app/src/main/assets/$relativePath"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Asset not found: $relativePath (cwd=${File(".").absolutePath})")
    }

    @Test
    fun sha256MatchesStandardVector() {
        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            sha256Hex("hello".encodeToByteArray()),
        )
    }

    @Test
    fun sampleRepoIndexChecksumsMatchShippedAssets() {
        val index = ExtensionRepositoryIndex.parse(assetFile("sample-repo/index.json").readText(Charsets.UTF_8))
        val ddg = index.extensions.first { it.id == MockLocalLlmEngine.DDG_PLUGIN_ID }
        val wiki = index.extensions.first { it.id == MockLocalLlmEngine.WIKI_PLUGIN_ID }

        val actualDdgHash = sha256Hex(assetFile("plugins/ddg-search-1.0.0.js").readBytes())
        val actualWikiHash = sha256Hex(assetFile("sample-repo/wikipedia-summary-1.0.0.js").readBytes())

        assertEquals(actualDdgHash, ddg.sha256)
        assertEquals(actualWikiHash, wiki.sha256)
    }

    @Test
    fun installerFetchesVerifiesAndCachesValidBundle() = runBlocking {
        val bundleJs = """
            export async function handleRpc(req) {
                return { jsonrpc: "2.0", id: req.id, result: { ok: true } };
            }
        """.trimIndent()
        val expectedHash = sha256Hex(bundleJs.encodeToByteArray())
        val indexJson = """
            {
              "repoName": "Remote Test Repo",
              "repoVersion": 1,
              "extensions": [
                {
                  "id": "ext.demo.remote",
                  "name": "Remote Demo",
                  "version": "1.0.0",
                  "tier": "TIER_1_JS",
                  "downloadUrl": "https://raw.githubusercontent.com/demo/repo/main/demo.js",
                  "sha256": "$expectedHash",
                  "permissions": []
                }
              ]
            }
        """.trimIndent()

        val fakeHttp = object : HostHttpClient {
            override suspend fun fetch(url: String, options: HttpFetchOptions): HttpFetchResponse {
                return when {
                    url.endsWith("index.json") -> HttpFetchResponse(200, true, url, body = indexJson)
                    url.endsWith("demo.js") -> HttpFetchResponse(200, true, url, body = bundleJs)
                    else -> HttpFetchResponse(404, false, url, body = "not found")
                }
            }
        }

        val storage = InMemoryBundleStorage()
        val index = ExtensionRepositoryClient(fakeHttp).fetchIndex(
            "https://raw.githubusercontent.com/demo/repo/main/index.json"
        )
        val installer = Tier1BundleInstaller(fakeHttp, storage)
        val loaded = installer.downloadAndVerify(index.extensions.first())

        assertEquals(expectedHash, loaded.sha256)
        assertEquals(bundleJs, storage.readBundle("ext.demo.remote"))

        installer.remove("ext.demo.remote")
        assertNull(storage.readBundle("ext.demo.remote"))
    }

    @Test
    fun installerRejectsChecksumMismatchWithoutCaching() = runBlocking<Unit> {
        val storage = InMemoryBundleStorage()
        val fakeHttp = object : HostHttpClient {
            override suspend fun fetch(url: String, options: HttpFetchOptions): HttpFetchResponse =
                HttpFetchResponse(200, true, url, body = "malicious-code()")
        }
        val manifest = ExtensionManifest(
            id = "ext.demo.tampered",
            name = "Tampered",
            version = "1.0.0",
            tier = ExtensionTier.TIER_1_JS,
            downloadUrl = "https://example.com/plugin.js",
            sha256 = "0000000000000000000000000000000000000000000000000000000000000000",
        )

        val installer = Tier1BundleInstaller(fakeHttp, storage)
        assertFailsWith<SecurityException> {
            installer.downloadAndVerify(manifest)
        }
        assertNull(storage.readBundle(manifest.id))
    }

    @Test
    fun repositoryClientRejectsNonHttpScheme() = runBlocking<Unit> {
        val client = ExtensionRepositoryClient(object : HostHttpClient {
            override suspend fun fetch(url: String, options: HttpFetchOptions): HttpFetchResponse =
                error("should never be called")
        })
        assertFailsWith<IllegalArgumentException> {
            client.fetchIndex("file:///etc/passwd")
        }
    }

    @Test
    fun wikipediaPluginRunsInQuickJsAndCachesResults() = runBlocking {
        var fetchCount = 0
        val fakeHttp = object : HostHttpClient {
            override suspend fun fetch(url: String, options: HttpFetchOptions): HttpFetchResponse {
                fetchCount += 1
                assertTrue(url.contains("en.wikipedia.org/api/rest_v1/page/summary/Kotlin"))
                val json = """
                    {
                      "title": "Kotlin (programming language)",
                      "description": "Cross-platform programming language",
                      "extract": "Kotlin is a cross-platform, statically typed programming language with type inference.",
                      "content_urls": {
                        "desktop": { "page": "https://en.wikipedia.org/wiki/Kotlin_(programming_language)" }
                      }
                    }
                """.trimIndent()
                return HttpFetchResponse(200, true, url, body = json)
            }
        }

        val wikiJs = assetFile("sample-repo/wikipedia-summary-1.0.0.js").readText(Charsets.UTF_8)
        val manifest = ExtensionManifest(
            id = MockLocalLlmEngine.WIKI_PLUGIN_ID,
            name = "Wikipedia Summary",
            version = "1.0.0",
            tier = ExtensionTier.TIER_1_JS,
            permissions = setOf(McpPermissions.NETWORK_HTTP),
        )
        val handler = QuickJsPluginHandler(
            manifest = manifest,
            jsSource = wikiJs,
            httpClient = fakeHttp,
            keyValueStore = InMemoryPluginKeyValueStore(),
            idleTimeoutMs = 60_000L,
        )

        try {
            val router = UnifiedMcpRouter()
            router.registerPlugin(handler)
            val loop = AgentLoop(MockLocalLlmEngine(), router)

            val first = loop.runTurn(emptyList(), "Wiki Kotlin")
            assertEquals(1, fetchCount)
            assertTrue(first.finalMessage.content.contains("Kotlin (programming language)"))
            assertTrue(first.finalMessage.content.contains("live via"))

            val second = loop.runTurn(emptyList(), "Wiki Kotlin")
            assertEquals(1, fetchCount)
            assertTrue(second.finalMessage.content.contains("cached via"))
        } finally {
            handler.dispose()
        }
    }
}
