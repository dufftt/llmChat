package com.llmchat.app.models

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class ResumableFileDownloaderTest {

    private lateinit var serverSocket: ServerSocket
    private lateinit var serverThread: Thread
    private val running = AtomicBoolean(true)

    private lateinit var tempDir: File
    private lateinit var payload: ByteArray
    private val lastRangeHeader = AtomicReference<String?>(null)
    private var baseUrl: String = ""

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("gguf-dl-test").toFile()
        payload = ByteArray(256 * 1024) { (it % 251).toByte() }
        lastRangeHeader.set(null)
        running.set(true)

        serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        baseUrl = "http://127.0.0.1:${serverSocket.localPort}"

        serverThread = thread(isDaemon = true) {
            while (running.get()) {
                val socket = runCatching { serverSocket.accept() }.getOrNull() ?: break
                runCatching { handleSocket(socket) }
            }
        }
    }

    @After
    fun tearDown() {
        running.set(false)
        runCatching { serverSocket.close() }
        runCatching { serverThread.join(1_000) }
        tempDir.deleteRecursively()
    }

    private fun handleSocket(socket: java.net.Socket) {
        socket.use { s ->
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val path = requestLine.split(" ").getOrNull(1).orEmpty()

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            val out = s.getOutputStream()
            when (path) {
                "/redirect.gguf" -> {
                    val resp = buildString {
                        append("HTTP/1.1 302 Found\r\n")
                        append("Location: $baseUrl/model.gguf\r\n")
                        append("Content-Length: 0\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    out.write(resp.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
                "/no-range.gguf" -> {
                    lastRangeHeader.set(headers["range"])
                    val header = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Length: ${payload.size}\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    out.write(header.toByteArray(Charsets.UTF_8))
                    out.write(payload)
                    out.flush()
                }
                "/model.gguf" -> {
                    val range = headers["range"]
                    lastRangeHeader.set(range)
                    if (range != null && range.startsWith("bytes=")) {
                        val start = range.removePrefix("bytes=").substringBefore('-').toInt()
                        if (start >= payload.size) {
                            val header = buildString {
                                append("HTTP/1.1 416 Range Not Satisfiable\r\n")
                                append("Content-Range: bytes */${payload.size}\r\n")
                                append("ETag: \"etag-v1\"\r\n")
                                append("Content-Length: 0\r\n")
                                append("Connection: close\r\n\r\n")
                            }
                            out.write(header.toByteArray(Charsets.UTF_8))
                            out.flush()
                            return
                        }
                        val slice = payload.copyOfRange(start, payload.size)
                        val header = buildString {
                            append("HTTP/1.1 206 Partial Content\r\n")
                            append("Content-Range: bytes $start-${payload.size - 1}/${payload.size}\r\n")
                            append("ETag: \"etag-v1\"\r\n")
                            append("Content-Length: ${slice.size}\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(header.toByteArray(Charsets.UTF_8))
                        out.write(slice)
                        out.flush()
                    } else {
                        val header = buildString {
                            append("HTTP/1.1 200 OK\r\n")
                            append("ETag: \"etag-v1\"\r\n")
                            append("Content-Length: ${payload.size}\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(header.toByteArray(Charsets.UTF_8))
                        out.write(payload)
                        out.flush()
                    }
                }
            }
        }
    }

    @Test
    fun resumesPartialDownloadAcrossRedirectWithByteIntegrity() = runBlocking {
        val partFile = File(tempDir, "test.gguf.part")
        val split = 100_000
        partFile.writeBytes(payload.copyOfRange(0, split))

        val downloader = ResumableFileDownloader(progressIntervalMs = 0L)
        val outcome = downloader.download(
            url = "$baseUrl/redirect.gguf",
            targetDir = tempDir,
            fileName = "test.gguf",
            knownEtag = "\"etag-v1\"",
        )

        assertTrue(outcome is DownloadOutcome.Completed)
        assertEquals("bytes=$split-", lastRangeHeader.get())
        val finalFile = File(tempDir, "test.gguf")
        assertTrue(finalFile.exists())
        assertFalse(partFile.exists())
        assertArrayEquals(payload, finalFile.readBytes())
    }

    @Test
    fun restartsCleanlyWhenServerIgnoresRangeWith200() = runBlocking {
        val partFile = File(tempDir, "norange.gguf.part")
        partFile.writeBytes(ByteArray(50_000) { 99 })

        val downloader = ResumableFileDownloader(progressIntervalMs = 0L)
        val outcome = downloader.download(
            url = "$baseUrl/no-range.gguf",
            targetDir = tempDir,
            fileName = "norange.gguf",
        )

        assertTrue(outcome is DownloadOutcome.Completed)
        val finalFile = File(tempDir, "norange.gguf")
        assertEquals(payload.size.toLong(), finalFile.length())
        assertArrayEquals(payload, finalFile.readBytes())
    }

    @Test
    fun cancelDeletesPartialFile() = runBlocking {
        val partFile = File(tempDir, "cancel.gguf.part")
        partFile.writeBytes(ByteArray(10_000) { 1 })

        val downloader = ResumableFileDownloader(bufferSizeBytes = 1024)
        val outcome = downloader.download(
            url = "$baseUrl/model.gguf",
            targetDir = tempDir,
            fileName = "cancel.gguf",
            isCancelRequested = { true },
        )

        assertTrue(outcome is DownloadOutcome.Cancelled)
        assertFalse(partFile.exists())
        assertFalse(File(tempDir, "cancel.gguf").exists())
    }

    @Test
    fun http416FinalizesAlreadyCompletePartFile() = runBlocking {
        val partFile = File(tempDir, "done.gguf.part")
        partFile.writeBytes(payload)

        val downloader = ResumableFileDownloader()
        val outcome = downloader.download(
            url = "$baseUrl/model.gguf",
            targetDir = tempDir,
            fileName = "done.gguf",
        )

        assertTrue(outcome is DownloadOutcome.Completed)
        assertFalse(partFile.exists())
        assertArrayEquals(payload, File(tempDir, "done.gguf").readBytes())
    }
}
