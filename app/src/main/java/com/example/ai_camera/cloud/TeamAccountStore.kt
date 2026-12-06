package com.example.ai_camera.cloud

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.ai_camera.BuildConfig
import com.example.ai_camera.gallery.GalleryUser
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

internal class TeamSession(val address: String, val user: GalleryUser, val token: String, val expiresAt: Long)

/** One process-wide session for gallery and team inference. Never send credentials to another AI URL. */
internal object TeamAccountStore {
    private const val PREFS = "team-account"
    private const val ADDRESS = "team-address"
    private const val SEALED = "encrypted-session"
    private const val ALIAS = "ai-camera.team-session.v1"
    private const val KEYSTORE = "AndroidKeyStore"
    private var loginGeneration = 0L
    private var loaded = false
    private var session: TeamSession? = null

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun address(context: Context): String = prefs(context).getString(ADDRESS, null) ?: BuildConfig.CLOUD_CAMERA_URL

    @Synchronized fun setAddress(context: Context, value: String) {
        val newAddress = value.ifBlank { BuildConfig.CLOUD_CAMERA_URL }
        if (address(context) == newAddress) return
        val stored = prefs(context).edit().remove(SEALED).putString(ADDRESS, value.ifBlank { null }).commit()
        resetMemory()
        check(stored) { "团队地址未能保存，请检查手机存储空间" }
    }

    @Synchronized fun beginLogin(context: Context, expectedAddress: String): Long {
        check(address(context) == expectedAddress) { "团队服务地址已更改，请重新登录" }
        return ++loginGeneration
    }

    @Synchronized fun completeLogin(context: Context, newSession: TeamSession, generation: Long): Boolean {
        if (generation != loginGeneration || address(context) != newSession.address ||
            newSession.expiresAt <= System.currentTimeMillis()) return false
        save(context, newSession)
        return true
    }

    @Synchronized fun current(context: Context): TeamSession? {
        if (!loaded) {
            val value = prefs(context).getString(SEALED, null)
            loaded = true
            if (value != null) {
                session = runCatching { decode(value) }.getOrNull()
                if (session == null) clear(context)
            }
        }
        session?.let { if (it.expiresAt <= System.currentTimeMillis() || it.address != address(context)) clear(context) }
        return session
    }

    @Synchronized fun updateUser(context: Context, before: TeamSession, user: GalleryUser) {
        if (before.token == current(context)?.token && before.user != user) {
            save(context, TeamSession(before.address, user, before.token, before.expiresAt))
        }
    }

    @Synchronized fun signOut(context: Context, pinnedToken: String?): TeamSession? {
        val old = current(context)
        if (pinnedToken != null && old?.token != pinnedToken) return null
        clear(context)
        return old
    }

    @Synchronized fun invalidate(context: Context, token: String) {
        if (current(context)?.token == token) clear(context)
    }

    private fun clear(context: Context) {
        resetMemory()
        check(prefs(context).edit().remove(SEALED).commit()) { "登录凭证未能清除，请检查手机存储空间" }
    }

    private fun resetMemory() {
        loginGeneration++
        loaded = true
        session = null
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    private fun save(context: Context, value: TeamSession) {
        val json = JSONObject().put("address", value.address).put("id", value.user.id)
            .put("username", value.user.username).put("cloud_enabled", value.user.cloudEnabled)
            .put("expires_at", value.expiresAt).put("token", value.token)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
        val sealed = Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
        // A successful login must already survive immediate process termination.
        check(prefs(context).edit().putString(SEALED, sealed).commit()) { "登录凭证未能保存，请检查手机存储空间" }
        session = value
        loaded = true
    }

    private fun decode(value: String): TeamSession {
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        val json = JSONObject(cipher.doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8))
        val user = GalleryUser(json.getString("id"), json.getString("username"), json.getBoolean("cloud_enabled"))
        return TeamSession(json.getString("address"), user, json.getString("token"), json.getLong("expires_at"))
    }
}

internal class TeamHttpError(val reasonCode: String, val detail: String)

/** A proxy may send HTML or a large error body. Preserve the HTTP status in either case. */
internal fun teamHttpError(connection: HttpURLConnection, status: Int): TeamHttpError {
    val json = runCatching {
        connection.errorStream?.use { input ->
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (bytes.size() < 8192) {
                val count = input.read(buffer, 0, minOf(buffer.size, 8192 - bytes.size()))
                if (count < 0) break
                bytes.write(buffer, 0, count)
            }
            JSONObject(bytes.toString("UTF-8"))
        }
    }.getOrNull()
    val fallback = if (status == 401) "AUTH_REQUIRED" else ""
    return TeamHttpError(json?.optString("reason_code", fallback) ?: fallback,
        (json?.opt("error") as? String).orEmpty().take(240))
}

