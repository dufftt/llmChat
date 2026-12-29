package com.llmchat.mcp

import com.llmchat.mcp.registry.ExtensionRepositoryIndex
import com.llmchat.mcp.registry.ExtensionTier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ExtensionRegistryTest {

    @Test
    fun parsesTier1AndTier2IndexJson() {
        val raw = """
            {
              "repoName": "Community MCP Extensions",
              "repoVersion": 1,
              "extensions": [
                {
                  "id": "ext.search.duckduckgo",
                  "name": "DuckDuckGo Search",
                  "version": "1.0.0",
                  "tier": "TIER_1_JS",
                  "downloadUrl": "https://example.com/plugins/ddg-search-1.0.0.js",
                  "sha256": "abc123",
                  "permissions": ["network:http"],
                  "description": "HTML search scraper for live web context."
                },
                {
                  "id": "ext.rag.sqlite",
                  "name": "Local SQLite RAG",
                  "version": "1.0.0",
                  "tier": "TIER_2_APK",
                  "packageName": "com.yourapp.ext.rag",
                  "downloadUrl": "https://example.com/apks/local-rag-1.0.0.apk",
                  "sha256": "def456",
                  "permissions": ["storage:read", "native:compute"],
                  "description": "Embedding generation and cosine similarity search."
                }
              ]
            }
        """.trimIndent()

        val index = ExtensionRepositoryIndex.parse(raw)
        assertEquals("Community MCP Extensions", index.repoName)
        assertEquals(1, index.repoVersion)
        assertEquals(2, index.extensions.size)

        val ddg = index.extensions[0]
        assertEquals("ext.search.duckduckgo", ddg.id)
        assertEquals(ExtensionTier.TIER_1_JS, ddg.tier)
        assertTrue("network:http" in ddg.permissions)

        val rag = index.extensions[1]
        assertEquals(ExtensionTier.TIER_2_APK, rag.tier)
        assertEquals("com.yourapp.ext.rag", rag.packageName)
        assertEquals(setOf("storage:read", "native:compute"), rag.permissions)
    }

    @Test
    fun rejectsUnknownTier() {
        val badJson = """
            {
              "repoName": "Bad Repo",
              "repoVersion": 1,
              "extensions": [
                { "id": "ext.bad", "tier": "TIER_99" }
              ]
            }
        """.trimIndent()

        assertFailsWith<IllegalStateException> {
            ExtensionRepositoryIndex.parse(badJson)
        }
    }
}
