package com.llmchat.mcp

import com.llmchat.mcp.llm.AgentLoop
import com.llmchat.mcp.llm.MockLocalLlmEngine
import com.llmchat.mcp.rag.HashedNgramEmbedder
import com.llmchat.mcp.rag.InMemoryRagVectorStore
import com.llmchat.mcp.rag.LocalRagEngine
import com.llmchat.mcp.rag.chunkText
import com.llmchat.mcp.rag.cosineSimilarity
import com.llmchat.mcp.router.UnifiedMcpRouter
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalRagEngineTest {

    @Test
    fun chunkTextSplitsLongDocumentWithOverlap() {
        val longText = List(40) { "Kotlin Multiplatform builds shared domain logic." }.joinToString(" ")
        val chunks = chunkText(longText, maxChunkChars = 200, overlapChars = 40)
        assertTrue(chunks.size >= 8)
        assertTrue(chunks.all { it.length <= 200 })
    }

    @Test
    fun cosineSimilarityRanksRelatedTextHigher() {
        val embedder = HashedNgramEmbedder()
        val q = embedder.embed("android bound service aidl ipc")
        val related = embedder.embed("Tier 2 Android AIDL bound service for process isolation")
        val unrelated = embedder.embed("chocolate cake baking oven temperature flour")

        val simRelated = cosineSimilarity(q, related)
        val simUnrelated = cosineSimilarity(q, unrelated)
        assertTrue(simRelated > simUnrelated, "Expected $simRelated > $simUnrelated")
    }

    @Test
    fun indexSearchListAndDeleteWorkThroughUnifiedRouterAndAgentLoop() = runTest {
        val store = InMemoryRagVectorStore()
        val rag = LocalRagEngine(store = store)
        val router = UnifiedMcpRouter()
        router.registerPlugin(rag)

        val loop = AgentLoop(MockLocalLlmEngine(), router)

        // Index two documents directly via router + one via AgentLoop.
        val index1 = router.callTool(
            LocalRagEngine.QUALIFIED_INDEX,
            buildJsonObject {
                put("docId", "arch-1")
                put("title", "MCP Architecture")
                put("text", "Unified MCP Router dispatches stateless JSON-RPC 2.0 to QuickJS Tier 1 and AIDL Tier 2.")
            },
        )
        assertFalse(index1.result.isError)

        val index2 = router.callTool(
            LocalRagEngine.QUALIFIED_INDEX,
            buildJsonObject {
                put("docId", "recipe-1")
                put("title", "Pasta Recipe")
                put("text", "Boil salted water and cook spaghetti with garlic olive oil and basil.")
            },
        )
        assertFalse(index2.result.isError)

        val noteTurn = loop.runTurn(emptyList(), "Remember QuickJS plugins auto-dispose after 30 seconds idle")
        assertTrue(noteTurn.finalMessage.content.contains("Indexed"))

        val listTurn = loop.runTurn(emptyList(), "list notes")
        assertTrue(listTurn.finalMessage.content.contains("MCP Architecture"))
        assertTrue(listTurn.finalMessage.content.contains("Pasta Recipe"))

        val searchTurn = loop.runTurn(emptyList(), "rag stateless JSON-RPC QuickJS")
        assertTrue(searchTurn.finalMessage.content.contains("MCP Architecture"))
        assertTrue(searchTurn.finalMessage.content.contains("score"))

        val deleteResult = router.callTool(
            "rag_delete_doc",
            buildJsonObject { put("docId", "recipe-1") },
        )
        assertTrue(deleteResult.result.text.contains("\"deleted\":true"))
        assertEquals(2, store.listDocuments().size)
    }

    @Test
    fun ragToolsEnforcePermissionsWhenNotGranted() = runTest {
        val router = UnifiedMcpRouter()
        router.registerPlugin(LocalRagEngine(InMemoryRagVectorStore()), grantedPermissions = emptySet())
        val denied = router.callTool(
            LocalRagEngine.QUALIFIED_SEARCH,
            buildJsonObject { put("query", "hello") },
        )
        assertTrue(denied.result.isError)
        assertTrue(denied.trace.responseJson.contains("-32001"))
    }
}
