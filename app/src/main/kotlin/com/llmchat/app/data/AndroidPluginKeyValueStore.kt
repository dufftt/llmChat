package com.llmchat.app.data

import android.content.Context
import com.llmchat.mcp.tier1.PluginKeyValueStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Isolated per-plugin persistent key-value store backed by Android
 * SharedPreferences (one file per `pluginId`).
 */
class AndroidPluginKeyValueStore(
    private val context: Context,
) : PluginKeyValueStore {

    private fun prefs(pluginId: String) =
        context.getSharedPreferences(
            "mcp_plugin_kv_${pluginId.replace(Regex("[^A-Za-z0-9._-]"), "_")}",
            Context.MODE_PRIVATE,
        )

    override suspend fun get(pluginId: String, key: String): String? =
        withContext(Dispatchers.IO) {
            prefs(pluginId).getString(key, null)
        }

    override suspend fun set(pluginId: String, key: String, value: String) {
        withContext(Dispatchers.IO) {
            prefs(pluginId).edit().putString(key, value).apply()
        }
    }

    override suspend fun remove(pluginId: String, key: String) {
        withContext(Dispatchers.IO) {
            prefs(pluginId).edit().remove(key).apply()
        }
    }
}
