package com.example.ai_camera.gallery

import android.content.Context
import com.example.ai_camera.cloud.CloudBackendSettings
import com.example.ai_camera.cloud.TeamAccountStore
import com.example.ai_camera.cloud.TeamSession
import com.example.ai_camera.cloud.teamHttpError
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.OffsetDateTime
import java.util.UUID
import org.json.JSONObject

internal data class GalleryUser(val id: String, val username: String, val cloudEnabled: Boolean)
internal data class GalleryTheme(val id: String, val name: String, val description: String, val status: String,
                                val coverThumbnailUrl: String?)
internal data class GalleryWork(val id: String, val themeId: String, val title: String, val featured: Boolean,
                               val publishedAt: String?, val thumbnailUrl: String?, val displayUrl: String?,
                               val status: String?, val reason: String?, val createdAt: String?)
internal data class GalleryPage(val items: List<GalleryWork>, val nextCursor: String?)
internal data class GalleryReceipt(val id: String, val status: String)
internal class GalleryException(val status: Int, val code: String, message: String) : IOException(message)

private fun JSONObject.optional(key: String) = if (isNull(key)) null else getString(key).takeIf { it.isNotEmpty() }
private fun JSONObject.account() = GalleryUser(getString("id"), getString("username"), getBoolean("cloud_enabled"))
private fun JSONObject.receipt() = GalleryReceipt(getString("id"), getString("status"))
private fun JSONObject.work() = GalleryWork(getString("id"), getString("theme_id"), getString("title"),
    optBoolean("featured"), optional("published_at"), optional("thumbnail_url"), optional("display_url"),
    optional("status"), optional("reason"), optional("created_at"))

private val identifier = Regex("[A-Za-z0-9_-]+")
private val imageRoute = Regex("/v1/gallery/works/${identifier.pattern}/image")
private fun checkedId(id: String) = id.also { require(identifier.matches(it)) { "无效的作品编号" } }
private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
private fun URI.servicePort() = if (port >= 0) port else if (scheme.equals("https", true)) 443 else 80

/** Accept only a gallery image under the configured origin and optional deployment prefix. */
internal fun galleryImageUrl(baseUrl: String, source: String): URI {
    val base = URI(baseUrl)
    val link = URI(source)
    require(link.rawUserInfo == null && link.rawFragment == null &&
        (link.rawQuery == "size=thumb" || link.rawQuery == "size=display")) { "无效的广场图片地址" }
    val prefix = base.rawPath.trimEnd('/')
    val rawPath = link.rawPath.orEmpty()
    val route = when {
        link.isAbsolute -> {
            require(link.scheme.equals(base.scheme, true) && link.host.equals(base.host, true) &&
                link.servicePort() == base.servicePort() && rawPath.startsWith(prefix + "/")) {
                "图片地址不属于当前团队服务"
            }
            rawPath.removePrefix(prefix)
        }
        link.rawAuthority != null -> throw IllegalArgumentException("图片地址不属于当前团队服务")
        rawPath.startsWith(prefix + "/v1/gallery/") -> rawPath.removePrefix(prefix)
        else -> "/" + rawPath.trimStart('/')
    }
    require(imageRoute.matches(route)) { "无效的广场图片路径" }
    return URI(baseUrl + route + "?" + link.rawQuery)
}

private fun InputStream.bounded(limit: Int): ByteArray = use { input ->
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        if (bytes.size() + n > limit) throw IOException("服务响应超过大小上限")
        bytes.write(buffer, 0, n)
    }
    bytes.toByteArray()
}

private fun expired() = GalleryException(401, "AUTH_REQUIRED", "请登录团队账号后继续")

