package com.example.ai_camera.gallery

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.test.InstrumentationTestCase
import com.example.ai_camera.ai.runtime.CompatibilityTestRunner
import java.io.File
import java.util.UUID

/** Opt in with a disposable team service, two test users and a unique run name.
 * The host uses the staff console between "pending" and "published".
 */
@Suppress("DEPRECATION")
class GalleryLiveInstrumentedTest : InstrumentationTestCase() {
    private fun expectFailure(status: Int, code: String, action: () -> Any?) {
        try {
            action()
            fail("Expected HTTP $status $code")
        } catch (error: GalleryException) {
            assertEquals(status, error.status)
            assertEquals(code, error.code)
        }
    }

    private fun version(warm: Boolean): File {
        val image = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val shade = 30 + x / 3 + y / 4
            image.setPixel(x, y, if (warm) Color.rgb(shade + 110, shade, 35) else Color.rgb(35, shade, shade + 110))
        }
        return try {
            File.createTempFile("gallery-version-", ".jpg", instrumentation.targetContext.cacheDir).also { file ->
                file.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            }
        } finally { image.recycle() }
    }

    private fun checkColor(bytes: ByteArray, warm: Boolean) {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        try {
            assertEquals(120, bitmap.width)
            assertEquals(80, bitmap.height)
            val sample = bitmap.getPixel(60, 40)
            assertTrue(if (warm) Color.red(sample) > Color.blue(sample) + 80
                else Color.blue(sample) > Color.red(sample) + 80)
        } finally { bitmap.recycle() }
    }

    fun testLiveGallery() {
        val args = (instrumentation as CompatibilityTestRunner).replayArguments
        val stage = args.getString("galleryStage") ?: return
        fun arg(name: String) = requireNotNull(args.getString(name)) { "Missing $name" }
        val api = GalleryApi(instrumentation.targetContext)
        val oldAddress = api.baseUrl
        check(api.user?.username in listOf(null, arg("userA"), arg("userB"))) { "Use a disposable Android profile" }
        if (stage == "cloud-access") check(api.user == null) { "Sign out before checking guest access" }
        api.setBaseUrl(arg("galleryAddress"))
        fun a() = api.login(arg("userA"), arg("passA"))
        fun b() = api.login(arg("userB"), arg("passB"))
        if (stage == "prepare-expiry") {
            a()
            assertEquals(arg("userA"), api.me().username)
            // The host expires this server session before restarting instrumentation.
            return
        }
        try {
            if (stage == "cloud-access") {
                val team = api.baseUrl
                expectFailure(401, "AUTH_REQUIRED") { api.checkCloudAccess(team) }
                val allowed = a()
                assertTrue(allowed.cloudEnabled)
                assertEquals(allowed, api.checkCloudAccess(team))
                api.logout()
                val disabled = b()
                assertFalse(disabled.cloudEnabled)
                expectFailure(403, "CLOUD_DISABLED") { api.checkCloudAccess(team) }
                assertEquals(disabled, api.user)
                api.logout()
                api.setBaseUrl(arg("standaloneAddress"))
                assertFalse(team == api.baseUrl)
                assertNull(api.checkCloudAccess(api.baseUrl))
                return
            }
            if (stage == "expired") {
                assertEquals(arg("userA"), api.user?.username)
                expectFailure(401, "AUTH_REQUIRED") { api.me() }
                assertNull(api.user)
                assertEquals(arg("userA"), a().username)
                return
            }
            val theme = arg("theme")
            val closed = arg("closedTheme")
            val warmTitle = arg("runName") + "-warm"
            val coolTitle = arg("runName") + "-cool"
            a()
            assertEquals(arg("userA"), api.me().username)
            assertTrue(api.themes().any { it.id == theme && it.status == "open" })
            assertTrue(api.themes().any { it.id == closed && it.status == "closed" })
            when (stage) {
                "pending" -> {
                    val warm = version(true)
                    val cool = version(false)
                    try {
                        val key = UUID.randomUUID().toString()
                        val first = api.submit(theme, warmTitle, warm, key, publicAudience = true)
                        assertEquals("pending", first.status)
                        // Replay identical bytes/UUID, including after a lost success response.
                        assertEquals(first.id, api.submit(theme, warmTitle, warm, key, publicAudience = true).id)
                        expectFailure(409, "SUBMISSION_ID_CONFLICT") { api.submit(theme, warmTitle, cool, key, publicAudience = true) }
                        expectFailure(409, "THEME_CLOSED") { api.submit(closed, coolTitle, cool, UUID.randomUUID().toString()) }
                        val other = api.submit(theme, coolTitle, cool, UUID.randomUUID().toString())
                        assertFalse(first.id == other.id)
                        assertEquals(1, api.myWorks().items.count { it.title == warmTitle })
                        val warmDetail = api.detail(first.id)
                        val display = requireNotNull(warmDetail.displayUrl)
                        checkColor(api.image(display), true)
                        checkColor(api.image(api.detail(other.id).displayUrl!!), false)
                        val oldSession = api.forCurrentUser()
                        api.logout()
                        assertNull(api.user)
                        val guest = api.forGallery()
                        assertTrue(guest.themes().any { it.id == theme })
                        assertFalse(guest.works(theme).items.any { it.id == first.id })
                        expectFailure(401, "AUTH_REQUIRED") { guest.myWorks() }
                        expectFailure(404, "WORK_NOT_FOUND") { guest.image(display) }
                        b()
                        expectFailure(401, "AUTH_REQUIRED") { oldSession.withdraw(first.id) }
                        assertFalse(api.works(theme).items.any { it.id in setOf(first.id, other.id) })
                        expectFailure(404, "WORK_NOT_FOUND") { api.detail(first.id) }
                        expectFailure(404, "WORK_NOT_FOUND") { api.image(warmDetail.thumbnailUrl!!) }
                        expectFailure(404, "WORK_NOT_FOUND") { api.image(display) }
                        expectFailure(404, "WORK_NOT_FOUND") { api.withdraw(first.id) }
                    } finally { warm.delete(); cool.delete() }
                }
                "published" -> {
                    val my = api.myWorks().items
                    val cool = my.single { it.title == coolTitle }
                    val warm = my.single { it.title == warmTitle }
                    assertEquals("rejected", cool.status)
                    assertTrue(cool.reason.orEmpty().isNotBlank())
                    assertEquals("published", warm.status)
                    assertTrue(warm.featured)
                    api.logout()
                    b()
                    assertTrue(api.works(theme, true).items.any { it.id == warm.id })
                    assertEquals(warm.thumbnailUrl, api.themes().single { it.id == theme }.coverThumbnailUrl)
                    expectFailure(404, "WORK_NOT_FOUND") { api.detail(cool.id) }
                    val detail = api.detail(warm.id)
                    assertNull(detail.reason)
                    val display = requireNotNull(detail.displayUrl)
                    val thumb = requireNotNull(detail.thumbnailUrl)
                    checkColor(api.image(display), true)
                    checkColor(api.image(thumb), true)
                    api.logout()
                    val guest = api.forGallery()
                    assertTrue(guest.works(theme).items.any { it.id == warm.id })
                    assertEquals(warm.id, guest.detail(warm.id).id)
                    checkColor(guest.image(thumb), true)
                    a()
                    assertEquals("withdrawn", api.withdraw(warm.id).status)
                    assertEquals("withdrawn", api.withdraw(warm.id).status)
                    assertNull(api.detail(warm.id).displayUrl)
                    api.logout()
                    b()
                    assertFalse(api.works(theme).items.any { it.id == warm.id })
                    assertFalse(api.works(theme, true).items.any { it.id == warm.id })
                    expectFailure(404, "WORK_NOT_FOUND") { api.image(display) }
                    expectFailure(404, "WORK_NOT_FOUND") { api.image(thumb) }
                }
                else -> error("Unknown stage")
            }
        } finally {
            try { api.logout() } finally { api.setBaseUrl(oldAddress) }
        }
    }
}
