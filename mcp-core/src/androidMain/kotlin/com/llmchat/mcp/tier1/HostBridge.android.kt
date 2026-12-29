package com.llmchat.mcp.tier1

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.net.HttpURLConnection
import java.net.URI

class AndroidHttpUrlConnectionClient : HostHttpClient {
    override suspend fun fetch(url: String, options: HttpFetchOptions): HttpFetchResponse =
        withContext(Dispatchers.IO) {
            val connection = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = options.method.uppercase()
                connectTimeout = options.timeoutMs.toInt().coerceIn(1_000, 30_000)
                readTimeout = options.timeoutMs.toInt().coerceIn(1_000, 30_000)
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("Accept", "*/*")
                options.headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }

            try {
                val body = options.body
                if (body != null && options.method.uppercase() in setOf("POST", "PUT", "PATCH")) {
                    connection.doOutput = true
                    BufferedOutputStream(connection.outputStream).use { out ->
                        out.write(body.encodeToByteArray())
                        out.flush()
                    }
                }

                val status = connection.responseCode
                val stream = if (status in 200..399) connection.inputStream else connection.errorStream
                val responseBody = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                val headers = buildMap {
                    connection.headerFields.forEach { (key, values) ->
                        if (key != null && values.isNotEmpty()) {
                            put(key.lowercase(), values.joinToString(", "))
                        }
                    }
                }
                HttpFetchResponse(
                    status = status,
                    ok = status in 200..299,
                    url = connection.url?.toString() ?: url,
                    headers = headers,
                    body = responseBody,
                )
            } finally {
                connection.disconnect()
            }
        }
}

actual fun createDefaultHttpClient(): HostHttpClient = AndroidHttpUrlConnectionClient()
