package com.llmchat.mcp.models

enum class ModelSource(val label: String) {
    BUILTIN_MOCK("Built-in Mock"),
    LOCAL_STORAGE("Imported File"),
    HUGGING_FACE("Hugging Face"),
}

enum class DownloadStatus {
    NOT_STARTED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED,
}

data class HuggingFaceModelSpec(
    val id: String,
    val name: String,
    val repoId: String,
    val fileName: String,
    val downloadUrl: String,
    val quantization: String,
    val parametersLabel: String,
    val approxSizeBytes: Long,
    val recommendedRamGb: Int,
    val contextLength: Int,
    val description: String,
    val supportsTools: Boolean = true,
)

data class LocalModelEntry(
    val id: String,
    val name: String,
    val source: ModelSource,
    val uriOrPath: String,
    val sizeBytes: Long,
    val quantization: String = "",
    val parametersLabel: String = "",
    val contextLength: Int = 4096,
    val supportsTools: Boolean = true,
)

data class ModelDownloadState(
    val modelId: String,
    val fileName: String,
    val downloadUrl: String,
    val status: DownloadStatus = DownloadStatus.NOT_STARTED,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long? = null,
    val localPath: String? = null,
    val etag: String? = null,
    val errorMessage: String? = null,
) {
    val progress: Float
        get() = if (totalBytes > 0L) {
            (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}

object CuratedHuggingFaceModels {
    const val MOCK_MODEL_ID = "builtin.mock.local"

    val builtInMockEntry = LocalModelEntry(
        id = MOCK_MODEL_ID,
        name = "Mock Local LLM (MCP Stub)",
        source = ModelSource.BUILTIN_MOCK,
        uriOrPath = "builtin://mock",
        sizeBytes = 0L,
        quantization = "STUB",
        parametersLabel = "0B",
        contextLength = 8192,
        supportsTools = true,
    )

    val catalog: List<HuggingFaceModelSpec> = listOf(
        HuggingFaceModelSpec(
            id = "hf.qwen25.0_5b.q4km",
            name = "Qwen 2.5 0.5B Instruct",
            repoId = "Qwen/Qwen2.5-0.5B-Instruct-GGUF",
            fileName = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
            quantization = "Q4_K_M",
            parametersLabel = "0.5B",
            approxSizeBytes = 491_000_000L,
            recommendedRamGb = 2,
            contextLength = 32768,
            description = "Ultra-fast starter model ideal for quick testing on any phone.",
        ),
        HuggingFaceModelSpec(
            id = "hf.qwen25.1_5b.q4km",
            name = "Qwen 2.5 1.5B Instruct",
            repoId = "Qwen/Qwen2.5-1.5B-Instruct-GGUF",
            fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
            quantization = "Q4_K_M",
            parametersLabel = "1.5B",
            approxSizeBytes = 1_120_000_000L,
            recommendedRamGb = 4,
            contextLength = 32768,
            description = "Strong balance of speed, tool-calling quality, and low RAM footprint.",
        ),
        HuggingFaceModelSpec(
            id = "hf.llama32.1b.q4km",
            name = "Llama 3.2 1B Instruct",
            repoId = "bartowski/Llama-3.2-1B-Instruct-GGUF",
            fileName = "Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            quantization = "Q4_K_M",
            parametersLabel = "1B",
            approxSizeBytes = 808_000_000L,
            recommendedRamGb = 3,
            contextLength = 131072,
            description = "Meta's compact on-device model tuned for mobile assistant chat.",
        ),
        HuggingFaceModelSpec(
            id = "hf.smollm2.1_7b.q4km",
            name = "SmolLM2 1.7B Instruct",
            repoId = "bartowski/SmolLM2-1.7B-Instruct-GGUF",
            fileName = "SmolLM2-1.7B-Instruct-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/SmolLM2-1.7B-Instruct-GGUF/resolve/main/SmolLM2-1.7B-Instruct-Q4_K_M.gguf",
            quantization = "Q4_K_M",
            parametersLabel = "1.7B",
            approxSizeBytes = 1_060_000_000L,
            recommendedRamGb = 4,
            contextLength = 8192,
            description = "Lightweight Hugging Face model with crisp everyday instruction following.",
        ),
        HuggingFaceModelSpec(
            id = "hf.llama32.3b.q4km",
            name = "Llama 3.2 3B Instruct",
            repoId = "bartowski/Llama-3.2-3B-Instruct-GGUF",
            fileName = "Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF/resolve/main/Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            quantization = "Q4_K_M",
            parametersLabel = "3B",
            approxSizeBytes = 2_020_000_000L,
            recommendedRamGb = 6,
            contextLength = 131072,
            description = "Higher reasoning accuracy for modern 6–8 GB RAM phones.",
        ),
        HuggingFaceModelSpec(
            id = "hf.qwen25.3b.q4km",
            name = "Qwen 2.5 3B Instruct",
            repoId = "Qwen/Qwen2.5-3B-Instruct-GGUF",
            fileName = "qwen2.5-3b-instruct-q4_k_m.gguf",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-3B-Instruct-GGUF/resolve/main/qwen2.5-3b-instruct-q4_k_m.gguf",
            quantization = "Q4_K_M",
            parametersLabel = "3B",
            approxSizeBytes = 2_100_000_000L,
            recommendedRamGb = 6,
            contextLength = 32768,
            description = "Reliable JSON/MCP tool calling and multilingual answers on device.",
        ),
        HuggingFaceModelSpec(
            id = "hf.gemma2.2b.q4km",
            name = "Gemma 2 2B IT",
            repoId = "bartowski/gemma-2-2b-it-GGUF",
            fileName = "gemma-2-2b-it-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/gemma-2-2b-it-GGUF/resolve/main/gemma-2-2b-it-Q4_K_M.gguf",
            quantization = "Q4_K_M",
            parametersLabel = "2B",
            approxSizeBytes = 1_710_000_000L,
            recommendedRamGb = 4,
            contextLength = 8192,
            description = "Google's compact 2B instruction model with strong summarization.",
        ),
        HuggingFaceModelSpec(
            id = "hf.phi35.mini.q4km",
            name = "Phi-3.5 Mini Instruct",
            repoId = "bartowski/Phi-3.5-mini-instruct-GGUF",
            fileName = "Phi-3.5-mini-instruct-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/Phi-3.5-mini-instruct-GGUF/resolve/main/Phi-3.5-mini-instruct-Q4_K_M.gguf",
            quantization = "Q4_K_M",
            parametersLabel = "3.8B",
            approxSizeBytes = 2_390_000_000L,
            recommendedRamGb = 6,
            contextLength = 131072,
            description = "Strong coding and reasoning quality for flagship phones (8 GB+ RAM).",
        ),
    )

    fun fromCustomUrl(rawUrl: String): HuggingFaceModelSpec {
        val url = rawUrl.trim()
        require(url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) {
            "Model URL must start with https:// or http://"
        }
        val cleanPath = url.substringBefore('?').substringBefore('#')
        val fileName = cleanPath.substringAfterLast('/').ifBlank { "custom-model.gguf" }
        require(fileName.endsWith(".gguf", ignoreCase = true)) {
            "Custom URL should point to a .gguf model file"
        }
        val repoHint = if ("huggingface.co/" in url) {
            url.substringAfter("huggingface.co/").split("/").take(2).joinToString("/")
        } else {
            "custom-url"
        }
        val safeId = "hf.custom.${url.hashCode().toUInt()}"
        val quant = Regex("Q[0-9]_[A-Za-z0-9_]+|F16|F32|IQ[0-9]_[A-Za-z0-9_]+", RegexOption.IGNORE_CASE)
            .find(fileName)?.value?.uppercase() ?: "GGUF"
        return HuggingFaceModelSpec(
            id = safeId,
            name = fileName.removeSuffix(".gguf").removeSuffix(".GGUF").replace('-', ' ').replace('_', ' '),
            repoId = repoHint,
            fileName = fileName,
            downloadUrl = url,
            quantization = quant,
            parametersLabel = "Custom",
            approxSizeBytes = 0L,
            recommendedRamGb = 4,
            contextLength = 8192,
            description = "Custom GGUF download URL.",
        )
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> "${formatOneDecimal(bytes / gb)} GB"
        bytes >= mb -> "${formatOneDecimal(bytes / mb)} MB"
        bytes >= kb -> "${formatOneDecimal(bytes / kb)} KB"
        else -> "$bytes B"
    }
}

fun formatEta(seconds: Long?): String {
    if (seconds == null || seconds < 0L) return ""
    val mins = seconds / 60
    val secs = seconds % 60
    return when {
        seconds >= 3600 -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
        mins > 0 -> "${mins}m ${secs}s"
        else -> "${secs}s"
    }
}

private fun formatOneDecimal(value: Double): String {
    val tenths = (value * 10.0).toLong()
    val whole = tenths / 10L
    val frac = tenths % 10L
    return "$whole.$frac"
}
