package com.llmchat.app.models

import com.llmchat.mcp.models.DownloadStatus
import com.llmchat.mcp.models.HuggingFaceModelSpec
import com.llmchat.mcp.models.ModelDownloadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates multiple resumable GGUF downloads (Start, Pause, Resume, Cancel/Stop,
 * Retry, Delete) and persists snapshots through [AndroidModelStore].
 */
class ModelDownloadManager(
    private val store: AndroidModelStore,
    private val scope: CoroutineScope,
    private val downloader: ResumableFileDownloader = ResumableFileDownloader(),
) {
    private val _states = MutableStateFlow<Map<String, ModelDownloadState>>(emptyMap())
    val states: StateFlow<Map<String, ModelDownloadState>> = _states.asStateFlow()

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()

    suspend fun initialize() {
        _states.value = store.loadDownloadStates()
    }

    fun startOrResume(spec: HuggingFaceModelSpec) {
        if (activeJobs[spec.id]?.isActive == true) return

        val existing = _states.value[spec.id]
        val cancelFlag = AtomicBoolean(false)
        cancelFlags[spec.id] = cancelFlag

        updateState(
            ModelDownloadState(
                modelId = spec.id,
                fileName = spec.fileName,
                downloadUrl = spec.downloadUrl,
                status = DownloadStatus.DOWNLOADING,
                downloadedBytes = existing?.downloadedBytes ?: 0L,
                totalBytes = existing?.totalBytes?.takeIf { it > 0L } ?: spec.approxSizeBytes,
                etag = existing?.etag,
                errorMessage = null,
            )
        )

        val job = scope.launch {
            try {
                val outcome = downloader.download(
                    url = spec.downloadUrl,
                    targetDir = store.modelsDir,
                    fileName = spec.fileName,
                    expectedTotalBytes = spec.approxSizeBytes,
                    knownEtag = existing?.etag,
                    isCancelRequested = { cancelFlag.get() },
                    onProgress = { progress ->
                        _states.update { current ->
                            val prev = current[spec.id] ?: return@update current
                            if (prev.status != DownloadStatus.DOWNLOADING) return@update current
                            current + (
                                spec.id to prev.copy(
                                    downloadedBytes = progress.downloadedBytes,
                                    totalBytes = if (progress.totalBytes > 0L) progress.totalBytes else prev.totalBytes,
                                    speedBytesPerSec = progress.speedBytesPerSec,
                                    etaSeconds = progress.etaSeconds,
                                    etag = progress.etag,
                                )
                            )
                        }
                    },
                )

                when (outcome) {
                    is DownloadOutcome.Completed -> {
                        updateState(
                            ModelDownloadState(
                                modelId = spec.id,
                                fileName = spec.fileName,
                                downloadUrl = spec.downloadUrl,
                                status = DownloadStatus.COMPLETED,
                                downloadedBytes = outcome.totalBytes,
                                totalBytes = outcome.totalBytes,
                                localPath = outcome.finalFile.absolutePath,
                                etag = outcome.etag,
                            )
                        )
                    }
                    is DownloadOutcome.Paused -> {
                        updateState(
                            ModelDownloadState(
                                modelId = spec.id,
                                fileName = spec.fileName,
                                downloadUrl = spec.downloadUrl,
                                status = DownloadStatus.PAUSED,
                                downloadedBytes = outcome.downloadedBytes,
                                totalBytes = outcome.totalBytes,
                                etag = outcome.etag,
                            )
                        )
                    }
                    is DownloadOutcome.Cancelled -> {
                        updateState(
                            ModelDownloadState(
                                modelId = spec.id,
                                fileName = spec.fileName,
                                downloadUrl = spec.downloadUrl,
                                status = DownloadStatus.CANCELLED,
                                downloadedBytes = 0L,
                                totalBytes = spec.approxSizeBytes,
                            )
                        )
                    }
                }
            } catch (t: Throwable) {
                val partLen = File(store.modelsDir, "${spec.fileName}.part").takeIf { it.exists() }?.length() ?: 0L
                val prev = _states.value[spec.id]
                updateState(
                    ModelDownloadState(
                        modelId = spec.id,
                        fileName = spec.fileName,
                        downloadUrl = spec.downloadUrl,
                        status = if (cancelFlag.get()) DownloadStatus.CANCELLED else DownloadStatus.FAILED,
                        downloadedBytes = if (cancelFlag.get()) 0L else partLen,
                        totalBytes = prev?.totalBytes ?: spec.approxSizeBytes,
                        etag = prev?.etag,
                        errorMessage = if (cancelFlag.get()) null else (t.message ?: "Download failed"),
                    )
                )
            } finally {
                activeJobs.remove(spec.id)
                cancelFlags.remove(spec.id)
                persistSnapshot()
            }
        }
        activeJobs[spec.id] = job
    }

    fun pause(modelId: String) {
        val job = activeJobs[modelId]
        if (job != null && job.isActive) {
            job.cancel()
        } else {
            val prev = _states.value[modelId] ?: return
            if (prev.status == DownloadStatus.DOWNLOADING) {
                updateState(prev.copy(status = DownloadStatus.PAUSED, speedBytesPerSec = 0L, etaSeconds = null))
                scope.launch { persistSnapshot() }
            }
        }
    }

    fun cancelAndStop(modelId: String) {
        val flag = cancelFlags[modelId]
        val job = activeJobs[modelId]
        if (flag != null && job != null && job.isActive) {
            flag.set(true)
            // Stream loop checks flag immediately; if blocked, wait briefly isn't needed — UI updates cleanly.
            val prev = _states.value[modelId]
            if (prev != null) {
                updateState(prev.copy(status = DownloadStatus.CANCELLED, downloadedBytes = 0L, speedBytesPerSec = 0L, etaSeconds = null))
            }
        } else {
            val prev = _states.value[modelId] ?: return
            val partFile = File(store.modelsDir, "${prev.fileName}.part")
            if (partFile.exists()) partFile.delete()
            updateState(
                prev.copy(
                    status = DownloadStatus.NOT_STARTED,
                    downloadedBytes = 0L,
                    speedBytesPerSec = 0L,
                    etaSeconds = null,
                    errorMessage = null,
                )
            )
            scope.launch { persistSnapshot() }
        }
    }

    fun deleteDownloadedModel(modelId: String) {
        cancelAndStop(modelId)
        val prev = _states.value[modelId] ?: return
        val finalFile = File(store.modelsDir, prev.fileName)
        if (finalFile.exists()) finalFile.delete()
        val partFile = File(store.modelsDir, "${prev.fileName}.part")
        if (partFile.exists()) partFile.delete()
        _states.update { it - modelId }
        scope.launch { persistSnapshot() }
    }

    fun pauseAll() {
        activeJobs.keys.toList().forEach { pause(it) }
    }

    private fun updateState(state: ModelDownloadState) {
        _states.update { it + (state.modelId to state) }
    }

    private suspend fun persistSnapshot() {
        store.saveDownloadStates(_states.value)
    }
}
