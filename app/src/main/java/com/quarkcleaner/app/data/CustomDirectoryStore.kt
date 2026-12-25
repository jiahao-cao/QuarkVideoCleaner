package com.quarkcleaner.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.quarkcleaner.app.model.CustomDirectory
import org.json.JSONArray
import org.json.JSONObject

class CustomDirectoryStore(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadCustomDirectories(): List<CustomDirectory> {
        val raw = prefs.getString(KEY_CUSTOM_DIRS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    add(
                        CustomDirectory(
                            uriString = obj.getString("uri"),
                            displayName = obj.optString("name", "自定义目录"),
                            addedAt = obj.optLong("addedAt", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun addCustomDirectory(treeUri: Uri): CustomDirectory {
        // Persist read/write permission across reboots
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            context.contentResolver.takePersistableUriPermission(treeUri, flags)
        }

        val doc = DocumentFile.fromTreeUri(context, treeUri)
        val displayName = doc?.name
            ?: treeUri.lastPathSegment?.substringAfterLast(':')?.ifBlank { "自定义目录" }
            ?: "自定义目录"

        val current = loadCustomDirectories().toMutableList()
        val uriStr = treeUri.toString()
        val newEntry = CustomDirectory(
            uriString = uriStr,
            displayName = displayName,
            addedAt = System.currentTimeMillis()
        )

        current.removeAll { it.uriString == uriStr }
        current.add(0, newEntry)
        saveCustomDirectories(current)
        return newEntry
    }

    fun removeCustomDirectory(uriString: String) {
        val current = loadCustomDirectories().filterNot { it.uriString == uriString }
        saveCustomDirectories(current)
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.releasePersistableUriPermission(Uri.parse(uriString), flags)
        }
    }

    fun isDeleteCompanionM3u8Enabled(): Boolean {
        return prefs.getBoolean(KEY_DELETE_COMPANION_M3U8, true)
    }

    fun setDeleteCompanionM3u8Enabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DELETE_COMPANION_M3U8, enabled).apply()
    }

    fun getMinChunkThreshold(): Int {
        return prefs.getInt(KEY_MIN_CHUNK_THRESHOLD, 8).coerceIn(3, 50)
    }

    fun setMinChunkThreshold(value: Int) {
        prefs.edit().putInt(KEY_MIN_CHUNK_THRESHOLD, value.coerceIn(3, 50)).apply()
    }

    private fun saveCustomDirectories(items: List<CustomDirectory>) {
        val array = JSONArray()
        for (item in items) {
            val obj = JSONObject().apply {
                put("uri", item.uriString)
                put("name", item.displayName)
                put("addedAt", item.addedAt)
            }
            array.put(obj)
        }
        prefs.edit().putString(KEY_CUSTOM_DIRS, array.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "quark_cleaner_prefs"
        private const val KEY_CUSTOM_DIRS = "custom_saf_directories"
        private const val KEY_DELETE_COMPANION_M3U8 = "delete_companion_m3u8"
        private const val KEY_MIN_CHUNK_THRESHOLD = "min_chunk_threshold"
    }
}
