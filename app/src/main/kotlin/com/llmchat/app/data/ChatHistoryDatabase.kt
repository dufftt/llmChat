package com.llmchat.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.llmchat.app.ui.UiTranscriptItem
import com.llmchat.mcp.protocol.DefaultJson
import com.llmchat.mcp.router.ToolDispatchTrace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

data class ChatSessionSummary(
    val id: String,
    val title: String,
    val modelId: String,
    val messageCount: Int,
    val updatedAtMs: Long,
)

/**
 * Persistent SQLite chat history database (WAL mode, cascade deletes).
 * Stores both chat messages and expandable MCP JSON-RPC 2.0 tool-call traces.
 */
class ChatHistoryDatabase(
    context: Context,
    dbName: String = DB_NAME,
) : SQLiteOpenHelper(context, dbName, null, DB_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE chat_sessions (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                model_id TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE chat_items (
                id TEXT PRIMARY KEY,
                session_id TEXT NOT NULL,
                item_type TEXT NOT NULL,
                is_user INTEGER NOT NULL,
                text_content TEXT NOT NULL,
                trace_json TEXT,
                order_index INTEGER NOT NULL,
                created_at_ms INTEGER NOT NULL,
                FOREIGN KEY (session_id) REFERENCES chat_sessions(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_chat_items_session ON chat_items(session_id, order_index)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS chat_items")
        db.execSQL("DROP TABLE IF EXISTS chat_sessions")
        onCreate(db)
    }

    suspend fun createSession(id: String, title: String, modelId: String) =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val values = ContentValues().apply {
                put("id", id)
                put("title", title)
                put("model_id", modelId)
                put("created_at_ms", now)
                put("updated_at_ms", now)
            }
            writableDatabase.insertWithOnConflict(
                "chat_sessions",
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }

    suspend fun updateSessionTitleAndTime(sessionId: String, title: String?, modelId: String? = null) =
        withContext(Dispatchers.IO) {
            val values = ContentValues().apply {
                if (title != null) put("title", title)
                if (modelId != null) put("model_id", modelId)
                put("updated_at_ms", System.currentTimeMillis())
            }
            writableDatabase.update("chat_sessions", values, "id = ?", arrayOf(sessionId))
        }

    suspend fun listSessions(): List<ChatSessionSummary> = withContext(Dispatchers.IO) {
        val result = mutableListOf<ChatSessionSummary>()
        readableDatabase.rawQuery(
            """
            SELECT s.id, s.title, s.model_id, COUNT(i.id), s.updated_at_ms
            FROM chat_sessions s
            LEFT JOIN chat_items i ON i.session_id = s.id AND i.item_type = 'message'
            GROUP BY s.id, s.title, s.model_id, s.updated_at_ms
            ORDER BY s.updated_at_ms DESC
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += ChatSessionSummary(
                    id = cursor.getString(0),
                    title = cursor.getString(1),
                    modelId = cursor.getString(2),
                    messageCount = cursor.getInt(3),
                    updatedAtMs = cursor.getLong(4),
                )
            }
        }
        result
    }

    suspend fun loadItems(sessionId: String): List<UiTranscriptItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<UiTranscriptItem>()
        readableDatabase.rawQuery(
            """
            SELECT id, item_type, is_user, text_content, trace_json
            FROM chat_items
            WHERE session_id = ?
            ORDER BY order_index ASC
            """.trimIndent(),
            arrayOf(sessionId),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                val type = cursor.getString(1)
                val isUser = cursor.getInt(2) == 1
                val text = cursor.getString(3)
                val traceRaw = cursor.getString(4)

                if (type == TYPE_TRACE && !traceRaw.isNullOrBlank()) {
                    parseTrace(traceRaw)?.let { trace ->
                        items += UiTranscriptItem.ToolTrace(id = id, trace = trace)
                    }
                } else {
                    items += UiTranscriptItem.Message(id = id, isUser = isUser, text = text)
                }
            }
        }
        items
    }

    suspend fun saveItem(sessionId: String, item: UiTranscriptItem, orderIndex: Int) =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val values = when (item) {
                is UiTranscriptItem.Message -> ContentValues().apply {
                    put("id", item.id)
                    put("session_id", sessionId)
                    put("item_type", TYPE_MESSAGE)
                    put("is_user", if (item.isUser) 1 else 0)
                    put("text_content", item.text)
                    putNull("trace_json")
                    put("order_index", orderIndex)
                    put("created_at_ms", now)
                }
                is UiTranscriptItem.ToolTrace -> ContentValues().apply {
                    put("id", item.id)
                    put("session_id", sessionId)
                    put("item_type", TYPE_TRACE)
                    put("is_user", 0)
                    put("text_content", "")
                    put("trace_json", encodeTrace(item.trace))
                    put("order_index", orderIndex)
                    put("created_at_ms", now)
                }
            }
            writableDatabase.insertWithOnConflict(
                "chat_items",
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            val touch = ContentValues().apply { put("updated_at_ms", now) }
            writableDatabase.update("chat_sessions", touch, "id = ?", arrayOf(sessionId))
        }

    suspend fun deleteSession(sessionId: String) = withContext(Dispatchers.IO) {
        writableDatabase.delete("chat_sessions", "id = ?", arrayOf(sessionId))
    }

    private fun encodeTrace(trace: ToolDispatchTrace): String = buildJsonObject {
        put("requestJson", trace.requestJson)
        put("responseJson", trace.responseJson)
        put("pluginId", trace.pluginId)
        put("toolName", trace.toolName)
        put("durationMs", trace.durationMs)
        put("isError", trace.isError)
    }.toString()

    private fun parseTrace(raw: String): ToolDispatchTrace? = runCatching {
        val obj = DefaultJson.parseToJsonElement(raw).jsonObject
        ToolDispatchTrace(
            requestJson = obj["requestJson"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            responseJson = obj["responseJson"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            pluginId = obj["pluginId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            toolName = obj["toolName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            durationMs = obj["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L,
            isError = obj["isError"]?.jsonPrimitive?.booleanOrNull ?: false,
        )
    }.getOrNull()

    companion object {
        const val DB_NAME = "llm_chat_history.db"
        const val DB_VERSION = 1
        private const val TYPE_MESSAGE = "message"
        private const val TYPE_TRACE = "trace"
    }
}
