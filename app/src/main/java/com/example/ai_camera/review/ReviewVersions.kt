package com.example.ai_camera.review

import android.content.Context
import android.net.Uri
import java.io.FileNotFoundException
import org.json.JSONArray
import org.json.JSONObject

/** Per-original album index. A reopened review can select a published copy even if its recipe is no longer recommended. */
internal class ReviewVersions(context: Context, private val original: Uri) {
    data class Version(val uri: Uri, val title: String, val recipeKey: String)

    private val preferences = context.getSharedPreferences("shot_review_versions", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver

    fun read(): List<Version> {
        val value = preferences.getString(original.toString(), null) ?: return emptyList()
        return runCatching {
            val data = JSONArray(value)
            List(data.length()) { index ->
                val row = data.getJSONObject(index)
                Version(Uri.parse(row.getString("uri")), row.getString("title"), row.getString("recipe"))
            }
        }.getOrDefault(emptyList())
    }

    fun remember(version: Version) = synchronized(lock) {
        val versions = read()
        if (versions.none { it.uri == version.uri }) {
            write(versions + version)
        }
    }

    /** Called on the preview worker when a saved file could stand in for a fresh rendering. */
    fun forgetIfMissing(uri: Uri): Boolean {
        try {
            resolver.openFileDescriptor(uri, "r")?.close()
            return false
        } catch (_: FileNotFoundException) {
            synchronized(lock) { write(read().filterNot { it.uri == uri }) }
            return true
        } catch (_: Exception) {
            // A temporarily inaccessible provider or a revoked permission does not prove deletion.
            return false
        }
    }

    private fun write(versions: List<Version>) {
        val rows = JSONArray()
        for (item in versions) {
            rows.put(JSONObject().put("uri", item.uri.toString()).put("title", item.title).put("recipe", item.recipeKey))
        }
        preferences.edit().putString(original.toString(), rows.toString()).apply()
    }

    private companion object { val lock = Any() }
}
