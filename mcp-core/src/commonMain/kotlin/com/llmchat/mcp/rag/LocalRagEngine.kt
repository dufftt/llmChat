package com.llmchat.mcp.rag

import com.llmchat.mcp.protocol.CachePolicy
import com.llmchat.mcp.protocol.CacheScope
import com.llmchat.mcp.protocol.JsonRpcError
import com.llmchat.mcp.protocol.JsonRpcRequest
import com.llmchat.mcp.protocol.JsonRpcResponse
import com.llmchat.mcp.protocol.McpSpec
import com.llmchat.mcp.protocol.ServerDiscovery
import com.llmchat.mcp.protocol.ToolCallResult
import com.llmchat.mcp.protocol.ToolSchema
import com.llmchat.mcp.protocol.ToolsListResult
import com.llmchat.mcp.registry.ExtensionManifest
import com.llmchat.mcp.registry.ExtensionTier
import com.llmchat.mcp.router.McpPluginHandler
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class RagChunk(
    val chunkId: String,
    val docId: String,
    val title: String,
    val text: String,
    val embedding: FloatArray,
)

data class RagDocumentSummary(
    val docId: String,
    val title: String,
    val chunkCount: Int,
)

data class RagSearchHit(
    val docId: String,
    val title: String,
    val text: String,
    val score: Float,
)

/**
 * Storage contract for RAG documents and chunk embeddings.
 * - `:ext-rag` implements this with Android `SQLiteOpenHelper` + float32 BLOBs.
 * - Tests use [InMemoryRagVectorStore].
 */
interface RagVectorStore {
    suspend fun upsertDocument(docId: String, title: String, chunks: List<RagChunk>)
    suspend fun getAllChunks(): List<RagChunk>
    suspend fun listDocuments(): List<RagDocumentSummary>
    suspend fun deleteDocument(docId: String): Boolean
}

class InMemoryRagVectorStore : RagVectorStore {
    private val docs = LinkedHashMap<String, Pair<String, List<RagChunk>>>()

    override suspend fun upsertDocument(docId: String, title: String, chunks: List<RagChunk>) {
        docs[docId] = title to chunks
    }

    override suspend fun getAllChunks(): List<RagChunk> =
        docs.values.flatMap { it.second }

    override suspend fun listDocuments(): List<RagDocumentSummary> =
        docs.entries.map { (id, pair) ->
            RagDocumentSummary(docId = id, title = pair.first, chunkCount = pair.second.size)
        }

    override suspend fun deleteDocument(docId: String): Boolean =
        docs.remove(docId) != null
}

/**
 * Swappable text embedding interface.
 * Default [HashedNgramEmbedder] runs pure Kotlin with zero native model weights;
 * a future `bge-small` ONNX / `llama.cpp` embedder can plug right in here.
 */
interface TextEmbedder {
    val modelName: String
    val dimensions: Int
    fun embed(text: String): FloatArray
}

class HashedNgramEmbedder(
    override val dimensions: Int = 256,
) : TextEmbedder {
    override val modelName: String = "hashed-ngram-v1 (lightweight fallback)"

    override fun embed(text: String): FloatArray {
        val vector = FloatArray(dimensions)
        val tokens = text.lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 2 }

        for (token in tokens) {
            // Word token gets higher weight than character trigrams.
            addFeature(vector, "w:$token", 2.0f)
            if (token.length >= 4) {
                for (i in 0..token.length - 3) {
                    addFeature(vector, "c:${token.substring(i, i + 3)}", 0.5f)
                }
            }
        }
        return l2Normalize(vector)
    }

    private fun addFeature(vector: FloatArray, feature: String, weight: Float) {
        val h = fnv1a32(feature)
        val bucket = (h and 0x7FFF_FFFF) % dimensions
        val sign = if ((h and 1) == 0) 1.0f else -1.0f
        vector[bucket] += sign * weight
    }

    private fun fnv1a32(value: String): Int {
        var hash = -0x7ee3623b // 0x811c9dc5
        for (ch in value) {
            hash = hash xor ch.code
            hash *= 0x01000193
        }
        return hash
    }
}

fun l2Normalize(vector: FloatArray): FloatArray {
    var sumSq = 0.0
    for (v in vector) sumSq += v * v
    val norm = sqrt(sumSq).toFloat()
    if (norm <= 1e-8f) return vector
    return FloatArray(vector.size) { vector[it] / norm }
}

fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
    val len = minOf(a.size, b.size)
    if (len == 0) return 0f
    var dot = 0.0
    var normA = 0.0
    var normB = 0.0
    for (i in 0 until len) {
        dot += a[i] * b[i]
        normA += a[i] * a[i]
        normB += b[i] * b[i]
    }
    val denom = sqrt(normA) * sqrt(normB)
    return if (denom <= 1e-8) 0f else (dot / denom).toFloat()
}

