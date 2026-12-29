package com.llmchat.app.models

import android.content.Context
import com.llmchat.mcp.models.CuratedHuggingFaceModels
import com.llmchat.mcp.models.DownloadStatus
import com.llmchat.mcp.models.HuggingFaceModelSpec
import com.llmchat.mcp.models.LocalModelEntry
import com.llmchat.mcp.models.ModelDownloadState
import com.llmchat.mcp.models.ModelSource
import com.llmchat.mcp.protocol.DefaultJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * Persistent local registry for:
 * - Active selected LLM model ID
 * - GGUF models imported from device storage (SAF `content://` URIs)
 * - Custom Hugging Face model URLs added by the user
 * - Download manager state snapshots (`PAUSED`, `COMPLETED`, `FAILED`, `.part` byte counts, ETag)
 */
class AndroidModelStore(
    private val context: Context,
) {
    private val prefs by lazy {
        context.getSharedPreferences("llm_model_store", Context.MODE_PRIVATE)
    }

    val modelsDir: File by lazy {
        val base = context.getExternalFilesDir("models") ?: File(context.filesDir, "models")
        base.apply { mkdirs() }
    }

    fun getSelectedModelId(): String =
        prefs.getString(KEY_SELECTED_MODEL, null) ?: CuratedHuggingFaceModels.MOCK_MODEL_ID

    fun setSelectedModelId(modelId: String) {
        prefs.edit().putString(KEY_SELECTED_MODEL, modelId).apply()
    }

    suspend fun loadImportedModels(): List<LocalModelEntry> = withContext(Dispatchers.IO) {
        val raw = prefs.getString(KEY_IMPORTED_MODELS, null) ?: return@withContext emptyList()
        runCatching {
            DefaultJson.parseToJsonElement(raw).jsonArray.map { elem ->
                val obj = elem.jsonObject
                LocalModelEntry(
                    id = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    source = ModelSource.LOCAL_STORAGE,
                    uriOrPath = obj["uri"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    sizeBytes = obj["sizeBytes"]?.jsonPrimitive?.longOrNull ?: 0L,
                    quantization = obj["quantization"]?.jsonPrimitive?.contentOrNull ?: "GGUF",
                    parametersLabel = obj["parametersLabel"]?.jsonPrimitive?.contentOrNull ?: "Local",
                    contextLength = obj["contextLength"]?.jsonPrimitive?.intOrNull ?: 4096,
                )
            }
        }.getOrDefault(emptyList())
    }

    suspend fun saveImportedModels(entries: List<LocalModelEntry>) = withContext(Dispatchers.IO) {
        val arr = buildJsonArray {
            entries.forEach { e ->
                add(
                    buildJsonObject {
                        put("id", e.id)
                        put("name", e.name)
                        put("uri", e.uriOrPath)
                        put("sizeBytes", e.sizeBytes)
                        put("quantization", e.quantization)
                        put("parametersLabel", e.parametersLabel)
                        put("contextLength", e.contextLength)
                    }
                )
            }
        }
        prefs.edit().putString(KEY_IMPORTED_MODELS, arr.toString()).apply()
    }

    suspend fun loadCustomSpecs(): List<HuggingFaceModelSpec> = withContext(Dispatchers.IO) {
        val raw = prefs.getString(KEY_CUSTOM_SPECS, null) ?: return@withContext emptyList()
        runCatching {
            DefaultJson.parseToJsonElement(raw).jsonArray.map { elem ->
                val obj = elem.jsonObject
                HuggingFaceModelSpec(
                    id = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    repoId = obj["repoId"]?.jsonPrimitive?.contentOrNull ?: "custom-url",
                    fileName = obj["fileName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    downloadUrl = obj["downloadUrl"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    quantization = obj["quantization"]?.jsonPrimitive?.contentOrNull ?: "GGUF",
                    parametersLabel = obj["parametersLabel"]?.jsonPrimitive?.contentOrNull ?: "Custom",
                    approxSizeBytes = obj["approxSizeBytes"]?.jsonPrimitive?.longOrNull ?: 0L,
                    recommendedRamGb = 4,
                    contextLength = 8192,
                    description = "Custom GGUF download URL.",
                )
            }
        }.getOrDefault(emptyList())
    }

    suspend fun saveCustomSpecs(specs: List<HuggingFaceModelSpec>) = withContext(Dispatchers.IO) {
        val arr = buildJsonArray {
            specs.forEach { s ->
                add(
                    buildJsonObject {
                        put("id", s.id)
                        put("name", s.name)
                        put("repoId", s.repoId)
                        put("fileName", s.fileName)
                        put("downloadUrl", s.downloadUrl)
                        put("quantization", s.quantization)
                        put("parametersLabel", s.parametersLabel)
                        put("approxSizeBytes", s.approxSizeBytes)
                    }
                )
            }
        }
        prefs.edit().putString(KEY_CUSTOM_SPECS, arr.toString()).apply()
    }

    suspend fun loadDownloadStates(): Map<String, ModelDownloadState> = withContext(Dispatchers.IO) {
        val raw = prefs.getString(KEY_DOWNLOAD_STATES, null) ?: return@withContext emptyMap()
        runCatching {
            DefaultJson.parseToJsonElement(raw).jsonArray.associate { elem ->
                val state = parseDownloadState(elem.jsonObject)
                // Reconcile state with real files on disk after restart!
                val reconciled = reconcileWithDisk(state)
                reconciled.modelId to reconciled
            }
        }.getOrDefault(emptyMap())
    }

    suspend fun saveDownloadStates(states: Map<String, ModelDownloadState>) = withContext(Dispatchers.IO) {
        val arr = buildJsonArray {
            states.values.forEach { s ->
                add(
                    buildJsonObject {
                        put("modelId", s.modelId)
                        put("fileName", s.fileName)
                        put("downloadUrl", s.downloadUrl)
                        // Never persist transient DOWNLOADING -> restore as PAUSED after process restart!
                        val persistedStatus = if (s.status == DownloadStatus.DOWNLOADING) {
                            DownloadStatus.PAUSED
                        } else {
                            s.status
                        }
                        put("status", persistedStatus.name)
                        put("downloadedBytes", s.downloadedBytes)
                        put("totalBytes", s.totalBytes)
                        s.localPath?.let { put("localPath", it) }
                        s.etag?.let { put("etag", it) }
                        s.errorMessage?.let { put("errorMessage", it) }
                    }
                )
            }
        }
        prefs.edit().putString(KEY_DOWNLOAD_STATES, arr.toString()).apply()
    }

    private fun parseDownloadState(obj: JsonObject): ModelDownloadState {
        val statusName = obj["status"]?.jsonPrimitive?.contentOrNull ?: DownloadStatus.NOT_STARTED.name
        val status = runCatching { DownloadStatus.valueOf(statusName) }.getOrDefault(DownloadStatus.NOT_STARTED)
        return ModelDownloadState(
            modelId = obj["modelId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            fileName = obj["fileName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            downloadUrl = obj["downloadUrl"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            status = status,
            downloadedBytes = obj["downloadedBytes"]?.jsonPrimitive?.longOrNull ?: 0L,
            totalBytes = obj["totalBytes"]?.jsonPrimitive?.longOrNull ?: 0L,
            localPath = obj["localPath"]?.jsonPrimitive?.contentOrNull,
            etag = obj["etag"]?.jsonPrimitive?.contentOrNull,
            errorMessage = obj["errorMessage"]?.jsonPrimitive?.contentOrNull,
        )
    }

    private fun reconcileWithDisk(state: ModelDownloadState): ModelDownloadState {
        val finalFile = File(modelsDir, state.fileName)
        val partFile = File(modelsDir, "${state.fileName}.part")
        return when {
            finalFile.exists() && finalFile.length() > 0L -> state.copy(
                status = DownloadStatus.COMPLETED,
                downloadedBytes = finalFile.length(),
                totalBytes = maxOf(state.totalBytes, finalFile.length()),
                localPath = finalFile.absolutePath,
                errorMessage = null,
            )
            partFile.exists() && partFile.length() > 0L -> state.copy(
                status = DownloadStatus.PAUSED,
                downloadedBytes = partFile.length(),
                localPath = null,
            )
            state.status == DownloadStatus.COMPLETED -> state.copy(
                status = DownloadStatus.NOT_STARTED,
                downloadedBytes = 0L,
                localPath = null,
            )
            else -> state
        }
    }

    companion object {
        private const val KEY_SELECTED_MODEL = "selected_model_id_v1"
        private const val KEY_IMPORTED_MODELS = "imported_models_v1"
        private const val KEY_CUSTOM_SPECS = "custom_specs_v1"
        private const val KEY_DOWNLOAD_STATES = "download_states_v1"
    }
}
