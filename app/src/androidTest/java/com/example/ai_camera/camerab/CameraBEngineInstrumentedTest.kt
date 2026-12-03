package com.example.ai_camera.camerab

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.webkit.WebView
import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.filter.LookCatalog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Suppress("DEPRECATION")
class CameraBEngineInstrumentedTest : InstrumentationTestCase() {
    fun testUnscorableTrialKeepsFramingAndOriginal() {
        val context = instrumentation.targetContext
        val transparent = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        CameraBEngine(context).use { engine ->
            try {
                val done = CountDownLatch(1)
                var reply: JSONObject? = null
                assertTrue(engine.submit(transparent, 44L, 0, "texture", "object", NormalizedBox(.1f,.1f,.9f,.9f), 1f) {
                    reply = it
                    done.countDown()
                })
                assertTrue(done.await(75, TimeUnit.SECONDS))
                val response = checkNotNull(reply)
                assertEquals("ok", response.getString("status"))
                val group = response.getJSONArray("compositions").getJSONObject(0)
                assertEquals(1, group.getJSONArray("looks").length())
                assertEquals("original", group.getString("recommendedLookId"))
                assertTrue(group.getString("lookError").isNotBlank())
                val original = group.getJSONArray("looks").getJSONObject(0)
                assertTrue(original.isNull("lookScore"))
                assertEquals(0.0, original.getJSONObject("recipe").getDouble("strength"), 0.0)
            } finally { transparent.recycle() }
        }
    }

    fun testReducedReferenceAtIntermediateZoomAndEdgeKeep() {
        val source = instrumentation.context.assets.open("runtime/camera_b_still_life.jpg").use {
            checkNotNull(BitmapFactory.decodeStream(it))
        }
        val preview = Bitmap.createScaledBitmap(source,320,427,true)
        val effectiveShortSide = (minOf(source.width,source.height) / 1.6f).toInt()
        source.recycle()
        try {
            CameraBEngine(instrumentation.targetContext).use { engine ->
                fun analyze(id: Long,box: NormalizedBox): JSONObject {
                    val done = CountDownLatch(1)
                    var result: JSONObject? = null
                    assertTrue(engine.submit(preview,id,50,"still-life","object",box,4f,
                        referenceZoom = 1.6f, sourceShortSide = effectiveShortSide) {
                        result = it
                        done.countDown()
                    })
                    assertTrue(done.await(75,TimeUnit.SECONDS))
                    return checkNotNull(result).also { assertEquals("model",it.getString("framingStatus")) }
                }
                val groups = analyze(45,NormalizedBox(.39f,.42f,.65f,.60f)).getJSONArray("compositions")
                val zooms = (0 until groups.length()).map { groups.getJSONObject(it).getDouble("zoomRatio") }
                assertTrue(zooms.any { kotlin.math.abs(it-1.6) < .001 })
                assertTrue("Expected an intermediate command within the 480-pixel budget: $zooms",
                    zooms.any { it in 1.65..1.95 } && zooms.all { it <= 2.001 })
                val edge = analyze(46,NormalizedBox(0f,.06f,.96f,.98f))
                assertTrue(edge.isNull("guidance"))
                assertEquals(1,edge.getJSONArray("compositions").length())
                assertEquals(1.6,edge.getJSONArray("compositions").getJSONObject(0).getDouble("zoomRatio"),.001)
            }
        } finally { preview.recycle() }
    }