fun chunkText(text: String, maxChunkChars: Int = 360, overlapChars: Int = 60): List<String> {
    val clean = text.trim()
    if (clean.isEmpty()) return emptyList()
    if (clean.length <= maxChunkChars) return listOf(clean)

    val chunks = mutableListOf<String>()
    var start = 0
    while (start < clean.length) {
        var end = (start + maxChunkChars).coerceAtMost(clean.length)
        if (end < clean.length) {
            val spaceBreak = clean.lastIndexOf(' ', end)
            if (spaceBreak > start + maxChunkChars / 2) {
                end = spaceBreak
            }
        }
        val slice = clean.substring(start, end).trim()
        if (slice.isNotEmpty()) chunks += slice
        if (end >= clean.length) break
        start = (end - overlapChars).coerceAtLeast(start + 1)
    }
    return chunks
}

/**
 * Stateless MCP `2026-07-28` implementation for the Tier 2 Local SQLite RAG extension.
 */
class LocalRagEngine(
    private val store: RagVectorStore,
    private val embedder: TextEmbedder = HashedNgramEmbedder(),
) : McpPluginHandler {

    override val manifest: ExtensionManifest = ExtensionManifest(
        id = PLUGIN_ID,
        name = "Local SQLite RAG",
        version = "1.0.0",
        tier = ExtensionTier.TIER_2_APK,
        packageName = PACKAGE_NAME,
        permissions = setOf("storage:read", "native:compute"),
        description = "Local chunking, embeddings, and cosine similarity search over SQLite.",
    )

    override suspend fun handleJsonRpc(request: JsonRpcRequest): JsonRpcResponse {
        return when (request.method) {
            McpSpec.METHOD_SERVER_DISCOVER -> {
                val discovery = ServerDiscovery(
                    name = manifest.name,
                    version = manifest.version,
                    supportedProtocolVersions = listOf(McpSpec.PROTOCOL_VERSION),
                    requiredPermissions = manifest.permissions,
                    capabilities = buildJsonObject {
                        put("tools", buildJsonObject { put("listChanged", false) })
                        put("embedder", embedder.modelName)
                        put("dimensions", embedder.dimensions)
                    },
                )
                JsonRpcResponse.success(request.id, discovery.toJsonObject())
            }

            McpSpec.METHOD_TOOLS_LIST -> {
                val result = ToolsListResult(
                    tools = listOf(
                        ToolSchema(
                            name = TOOL_INDEX,
                            description = "Index a note or document into the local SQLite vector store.",
                            pluginId = PLUGIN_ID,
                            requiredPermissions = manifest.permissions,
                            inputSchema = buildJsonObject {
                                put("type", "object")
                                put("properties", buildJsonObject {
                                    put("docId", buildJsonObject { put("type", "string") })
                                    put("title", buildJsonObject { put("type", "string") })
                                    put("text", buildJsonObject { put("type", "string") })
                                })
                                put("required", buildJsonArray {
                                    add(JsonPrimitive("docId"))
                                    add(JsonPrimitive("text"))
                                })
                            },
                        ),
                        ToolSchema(
                            name = TOOL_SEARCH,
                            description = "Search indexed local notes using cosine similarity.",
                            pluginId = PLUGIN_ID,
                            requiredPermissions = manifest.permissions,
                            inputSchema = buildJsonObject {
                                put("type", "object")
                                put("properties", buildJsonObject {
                                    put("query", buildJsonObject { put("type", "string") })
                                    put("topK", buildJsonObject { put("type", "integer") })
                                })
                                put("required", buildJsonArray {
                                    add(JsonPrimitive("query"))
                                })
                            },
                        ),
                        ToolSchema(
                            name = TOOL_LIST_DOCS,
                            description = "List all documents stored in the local RAG database.",
                            pluginId = PLUGIN_ID,
                            requiredPermissions = manifest.permissions,
                            inputSchema = buildJsonObject {
                                put("type", "object")
                                put("properties", buildJsonObject { })
                            },
                        ),
                        ToolSchema(
                            name = TOOL_DELETE_DOC,
                            description = "Delete a document and its embeddings from the local RAG database.",
                            pluginId = PLUGIN_ID,
                            requiredPermissions = manifest.permissions,
                            inputSchema = buildJsonObject {
                                put("type", "object")
                                put("properties", buildJsonObject {
                                    put("docId", buildJsonObject { put("type", "string") })
                                })
                                put("required", buildJsonArray {
                                    add(JsonPrimitive("docId"))
                                })
                            },
                        ),
                    ),
                    cachePolicy = CachePolicy(ttlMs = 3_600_000L, cacheScope = CacheScope.PUBLIC),
                )
                JsonRpcResponse.success(request.id, result.toJsonObject())
            }

            McpSpec.METHOD_TOOLS_CALL -> handleToolCall(request)

            else -> JsonRpcResponse.failure(
                id = request.id,
                code = JsonRpcError.METHOD_NOT_FOUND,
                message = "Unsupported method '${request.method}'",
            )
        }
    }

    private suspend fun handleToolCall(request: JsonRpcRequest): JsonRpcResponse {
        val toolName = request.params["name"]?.jsonPrimitive?.contentOrNull
        val args = request.params["arguments"] as? JsonObject ?: JsonObject(emptyMap())

        return when (toolName) {
            TOOL_INDEX -> handleIndex(request.id, args)
            TOOL_SEARCH -> handleSearch(request.id, args)
            TOOL_LIST_DOCS -> handleListDocs(request.id)
            TOOL_DELETE_DOC -> handleDeleteDoc(request.id, args)
            else -> JsonRpcResponse.failure(
                id = request.id,
                code = JsonRpcError.TOOL_NOT_FOUND,
                message = "Unknown RAG tool '$toolName'",
            )
        }
    }

    private suspend fun handleIndex(id: String, args: JsonObject): JsonRpcResponse {
        val docId = args["docId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val text = args["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifEmpty { docId }

        if (docId.isEmpty() || text.isEmpty()) {
            return JsonRpcResponse.failure(
                id,
                JsonRpcError.INVALID_PARAMS,
                "Parameters 'docId' and 'text' are required",
            )
        }

        val textChunks = chunkText(text)
        val chunks = textChunks.mapIndexed { idx, chunk ->
            RagChunk(
                chunkId = "$docId#$idx",
                docId = docId,
                title = title,
                text = chunk,
                embedding = embedder.embed("$title $chunk"),
            )
        }
        store.upsertDocument(docId, title, chunks)

        val payload = buildJsonObject {
            put("docId", docId)
            put("title", title)
            put("chunksIndexed", chunks.size)
            put("embedder", embedder.modelName)
        }
        return JsonRpcResponse.success(id, ToolCallResult.text(payload.toString()).toJsonObject())
    }

    private suspend fun handleSearch(id: String, args: JsonObject): JsonRpcResponse {
        val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (query.isEmpty()) {
            return JsonRpcResponse.failure(id, JsonRpcError.INVALID_PARAMS, "Parameter 'query' is required")
        }
        val topK = (args["topK"]?.jsonPrimitive?.intOrNull ?: 4).coerceIn(1, 10)
        val queryVector = embedder.embed(query)
        val hits = store.getAllChunks()
            .map { chunk ->
                RagSearchHit(
                    docId = chunk.docId,
                    title = chunk.title,
                    text = chunk.text,
                    score = cosineSimilarity(queryVector, chunk.embedding),
                )
            }
            .filter { it.score > 0.05f }
            .sortedByDescending { it.score }
            .take(topK)

        val payload = buildJsonObject {
            put("query", query)
            put("embedder", embedder.modelName)
            put("hits", buildJsonArray {
                hits.forEach { hit ->
                    add(
                        buildJsonObject {
                            put("docId", hit.docId)
                            put("title", hit.title)
                            put("text", hit.text)
                            put("score", (hit.score * 1000).roundToInt() / 1000.0)
                        }
                    )
                }
            })
        }
        return JsonRpcResponse.success(id, ToolCallResult.text(payload.toString()).toJsonObject())
    }

    private suspend fun handleListDocs(id: String): JsonRpcResponse {
        val docs = store.listDocuments()
        val payload = buildJsonObject {
            put("documents", buildJsonArray {
                docs.forEach { doc ->
                    add(
                        buildJsonObject {
                            put("docId", doc.docId)
                            put("title", doc.title)
                            put("chunkCount", doc.chunkCount)
                        }
                    )
                }
            })
        }
        return JsonRpcResponse.success(id, ToolCallResult.text(payload.toString()).toJsonObject())
    }

    private suspend fun handleDeleteDoc(id: String, args: JsonObject): JsonRpcResponse {
        val docId = args["docId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (docId.isEmpty()) {
            return JsonRpcResponse.failure(id, JsonRpcError.INVALID_PARAMS, "Parameter 'docId' is required")
        }
        val deleted = store.deleteDocument(docId)
        val payload = buildJsonObject {
            put("docId", docId)
            put("deleted", deleted)
        }
        return JsonRpcResponse.success(id, ToolCallResult.text(payload.toString()).toJsonObject())
    }

    companion object {
        const val PLUGIN_ID = "ext.rag.sqlite"
        const val PACKAGE_NAME = "com.llmchat.ext.rag"
        const val TOOL_INDEX = "rag_index"
        const val TOOL_SEARCH = "rag_search"
        const val TOOL_LIST_DOCS = "rag_list_docs"
        const val TOOL_DELETE_DOC = "rag_delete_doc"
        const val QUALIFIED_INDEX = "$PLUGIN_ID/$TOOL_INDEX"
        const val QUALIFIED_SEARCH = "$PLUGIN_ID/$TOOL_SEARCH"
        const val QUALIFIED_LIST_DOCS = "$PLUGIN_ID/$TOOL_LIST_DOCS"
    }
}