/** Synchronous transport. UI jobs can bind a session before entering their executor queue. */
internal class GalleryApi private constructor(private val context: Context, private val pinnedToken: String?,
                                             private val publicAddress: String?) {
    constructor(context: Context) : this(context.applicationContext, null, null)

    val baseUrl: String get() = TeamAccountStore.address(context)
    val user: GalleryUser? get() = session()?.user
    val expiresAtMillis: Long? get() = session()?.expiresAt

    fun setBaseUrl(address: String) = TeamAccountStore.setAddress(context, CloudBackendSettings.normalize(address))
    fun forCurrentUser() = GalleryApi(context, session()?.token.orEmpty(), null)
    fun forGallery(): GalleryApi {
        val viewer = session()
        return if (viewer == null) GalleryApi(context, "", baseUrl)
        else GalleryApi(context, viewer.token, null)
    }

    private fun session(): TeamSession? = TeamAccountStore.current(context)?.takeIf {
        pinnedToken == null || pinnedToken == it.token
    }

    fun login(username: String, password: String, expectedAddress: String = baseUrl): GalleryUser {
        val address = expectedAddress
        if (address.isEmpty()) throw IOException("请先填写团队服务地址")
        val attempt = TeamAccountStore.beginLogin(context, address)
        val input = JSONObject().put("username", username.trim()).put("password", password)
        val json = requestJson(address, "/v1/auth/login", null, "POST", input)
        val user = json.getJSONObject("user").account()
        val token = json.getString("access_token")
        require(token.isNotBlank() && token.none { it.isWhitespace() } &&
            json.getString("token_type").equals("Bearer", true)) { "登录凭证格式不正确" }
        val expiry = OffsetDateTime.parse(json.getString("expires_at")).toInstant().toEpochMilli()
        val session = TeamSession(address, user, token, expiry)
        if (!TeamAccountStore.completeLogin(context, session, attempt)) throw expired()
        return user
    }

    fun me(): GalleryUser = withSession { session ->
        val json = requestJson(session.address, "/v1/auth/me", session)
        val user = json.getJSONObject("user").account()
        require(user.id == session.user.id) { "服务返回了其他账号" }
        TeamAccountStore.updateUser(context, session, user)
        user
    }

    /** Check the configured team before opening the camera's cloud mode, without sending a frame. */
    fun checkCloudAccess(address: String): GalleryUser? {
        require(address == baseUrl) { "团队服务地址已改变，请重新选择云端模式" }
        val viewer = forCurrentUser()
        try {
            if (viewer.user == null) {
                requestJson(address, "/v1/auth/me", null)
                throw expired()
            }
            val user = viewer.me()
            if (!user.cloudEnabled)
                throw GalleryException(403, "CLOUD_DISABLED", "团队云已停用，可继续使用本机拍照")
            return user
        } catch (e: GalleryException) {
            if (e.status != 404) throw e
            // The standalone AI development server can share the USB address. It has no account endpoint.
            CloudBackendSettings.checkHealth(address)
            return null
        }
    }

    /** Local sign-out precedes remote revocation, including when offline. */
    fun logout() {
        val current = TeamAccountStore.signOut(context, pinnedToken) ?: return
        request(URI(current.address + "/v1/auth/logout"), "POST", current, null, null, 4096)
    }

    fun themes(): List<GalleryTheme> = read { address, session ->
        val items = requestJson(address, "/v1/gallery/themes", session).getJSONArray("items")
        List(items.length()) { i ->
            val item = items.getJSONObject(i)
            GalleryTheme(item.getString("id"), item.getString("name"), item.optString("description"),
                item.getString("status"), item.optional("cover_thumbnail_url"))
        }
    }

    fun works(themeId: String?, featured: Boolean = false, cursor: String? = null): GalleryPage {
        val query = listOfNotNull(themeId?.let { "theme_id=" + encode(it) }, "featured=true".takeIf { featured },
            cursor?.let { "cursor=" + encode(it) }).joinToString("&")
        return read { address, session ->
            page(requestJson(address, "/v1/gallery/works" + if (query.isEmpty()) "" else "?" + query, session))
        }
    }

    fun myWorks(cursor: String? = null): GalleryPage = withSession { session ->
        val path = "/v1/gallery/me/works" + (cursor?.let { "?cursor=" + encode(it) } ?: "")
        page(requestJson(session.address, path, session))
    }

    private fun page(response: JSONObject): GalleryPage {
        val items = response.getJSONArray("items")
        return GalleryPage(List(items.length()) { items.getJSONObject(it).work() }, response.optional("next_cursor"))
    }

    fun detail(id: String): GalleryWork = read { address, session ->
        requestJson(address, "/v1/gallery/works/" + checkedId(id), session).work()
    }

    fun image(url: String): ByteArray = read { address, session ->
        request(galleryImageUrl(address, url), "GET", session, null, null, 1024 * 1024)
    }

    fun submit(themeId: String, title: String, image: File, submissionId: String,
               publicAudience: Boolean = false): GalleryReceipt = withSession { session ->
        require(title.isNotBlank() && title.codePointCount(0, title.length) in 1..60) { "标题需为 1–60 字" }
        require(submissionId == UUID.fromString(submissionId).toString()) { "投稿编号无效，请重新确认" }
        if (!image.isFile || image.length() == 0L) throw IOException("成片已不存在，请重新选择")
        if (image.length() > 2 * 1024 * 1024) throw GalleryException(413, "IMAGE_TOO_LARGE", "分享图超过 2 MiB")
        val boundary = "camera-" + UUID.randomUUID()
        val body = ByteArrayOutputStream()
        fun write(value: String) = body.write(value.toByteArray(Charsets.UTF_8))
        fun field(name: String, value: String) {
            write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
        }
        field("theme_id", checkedId(themeId))
        field("title", title)
        field("client_submission_id", submissionId)
        if (publicAudience) field("audience", "public")
        write("--$boundary\r\nContent-Disposition: form-data; name=\"image\"; filename=\"work.jpg\"\r\n")
        write("Content-Type: image/jpeg\r\n\r\n")
        body.write(image.inputStream().bounded(2 * 1024 * 1024))
        write("\r\n--$boundary--\r\n")
        val response = request(URI(session.address + "/v1/gallery/works"), "POST", session,
            "multipart/form-data; boundary=$boundary", body.toByteArray(), 16 * 1024)
        JSONObject(response.toString(Charsets.UTF_8)).receipt()
    }

    fun withdraw(id: String): GalleryReceipt = withSession { session ->
        requestJson(session.address, "/v1/gallery/works/" + checkedId(id) + "/withdraw", session, "POST").receipt()
    }

    private fun <T> read(block: (String, TeamSession?) -> T): T {
        if (publicAddress == null && (pinnedToken != null || session() != null)) {
            return withSession { block(it.address, it) }
        }
        val address = publicAddress ?: baseUrl
        if (address.isBlank()) throw IOException("请先设置团队服务地址。")
        if (address != baseUrl) throw IOException("团队服务地址已更改，请刷新。")
        return block(address, null)
    }

    private fun <T> withSession(block: (TeamSession) -> T): T {
        val before = session() ?: throw expired()
        val result = block(before)
        if (session()?.token != before.token) throw expired()
        return result
    }

    private fun requestJson(address: String, path: String, session: TeamSession?, method: String = "GET",
                            input: JSONObject? = null): JSONObject {
        val bytes = request(URI(address + path), method, session, "application/json; charset=utf-8",
            input?.toString()?.toByteArray(Charsets.UTF_8), 1024 * 1024)
        return JSONObject(bytes.toString(Charsets.UTF_8))
    }

    private fun request(url: URI, method: String, session: TeamSession?, type: String?, body: ByteArray?,
                        limit: Int): ByteArray {
        val connection = url.toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8000
            connection.readTimeout = 20000
            connection.setRequestProperty("Cache-Control", "no-store")
            session?.let { connection.setRequestProperty("Authorization", "Bearer " + it.token) }
            if (body != null) {
                connection.setRequestProperty("Content-Type", type)
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            if (status !in 200..299) {
                if (status == 401 && session != null) TeamAccountStore.invalidate(context, session.token)
                val failure = teamHttpError(connection, status)
                val fallback = when (status) {
                    401 -> if (session == null) "账号或密码有误，请重新登录" else "登录已过期，请重新登录"
                    404 -> "作品已不可见，或团队接口不存在"
                    413 -> "图片过大，请重新选择"
                    415 -> "服务未能识别图片格式"
                    429 -> "请求过于频繁，请稍后重试"
                    else -> "团队服务返回 HTTP $status"
                }
                throw GalleryException(status, failure.reasonCode, failure.detail.ifBlank { fallback })
            }
            return if (status == 204) ByteArray(0) else connection.inputStream.bounded(limit)
        } finally { connection.disconnect() }
    }
}

