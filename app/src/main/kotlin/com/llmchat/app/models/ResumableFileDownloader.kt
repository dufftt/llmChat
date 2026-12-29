package com.llmchat.app.models

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI

data class DownloadProgressUpdate(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long?,
    val etag: String?,
)

sealed interface DownloadOutcome {
    data class Completed(val finalFile: File, val totalBytes: Long, val etag: String?) : DownloadOutcome
    data class Paused(val downloadedBytes: Long, val totalBytes: Long, val etag: String?) : DownloadOutcome
    data class Cancelled(val deletedBytes: Long) : DownloadOutcome
}

/**
 * Streaming HTTP downloader with full resume support:
 * - Sends `Range: bytes=<offset>-` and optional `If-Range: <etag>`
 * - Manually follows 301/302/303/307/308 redirects (critical for Hugging Face CDN!)
 * - Appends on `206 Partial Content`, restarts cleanly on `200 OK`
 * - Writes to `<file>.part` and atomically renames to `<file>` upon completion
 * - Supports cooperative pause (keeps `.part`) and cancel (deletes `.part`)
 */
class ResumableFileDownloader(
    private val connectTimeoutMs: Int = 20_000,
    private val readTimeoutMs: Int = 30_000,
    private val maxRedirects: Int = 8,
    private val bufferSizeBytes: Int = 64 * 1024,
    private val progressIntervalMs: Long = 250L,
) {
    suspend fun download(
        url: String,
        targetDir: File,
        fileName: String,
        expectedTotalBytes: Long = 0L,
        knownEtag: String? = null,
        isCancelRequested: () -> Boolean = { false },
        onProgress: (DownloadProgressUpdate) -> Unit = {},
    ): DownloadOutcome = withContext(Dispatchers.IO) {
        targetDir.mkdirs()
        val finalFile = File(targetDir, fileName)
        val partFile = File(targetDir, "$fileName.part")

        var existingBytes = if (partFile.exists()) partFile.length() else 0L
        var activeConnection: HttpURLConnection? = null

        try {
            val conn = openWithRedirects(
                initialUrl = url,
                rangeStart = existingBytes,
                knownEtag = knownEtag,
            )
            activeConnection = conn

            val code = conn.responseCode
            val etag = conn.getHeaderField("ETag")?.takeIf { it.isNotBlank() } ?: knownEtag

            // Handle 416: server says our `.part` is already at/beyond EOF -> verify & finalize.
            if (code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L) {
                // Append cleanly
            } else if (code == HttpURLConnection.HTTP_OK) {
                // Server ignored Range or file changed -> restart cleanly from byte 0.
                existingBytes = 0L
                if (partFile.exists()) partFile.delete()
            } else if (code == 416) {
                val contentRange = conn.getHeaderField("Content-Range")
                val remoteTotal = parseTotalFromContentRange(contentRange) ?: existingBytes
                if (existingBytes >= remoteTotal && remoteTotal > 0L) {
                    finalizeFile(partFile, finalFile)
                    return@withContext DownloadOutcome.Completed(finalFile, remoteTotal, etag)
                }
                throw IllegalStateException("Server returned HTTP 416 Range Not Satisfiable (local=$existingBytes, remote=$remoteTotal)")
            } else {
                throw IllegalStateException("Download failed with HTTP $code")
            }

            val contentRangeTotal = parseTotalFromContentRange(conn.getHeaderField("Content-Range"))
            val contentLength = conn.contentLengthLong
            val totalBytes = when {
                contentRangeTotal != null && contentRangeTotal > 0L -> contentRangeTotal
                code == HttpURLConnection.HTTP_PARTIAL && contentLength > 0L -> existingBytes + contentLength
                code == HttpURLConnection.HTTP_OK && contentLength > 0L -> contentLength
                expectedTotalBytes > 0L -> expectedTotalBytes
                else -> 0L
            }

            var downloaded = existingBytes
            var windowBytes = 0L
            var windowStartMs = System.currentTimeMillis()
            var smoothedSpeed = 0L

            onProgress(
                DownloadProgressUpdate(
                    downloadedBytes = downloaded,
                    totalBytes = totalBytes,
                    speedBytesPerSec = 0L,
                    etaSeconds = null,
                    etag = etag,
                )
            )

            val buffer = ByteArray(bufferSizeBytes)
            val appendMode = (code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L)

            conn.inputStream.use { input ->
                FileOutputStream(partFile, appendMode).use { output ->
                    while (true) {
                        if (isCancelRequested()) {
                            output.flush()
                            val deleted = partFile.length()
                            partFile.delete()
                            return@withContext DownloadOutcome.Cancelled(deleted)
                        }
                        try {
                            currentCoroutineContext().ensureActive()
                        } catch (_: CancellationException) {
                            output.flush()
                            return@withContext DownloadOutcome.Paused(downloaded, totalBytes, etag)
                        }

                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        windowBytes += read

                        val now = System.currentTimeMillis()
                        val elapsed = now - windowStartMs
                        if (elapsed >= progressIntervalMs) {
                            val instantSpeed = (windowBytes * 1000L) / elapsed.coerceAtLeast(1L)
                            smoothedSpeed = if (smoothedSpeed == 0L) {
                                instantSpeed
                            } else {
                                (smoothedSpeed * 7L + instantSpeed * 3L) / 10L
                            }
                            val eta = if (totalBytes > downloaded && smoothedSpeed > 0L) {
                                (totalBytes - downloaded) / smoothedSpeed
                            } else {
                                null
                            }
                            onProgress(
                                DownloadProgressUpdate(
                                    downloadedBytes = downloaded,
                                    totalBytes = totalBytes,
                                    speedBytesPerSec = smoothedSpeed,
                                    etaSeconds = eta,
                                    etag = etag,
                                )
                            )
                            windowBytes = 0L
                            windowStartMs = now
                        }
                    }
                    output.flush()
                }
            }

            if (isCancelRequested()) {
                val deleted = partFile.length()
                partFile.delete()
                return@withContext DownloadOutcome.Cancelled(deleted)
            }

            if (totalBytes > 0L && downloaded < totalBytes) {
                throw IllegalStateException("Connection ended early ($downloaded / $totalBytes bytes)")
            }

            finalizeFile(partFile, finalFile)
            val finalSize = finalFile.length()
            onProgress(
                DownloadProgressUpdate(
                    downloadedBytes = finalSize,
                    totalBytes = if (totalBytes > 0L) totalBytes else finalSize,
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    etag = etag,
                )
            )
            DownloadOutcome.Completed(finalFile, finalSize, etag)
        } finally {
            activeConnection?.disconnect()
        }
    }

    private fun openWithRedirects(
        initialUrl: String,
        rangeStart: Long,
        knownEtag: String?,
    ): HttpURLConnection {
        var currentUrl = initialUrl
        var redirects = 0

        while (redirects <= maxRedirects) {
            val conn = (URI(currentUrl).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false // Preserve Range across cross-domain HF CDN redirects!
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                useCaches = false
                setRequestProperty("Accept-Encoding", "identity") // Ensure accurate byte lengths
                setRequestProperty("User-Agent", "LocalLlmChat-Android/1.0")
                if (rangeStart > 0L) {
                    setRequestProperty("Range", "bytes=$rangeStart-")
                    if (!knownEtag.isNullOrBlank()) {
                        setRequestProperty("If-Range", knownEtag)
                    }
                }
            }

            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirect HTTP $code missing Location header")
                }
                currentUrl = URI(currentUrl).resolve(location).toString()
                redirects += 1
                continue
            }
            return conn
        }
        throw IllegalStateException("Too many redirects (>$maxRedirects) downloading $initialUrl")
    }

    private fun parseTotalFromContentRange(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        // Format: "bytes 100-999/1000" or "bytes */1000"
        val totalPart = header.substringAfter('/', missingDelimiterValue = "").trim()
        return if (totalPart == "*" || totalPart.isEmpty()) null else totalPart.toLongOrNull()
    }

    private fun finalizeFile(partFile: File, finalFile: File) {
        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            partFile.copyTo(finalFile, overwrite = true)
            partFile.delete()
        }
    }
}
