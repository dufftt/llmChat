package com.llmchat.mcp

import com.llmchat.mcp.models.CuratedHuggingFaceModels
import com.llmchat.mcp.models.DownloadStatus
import com.llmchat.mcp.models.ModelDownloadState
import com.llmchat.mcp.models.formatBytes
import com.llmchat.mcp.models.formatEta
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LlmModelCatalogTest {

    @Test
    fun curatedCatalogContainsValidHuggingFaceGgufEntries() {
        val catalog = CuratedHuggingFaceModels.catalog
        assertTrue(catalog.isNotEmpty())
        assertEquals(catalog.size, catalog.map { it.id }.toSet().size)
        for (model in catalog) {
            assertTrue(model.downloadUrl.startsWith("https://huggingface.co/"))
            assertTrue(model.fileName.endsWith(".gguf", ignoreCase = true))
            assertTrue(model.approxSizeBytes > 0L)
        }
    }

    @Test
    fun customUrlParsesHuggingFaceFileAndValidatesExtension() {
        val spec = CuratedHuggingFaceModels.fromCustomUrl(
            "https://huggingface.co/bartowski/Test-Model-GGUF/resolve/main/Test-Model-Q4_K_M.gguf?download=true"
        )
        assertEquals("bartowski/Test-Model-GGUF", spec.repoId)
        assertEquals("Test-Model-Q4_K_M.gguf", spec.fileName)
        assertEquals("Q4_K_M", spec.quantization)

        assertFailsWith<IllegalArgumentException> {
            CuratedHuggingFaceModels.fromCustomUrl("https://huggingface.co/foo/bar/README.md")
        }
        assertFailsWith<IllegalArgumentException> {
            CuratedHuggingFaceModels.fromCustomUrl("file:///sdcard/model.gguf")
        }
    }

    @Test
    fun progressAndFormattingHelpersWork() {
        val state = ModelDownloadState(
            modelId = "m1",
            fileName = "m1.gguf",
            downloadUrl = "https://example.com/m1.gguf",
            status = DownloadStatus.DOWNLOADING,
            downloadedBytes = 250L,
            totalBytes = 1000L,
        )
        assertEquals(0.25f, state.progress)
        assertEquals("1.5 KB", formatBytes(1536))
        assertEquals("2.0 MB", formatBytes(2 * 1024 * 1024L))
        assertEquals("1m 35s", formatEta(95))
    }
}
