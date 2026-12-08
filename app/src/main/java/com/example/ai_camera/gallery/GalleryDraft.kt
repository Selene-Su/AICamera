package com.example.ai_camera.gallery

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.UUID

/** A single local share copy belongs to one team endpoint and account. Camera originals stay in MediaStore. */
internal class GalleryDraft(context: Context) {
    private val prefs = context.getSharedPreferences("gallery_submission", Context.MODE_PRIVATE)
    private val folder = File(context.noBackupFilesDir, "gallery-submission").apply { mkdirs() }
    val owner: String? get() = prefs.getString("owner", null)
    val uri: Uri? get() = prefs.getString("source", null)?.let(Uri::parse)
    val title: String get() = prefs.getString("title", "").orEmpty()
    val submissionTitle: String get() = title.trim()
    val theme: String get() = prefs.getString("theme", "").orEmpty()
    val attempted: Boolean get() = prefs.getBoolean("attempted", false)
    // Existing drafts keep the signed-in audience that their original confirmation promised.
    val publicAudience: Boolean get() = prefs.getBoolean("public_audience", false)
    val revision: String get() = prefs.getString("revision", null) ?: error("投稿草稿已清除")
    val file: File get() = File(folder, prefs.getString("photo", null) ?: error("投稿草稿已清除"))

    fun select(account: String, source: Uri): Unit = synchronized(lock) {
        if (owner == account && uri == source) return
        clear()
        prefs.edit().putString("owner", account).putString("source", source.toString()).putBoolean("public_audience", true)
            .putString("photo", UUID.randomUUID().toString() + ".jpg")
            .putString("revision", UUID.randomUUID().toString()).commit()
    }

    fun edit(theme: String = this.theme, title: String = this.title) {
        val oldTheme = this.theme
        val oldTitle = this.title
        if (theme == oldTheme && title == oldTitle) return
        val edit = prefs.edit().putString("theme", theme).putString("title", title)
        val normalized = title.trim()
        if (theme != oldTheme || normalized != oldTitle.trim()) {
            // The last upload may already be on the server. Undoing an edit must retry that same ID.
            val retryId = if (attempted) {
                edit.putString("retry_theme", oldTheme).putString("retry_title", oldTitle.trim())
                    .putString("retry_id", revision)
                null
            } else if (theme == prefs.getString("retry_theme", null) && normalized == prefs.getString("retry_title", null)) {
                prefs.getString("retry_id", null)
            } else null
            edit.putBoolean("attempted", retryId != null).putString("revision", retryId ?: UUID.randomUUID().toString())
        }
        edit.apply()
    }

    fun markAttempted() {
        prefs.edit().putBoolean("attempted", true).commit()
    }

    fun renewRevision() {
        prefs.edit().remove("retry_id").putBoolean("attempted", false)
            .putString("revision", UUID.randomUUID().toString()).commit()
    }

    fun publish(account: String, source: Uri, target: File, prepared: File) = synchronized(lock) {
        if (owner != account || uri != source || file != target) throw java.io.IOException("成片已更换。")
        if (!target.isFile && !prepared.renameTo(target)) throw java.io.IOException("无法保存分享副本。")
    }

    fun clear() = synchronized(lock) {
        prefs.edit().clear().commit()
        folder.listFiles()?.forEach { it.delete() }
    }

    private companion object { val lock = Any() }
}