    fun testOfflineWebViewModelsReturnZoomsAndGradedLooks() {
        val context = instrumentation.targetContext
        // Full-resolution terrace scene from the web prototype, with its original subject box.
        val fixture = instrumentation.context.assets.open("runtime/camera_b_terrace.jpg").use {
            checkNotNull(BitmapFactory.decodeStream(it))
        }
        val engine = CameraBEngine(context)
        val cases = JSONArray()
        val report = JSONObject().put("model", Build.MODEL).put("android", Build.VERSION.RELEASE)
            .put("webView", if (Build.VERSION.SDK_INT >= 26) WebView.getCurrentWebViewPackage()?.versionName else null)
            .put("fixture", "camera_b_terrace.jpg").put("sourceWidth", fixture.width).put("sourceHeight", fixture.height)
            .put("cases", cases)
        fun analyze(id: Long, box: NormalizedBox, guidance: Boolean): JSONObject {
            val done = CountDownLatch(1)
            var response: JSONObject? = null
            val start = SystemClock.elapsedRealtime()
            assertTrue(engine.submit(fixture, id, start, "terrace", "person", box, 3f, enableGuidance = guidance) {
                response = it
                done.countDown()
            })
            assertTrue("offline analysis timed out", done.await(75, TimeUnit.SECONDS))
            val result = checkNotNull(response) { "Bundled SDK/WebView could not return an analysis" }
            cases.put(JSONObject().put("timeMs", SystemClock.elapsedRealtime() - start).put("response", result))
            assertEquals(result.toString(), "ok", result.optString("status"))
            assertEquals(id.toString(), result.getString("sourceFrameId"))
            return result
        }
        try {
            val subject = NormalizedBox(.495f, .22f, .745f, .90f)
            val groups = analyze(41L, subject, guidance = false).getJSONArray("compositions")
            val rows = (0 until groups.length()).map { groups.getJSONObject(it) }
            assertTrue(rows.any { it.getDouble("zoomRatio") == 1.0 })
            assertTrue(rows.any { it.getDouble("zoomRatio") == 1.25 })
            for (group in rows) {
                val looks = group.getJSONArray("looks")
                assertEquals("original", looks.getJSONObject(0).getString("role"))
                assertTrue("NIMA score missing", looks.getJSONObject(0).optDouble("lookScore") in 1.0..10.0)
                assertTrue("No native filter for terrace portrait: ${group.optString("lookError")}", looks.length() in 2..3)
                for (index in 0 until looks.length()) {
                    val look = looks.getJSONObject(index)
                    val recipe = look.getJSONObject("recipe")
                    val definition = checkNotNull(LookCatalog.find(look.getString("lookId")))
                    assertEquals(definition.lookId, recipe.getString("look_id"))
                    assertEquals(LookCatalog.RECIPE_VERSION, recipe.getInt("recipe_version"))
                    assertEquals(LookCatalog.RENDERER_VERSION, recipe.getString("renderer_version"))
                    val strength = recipe.getDouble("strength").toFloat()
                    assertTrue(strength == definition.defaultStrength || strength == definition.defaultStrength * .55f)
                    assertFalse("Legacy grade leaked into Android results", look.has("config"))
                }
                assertEquals("filter", looks.getJSONObject(1).getString("role"))
            }
            val edge = analyze(42L, NormalizedBox(.015f, .015f, .745f, .91f), guidance = false)
                .getJSONArray("compositions")
            assertEquals(1, edge.length())
            assertEquals(1.0, edge.getJSONObject(0).getDouble("zoomRatio"), 0.0)
            // At 1.25× this portrait touches the centered crop's lower edge. Automatic mode
            // scores the full frame and admits zoom candidates only when the subject has margins.
            val automatic = analyze(43L, subject, guidance = true)
            assertEquals("model", automatic.getString("framingStatus"))
            val automaticGroups = automatic.getJSONArray("compositions")
            assertEquals(1, automaticGroups.length())
            val fullFrame = automaticGroups.getJSONObject(0)
            assertEquals(1.0, fullFrame.getDouble("zoomRatio"), 0.0)
            assertTrue(fullFrame.getDouble("compositionScore") > 0)
            assertTrue(fullFrame.getJSONArray("looks").length() > 1)
            report.put("passed", true)
        } finally {
            File(context.filesDir, "camera-b-offline.json").writeText(report.toString(2))
            fixture.recycle()
            engine.close()
        }
    }
}
