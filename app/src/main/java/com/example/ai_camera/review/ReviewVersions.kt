package com.example.ai_camera.review

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** Per-original album index. A reopened review can select a published copy even if its recipe is no longer recommended. */
internal class ReviewVersions(context: Context, private val original: Uri) {
    data class Version(val uri: Uri, val title: String, val recipeKey: String)

    private val preferences = context.getSharedPreferences("shot_review_versions", Context.MODE_PRIVATE)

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
            val rows = JSONArray()
            for (item in versions + version) {
                rows.put(JSONObject().put("uri", item.uri.toString()).put("title", item.title).put("recipe", item.recipeKey))
            }
            preferences.edit().putString(original.toString(), rows.toString()).apply()
        }
    }

    private companion object { val lock = Any() }
}
