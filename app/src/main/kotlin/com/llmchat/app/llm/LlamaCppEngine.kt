package com.llmchat.app.llm

import android.content.ContentResolver
import android.net.Uri
import com.llmchat.mcp.llm.ChatMessage
import com.llmchat.mcp.llm.LlmEngine
import com.llmchat.mcp.llm.LlmTurnResult
import com.llmchat.mcp.llm.ToolCallPromptCodec
import com.llmchat.mcp.models.LocalModelEntry
import com.llmchat.mcp.protocol.ToolSchema
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.nehuatl.llamacpp.LlamaHelper
import java.io.File
import kotlin.coroutines.resume

sealed interface ModelLoadStatus {
    data object Idle : ModelLoadStatus
    data class Unloading(val modelName: String) : ModelLoadStatus
    data class Loading(val modelName: String) : ModelLoadStatus
    data class Ready(val modelId: String, val modelName: String) : ModelLoadStatus
    data class Error(val modelName: String, val message: String) : ModelLoadStatus
}

/**
 * Real on-device `llama.cpp` JNI engine powered by `io.github.ljcamargo:llamacpp-kotlin`.
 *
 * - Supports both `content://` SAF URIs and local `.gguf` file paths
 * - Automatically retries with `useMmap = true` if the FD-read path fails
 * - Streams partial tokens via [onToken] while collecting complete turns for [LlmEngine]
 * - Formats and parses `<tool_call>` JSON blocks so the Unified MCP Router works end-to-end
 */
class LlamaCppEngine(
    private val contentResolver: ContentResolver,
    private val onToken: (String) -> Unit = {},
) : LlmEngine {

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val events = MutableSharedFlow<LlamaHelper.LLMEvent>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val helper = LlamaHelper(
        contentResolver = contentResolver,
        scope = engineScope,
        sharedFlow = events,
    )

    private val mutex = Mutex()
    private var loadedModelId: String? = null
    private var loadedModelName: String = "Unloaded"
    private var callSeq = 0

    private val _loadStatus = MutableStateFlow<ModelLoadStatus>(ModelLoadStatus.Idle)
    val loadStatus: StateFlow<ModelLoadStatus> = _loadStatus.asStateFlow()

    override val modelName: String
        get() = loadedModelName

    val isReady: Boolean
        get() = _loadStatus.value is ModelLoadStatus.Ready

    suspend fun loadModel(entry: LocalModelEntry, contextLength: Int = DEFAULT_CTX_SIZE): Result<Unit> =
        mutex.withLock {
            if (loadedModelId == entry.id && _loadStatus.value is ModelLoadStatus.Ready) {
                return@withLock Result.success(Unit)
            }

            // Explicitly stop active generation and offload the previous model first to free RAM.
            if (loadedModelId != null) {
                val previousName = loadedModelName
                _loadStatus.value = ModelLoadStatus.Unloading(previousName)
                releaseLocked()
            }

            _loadStatus.value = ModelLoadStatus.Loading(entry.name)
            val uriString = resolveModelUri(entry.uriOrPath)
            val safeCtx = contextLength.coerceIn(512, MAX_MOBILE_CTX_SIZE)

            // Try FD-read (`useMmap = false`) first, then fallback to mmap (`useMmap = true`).
            val firstTry = loadAttempt(uriString, safeCtx, useMmap = false)
            val finalResult = if (firstTry.isSuccess) {
                firstTry
            } else {
                loadAttempt(uriString, safeCtx, useMmap = true)
            }

            if (finalResult.isSuccess) {
                loadedModelId = entry.id
                loadedModelName = entry.name
                _loadStatus.value = ModelLoadStatus.Ready(entry.id, entry.name)
                Result.success(Unit)
            } else {
                loadedModelId = null
                val reason = finalResult.exceptionOrNull()?.message ?: "Failed to load GGUF model"
                _loadStatus.value = ModelLoadStatus.Error(entry.name, reason)
                Result.failure(finalResult.exceptionOrNull() ?: IllegalStateException(reason))
            }
        }

    override suspend fun generate(
        messages: List<ChatMessage>,
        availableTools: List<ToolSchema>,
    ): LlmTurnResult = mutex.withLock {
        if (!isReady) {
            return@withLock LlmTurnResult.FinalText(
                "No GGUF model is loaded yet. Please select a downloaded or imported model on Home."
            )
        }

        val prompt = ToolCallPromptCodec.buildPrompt(messages, availableTools)
        val buffer = StringBuilder()

        val collectorJob = engineScope.launch {
            events.collect { event ->
                if (event is LlamaHelper.LLMEvent.Ongoing) {
                    buffer.append(event.word)
                    // Avoid flashing raw `<tool_call>` XML or bare tool-call JSON while streaming.
                    val partial = buffer.toString()
                    val looksLikeToolCall = partial.contains("<tool_call>", ignoreCase = true) ||
                        (partial.trimStart().startsWith("{") && partial.contains("\"name\""))
                    if (!looksLikeToolCall) {
                        onToken(event.word)
                    }
                }
            }
        }

        val terminal = try {
            helper.predict(prompt = prompt, partialCompletion = true)
            events.first { it is LlamaHelper.LLMEvent.Done || it is LlamaHelper.LLMEvent.Error }
        } finally {
            collectorJob.cancel()
        }

        when (terminal) {
            is LlamaHelper.LLMEvent.Done -> {
                callSeq += 1
                val raw = terminal.fullText.ifBlank { buffer.toString() }
                ToolCallPromptCodec.parseResponse(raw, callIdPrefix = "llama-$callSeq")
            }
            is LlamaHelper.LLMEvent.Error -> {
                LlmTurnResult.FinalText("llama.cpp error: ${terminal.message}")
            }
            else -> LlmTurnResult.FinalText(buffer.toString())
        }
    }

    fun stopGeneration() {
        runCatching { helper.stopPrediction() }
    }

    fun unload() {
        releaseLocked()
        _loadStatus.value = ModelLoadStatus.Idle
    }

    private fun releaseLocked() {
        runCatching { helper.abort() }
        runCatching { helper.release() }
        loadedModelId = null
        loadedModelName = "Unloaded"
    }

    private suspend fun loadAttempt(
        uriString: String,
        contextLength: Int,
        useMmap: Boolean,
    ): Result<Unit> = suspendCancellableCoroutine { cont ->
        helper.load(
            path = uriString,
            contextLength = contextLength,
            useMmap = useMmap,
            loaded = {
                if (cont.isActive) cont.resume(Result.success(Unit))
            },
            failed = { reason ->
                if (cont.isActive) cont.resume(Result.failure(IllegalStateException(reason)))
            },
        )
    }

    private fun resolveModelUri(uriOrPath: String): String {
        return when {
            uriOrPath.startsWith("content://") -> uriOrPath
            uriOrPath.startsWith("file://") -> uriOrPath
            else -> Uri.fromFile(File(uriOrPath)).toString()
        }
    }

    companion object {
        const val DEFAULT_CTX_SIZE = 2048
        const val MAX_MOBILE_CTX_SIZE = 4096
    }
}
