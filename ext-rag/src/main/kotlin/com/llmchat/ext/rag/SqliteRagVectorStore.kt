package com.llmchat.ext.rag

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.llmchat.mcp.rag.RagChunk
import com.llmchat.mcp.rag.RagDocumentSummary
import com.llmchat.mcp.rag.RagVectorStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Process-isolated SQLite vector database backing the Tier 2 RAG companion APK.
 * Stores float32 embedding vectors as compact little-endian BLOBs.
 */
class SqliteRagVectorStore(
    context: Context,
    dbName: String = DB_NAME,
) : SQLiteOpenHelper(context, dbName, null, DB_VERSION), RagVectorStore {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE rag_documents (
                doc_id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE rag_chunks (
                chunk_id TEXT PRIMARY KEY,
                doc_id TEXT NOT NULL,
                title TEXT NOT NULL,
                text TEXT NOT NULL,
                embedding BLOB NOT NULL,
                FOREIGN KEY (doc_id) REFERENCES rag_documents(doc_id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_rag_chunks_doc_id ON rag_chunks(doc_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS rag_chunks")
        db.execSQL("DROP TABLE IF EXISTS rag_documents")
        onCreate(db)
    }

    override suspend fun upsertDocument(docId: String, title: String, chunks: List<RagChunk>) =
        withContext(Dispatchers.IO) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.delete("rag_chunks", "doc_id = ?", arrayOf(docId))
                val docValues = ContentValues().apply {
                    put("doc_id", docId)
                    put("title", title)
                    put("updated_at_ms", System.currentTimeMillis())
                }
                db.insertWithOnConflict("rag_documents", null, docValues, SQLiteDatabase.CONFLICT_REPLACE)

                for (chunk in chunks) {
                    val chunkValues = ContentValues().apply {
                        put("chunk_id", chunk.chunkId)
                        put("doc_id", docId)
                        put("title", title)
                        put("text", chunk.text)
                        put("embedding", floatsToBytes(chunk.embedding))
                    }
                    db.insertWithOnConflict("rag_chunks", null, chunkValues, SQLiteDatabase.CONFLICT_REPLACE)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

    override suspend fun getAllChunks(): List<RagChunk> = withContext(Dispatchers.IO) {
        val result = mutableListOf<RagChunk>()
        readableDatabase.rawQuery(
            "SELECT chunk_id, doc_id, title, text, embedding FROM rag_chunks",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += RagChunk(
                    chunkId = cursor.getString(0),
                    docId = cursor.getString(1),
                    title = cursor.getString(2),
                    text = cursor.getString(3),
                    embedding = bytesToFloats(cursor.getBlob(4)),
                )
            }
        }
        result
    }

    override suspend fun listDocuments(): List<RagDocumentSummary> = withContext(Dispatchers.IO) {
        val result = mutableListOf<RagDocumentSummary>()
        readableDatabase.rawQuery(
            """
            SELECT d.doc_id, d.title, COUNT(c.chunk_id)
            FROM rag_documents d
            LEFT JOIN rag_chunks c ON c.doc_id = d.doc_id
            GROUP BY d.doc_id, d.title
            ORDER BY d.updated_at_ms DESC
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += RagDocumentSummary(
                    docId = cursor.getString(0),
                    title = cursor.getString(1),
                    chunkCount = cursor.getInt(2),
                )
            }
        }
        result
    }

    override suspend fun deleteDocument(docId: String): Boolean = withContext(Dispatchers.IO) {
        val rows = writableDatabase.delete("rag_documents", "doc_id = ?", arrayOf(docId))
        rows > 0
    }

    companion object {
        const val DB_NAME = "mcp_local_rag.db"
        const val DB_VERSION = 1

        fun floatsToBytes(values: FloatArray): ByteArray {
            val buffer = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (v in values) buffer.putFloat(v)
            return buffer.array()
        }

        fun bytesToFloats(bytes: ByteArray): FloatArray {
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val count = bytes.size / 4
            return FloatArray(count) { buffer.getFloat() }
        }
    }
}
