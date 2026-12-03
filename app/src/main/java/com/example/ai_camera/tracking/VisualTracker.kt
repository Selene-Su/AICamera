package com.example.ai_camera.tracking

import com.example.ai_camera.guidance.NormalizedBox
import com.example.ai_camera.guidance.NormalizedPoint
import com.example.ai_camera.diagnostics.PipelineDiagnostics
import org.opencv.android.OpenCVLoader
import org.opencv.calib3d.Calib3d
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.max

/** Optical flow result is an observation, never proof of object identity. */
data class TrackingResult(
    val box: NormalizedBox?, val quality: Float, val status: Status,
    val sensorTimestampNs: Long, val appUptimeMs: Long, val epoch: Long,
    val cameraSessionId: Int, val reason: String, val seedId: Long,
    val featureCount: Int = 0, val replenishedFeatures: Int = 0, val frameId: Long = 0L,
    val anchor: TrackedAnchor? = null,
) {
    enum class Status { TRACKING, LOST }
}

/**
 * Owns one worker and at most one pending frame and one seed. submit transfers the
 * array: the caller must not mutate it. Results run on the tracker worker; callers
 * must bound UI dispatch and reject stale epoch/session. No ImageProxy is retained.
 * Seed is matched by exact sensor timestamp and epoch in a bounded history and
 * replayed through retained frames. A missing seed is never projected onto a later frame.
 */
class VisualTracker(private val onResult: (TrackingResult) -> Unit) : AutoCloseable {
    private data class Seed(val box: NormalizedBox, val timestamp: Long, val epoch: Long, val generation: Long,
                            val id: Long, val cameraSessionId: Int, val sourceFrame: GrayFrame?)
    private val executor = Executors.newSingleThreadExecutor()
    private val lock = Any()
    private var closed = false
    private var scheduled = false
    private var generation = 0L
    private var nextSeedId = 0L
    private var pendingFrame: GrayFrame? = null
    // Alias of the one frame already owned by the worker, guarded by lock for exact seed capture.
    private var runningFrame: GrayFrame? = null
    private var pendingSeed: Seed? = null
    private var resetPending = false
    private val history = TrackingFrameHistory() // Guarded by lock, including during worker snapshots.
    private val observedBoxes = LinkedHashMap<Long, NormalizedBox>()

    private val observedAnchors = LinkedHashMap<Long, TrackedAnchor>()

    fun observedAnchorAt(sensorTimestampNs: Long, seedId: Long): TrackedAnchor? = synchronized(lock) {
        if (seedId == nextSeedId) observedAnchors[sensorTimestampNs] else null
    }

    /** Only a verified LK box from the same selection and sensor image can refine an encoder crop. */
    fun observedBoxAt(sensorTimestampNs: Long, seedId: Long): NormalizedBox? = synchronized(lock) {
        if (seedId == nextSeedId) observedBoxes[sensorTimestampNs] else null
    }

    fun recentFrameForTap(epoch: Long, atMs: Long): GrayFrame? = synchronized(lock) {
        if (closed) null else history.recentFrameForTap(epoch, atMs)
    }
    // Only the worker accesses the following native state.
    private var previous: Mat? = null
    private var points: MatOfPoint2f? = null
    private var footprint: TrackingFootprint? = null
    private var activePoint: NormalizedPoint? = null
    private var observedScale = 1f
    private var seedZoom = 1f
    private var reconciledZoom = 1f
    private var latestAnchor: TrackedAnchor? = null
    private var activeFrame: GrayFrame? = null
    private var activeGeneration = -1L
    private var activeSeedId = 0L
    private var nativeAvailable: Boolean? = null
    private var flowSteps = 0
    private var lastReplenished = 0

    fun submit(frame: GrayFrame) = synchronized(lock) {
        if (closed) return
        history.record(frame)
        pendingFrame = frame
        scheduleLocked()
    }

    fun seed(box: NormalizedBox, sensorTimestampNs: Long, epoch: Long, cameraSessionId: Int = -1,
             recoverySource: GrayFrame? = null): Long = synchronized(lock) {
        if (closed) return 0L
        generation++
        observedBoxes.clear(); observedAnchors.clear()
        val id = ++nextSeedId
        val matchesSource: (GrayFrame) -> Boolean = { frame ->
            frame.sensorTimestampNs == sensorTimestampNs && frame.epoch == epoch &&
                (cameraSessionId < 0 || frame.cameraSessionId == cameraSessionId)
        }
        // A later submit may replace pendingFrame before the worker starts the seed. Preserve only
        // the exact immutable source, including the narrow interval after the worker dequeues it.
        val source = recoverySource?.takeIf(matchesSource) ?: history.source(sensorTimestampNs, epoch, cameraSessionId)
            ?: pendingFrame?.takeIf(matchesSource) ?: runningFrame?.takeIf(matchesSource)
        pendingSeed = Seed(box, sensorTimestampNs, epoch, generation, id, cameraSessionId, source)
        scheduleLocked()
        id
    }

    fun reset() = synchronized(lock) {
        if (closed) return
        generation++
        observedBoxes.clear(); observedAnchors.clear()
        pendingSeed = null
        resetPending = true
        scheduleLocked()
    }

    private fun scheduleLocked() {
        if (scheduled) return
        scheduled = true
        executor.execute { drain() }
    }

    private fun drain() {
        while (true) {
            val action = synchronized(lock) {
                when {
                    closed -> { scheduled = false; null }
                    resetPending -> { resetPending = false; Action.Reset }
                    pendingSeed != null && pendingFrame?.let { frame ->
                        val seed = checkNotNull(pendingSeed)
                        frame.sensorTimestampNs == seed.timestamp && frame.epoch == seed.epoch &&
                            (seed.cameraSessionId < 0 || frame.cameraSessionId == seed.cameraSessionId)
                    } == true ->
                        Action.Frame(checkNotNull(pendingFrame).also { pendingFrame = null; runningFrame = it }, generation)
                    pendingSeed != null -> Action.Start(checkNotNull(pendingSeed).also { pendingSeed = null })
                    pendingFrame != null -> Action.Frame(checkNotNull(pendingFrame).also { pendingFrame = null; runningFrame = it }, generation)
                    else -> { scheduled = false; null }
                }
            } ?: break
            try {
                when (action) {
                    Action.Reset -> clearActive()
                    is Action.Frame -> handleFrame(action.frame, action.generation)
                    is Action.Start -> handleSeed(action.seed)
                }
            } catch (_: RuntimeException) {
                failAction(action, "tracking_error")
            } catch (_: LinkageError) {
                nativeAvailable = false
                failAction(action, "opencv_unavailable")
            } catch (_: OutOfMemoryError) {
                // Drop queued work and native buffers; remain available for an explicit later seed.
                // Do not fabricate a live box or retain a permanently scheduled worker.
                try { failAction(action, "memory_pressure") } catch (_: OutOfMemoryError) { clearActive() }
                synchronized(lock) {
                    // A re-selection can arrive while the previous native operation is failing.
                    if (pendingSeed == null && !resetPending) {
                        pendingFrame = null
                        history.clear()
                        observedBoxes.clear(); observedAnchors.clear()
                    }
                }
            } finally {
                if (action is Action.Frame) synchronized(lock) {
                    if (runningFrame === action.frame) runningFrame = null
                }
            }
        }
        if (synchronized(lock) { closed }) clearActive()
    }

    private sealed class Action {
        data object Reset : Action()
        data class Frame(val frame: GrayFrame, val generation: Long) : Action()
        data class Start(val seed: Seed) : Action()
    }

    private fun validGeneration(value: Long) = synchronized(lock) { !closed && generation == value }

    private fun failAction(action: Action, reason: String) {
        val seed = (action as? Action.Start)?.seed
        val frame = (action as? Action.Frame)?.frame ?: activeFrame ?:
            seed?.let { synchronized(lock) { history.latest(it.epoch, it.cameraSessionId) } }
        val version = (action as? Action.Frame)?.generation ?: seed?.generation
        clearActive()
        if (version == null || !validGeneration(version)) return
        if (seed != null) activeSeedId = seed.id
        if (frame != null) emit(frame, null, 0f, TrackingResult.Status.LOST, reason, version)
        else if (seed != null) onResult(TrackingResult(null, 0f, TrackingResult.Status.LOST,
            seed.timestamp, android.os.SystemClock.uptimeMillis(), seed.epoch, seed.cameraSessionId, reason, seed.id))
    }

    // LK compares two exposures. CameraX can deliver adjacent exposures far apart in app
    // time while the CPU is busy. UI freshness is checked independently at presentation.
    private fun contiguous(last: GrayFrame, frame: GrayFrame) =
        frame.epoch == last.epoch && frame.cameraSessionId == last.cameraSessionId &&
            frame.width == last.width && frame.height == last.height &&
            frame.sensorTimestampNs - last.sensorTimestampNs in 1L..(MAX_GAP_MS * 1_000_000L) &&
            frame.appUptimeMs >= last.appUptimeMs

    private fun handleFrame(frame: GrayFrame, version: Long) {
        if (!validGeneration(version)) return
        // Load native libraries while the user is choosing a subject. Ingress keeps recording
        // source frames even if this initialization blocks the tracking worker for seconds.
        if (nativeAvailable == null) nativeAvailable = OpenCVLoader.initLocal()
        val last = activeFrame ?: return
        if (activeGeneration != version) { clearActive(); return }
        if (frame.epoch == last.epoch && frame.cameraSessionId == last.cameraSessionId) {
            if (frame.sensorTimestampNs == last.sensorTimestampNs) return // Already consumed during seed replay.
            if (frame.sensorTimestampNs - last.sensorTimestampNs > MAX_GAP_MS * 1_000_000L) {
                replayTo(last, frame, version)
                return
            }
        }
        if (!contiguous(last, frame)) {
            clearActive()
            emit(frame, null, 0f, TrackingResult.Status.LOST, "frame_discontinuity", version)
            return
        }
        advance(frame, version)
    }

    private fun handleSeed(seed: Seed) {
        if (!validGeneration(seed.generation)) return
        clearActive()
        activeSeedId = seed.id
        val frame = seed.sourceFrame ?: synchronized(lock) {
            history.source(seed.timestamp, seed.epoch, seed.cameraSessionId)
        }
        if (frame == null) {
            val latest = synchronized(lock) { history.latest(seed.epoch, seed.cameraSessionId) }
            if (latest != null) emit(latest, null, 0f, TrackingResult.Status.LOST, "seed_frame_unavailable", seed.generation)
            else if (validGeneration(seed.generation)) onResult(TrackingResult(null, 0f, TrackingResult.Status.LOST,
                seed.timestamp, android.os.SystemClock.uptimeMillis(), seed.epoch, seed.cameraSessionId, "seed_frame_unavailable", seed.id))
            return
        }
        if (nativeAvailable == null) nativeAvailable = OpenCVLoader.initLocal()
        if (nativeAvailable != true) {
            emit(frame, null, 0f, TrackingResult.Status.LOST, "opencv_unavailable", seed.generation)
            return
        }
        val box = seed.box
        if (!TrackingGeometry.validBox(box)) {
            emit(frame, null, 0f, TrackingResult.Status.LOST, "invalid_seed", seed.generation)
            return
        }
        val gray = asMat(frame)
        var grayAdopted = false
        var mask: Mat? = null
        var corners: MatOfPoint? = null
        try {
            mask = Mat.zeros(frame.height, frame.width, CvType.CV_8UC1)
            corners = MatOfPoint()
            val left = (box.left * frame.width).toInt().coerceIn(0, frame.width - 1)
            val top = (box.top * frame.height).toInt().coerceIn(0, frame.height - 1)
            val right = (box.right * frame.width).toInt().coerceIn(left + 1, frame.width)
            val bottom = (box.bottom * frame.height).toInt().coerceIn(top + 1, frame.height)
            val roi = mask.submat(Rect(left, top, right - left, bottom - top))
            try { roi.setTo(Scalar(255.0)) } finally { roi.release() }
            Imgproc.goodFeaturesToTrack(gray, corners, MAX_FEATURES, 0.01, 5.0, mask)
            val initial = corners.toArray()
            if (initial.size < MIN_FEATURES || !hasSpread(initial.toList(), box, frame.width, frame.height)) {
                emit(frame, null, 0f, TrackingResult.Status.LOST, "insufficient_texture", seed.generation)
                return
            }
            previous = gray
            grayAdopted = true
            points = MatOfPoint2f(*initial)
            footprint = TrackingFootprint.from(box, frame.width, frame.height)
            // A specific textured landmark survives cropping; the center of a clipped box does not.
            val corner = initial.minBy { hypot(it.x / frame.width - box.centerX,
                it.y / frame.height - (box.top + box.height * .36f)) }
            activePoint = NormalizedPoint((corner.x / frame.width).toFloat(), (corner.y / frame.height).toFloat())
            seedZoom = frame.zoomRatio
            reconciledZoom = seedZoom
            observedScale = 1f
            activeFrame = frame
            activeGeneration = seed.generation
            flowSteps = 0; lastReplenished = 0
            val latest = synchronized(lock) { history.latest(seed.epoch, seed.cameraSessionId) }
            if (latest != null) replayTo(frame, latest, seed.generation)
        } finally { if (!grayAdopted) gray.release(); mask?.release(); corners?.release() }
    }

    private fun replayTo(source: GrayFrame, end: GrayFrame, version: Long) {
        val frames = synchronized(lock) { history.replay(source, end) }
        for ((index, frame) in frames.withIndex()) {
            if (activeFrame == null || !validGeneration(version)) break
            handleReplay(frame, version, index == frames.lastIndex)
        }
    }

    private fun handleReplay(frame: GrayFrame, version: Long, publish: Boolean) {
        val last = activeFrame ?: return
        if (!contiguous(last, frame)) {
            clearActive(); emit(frame, null, 0f, TrackingResult.Status.LOST, "frame_discontinuity", version); return
        }
        advance(frame, version, publish)
    }

    private fun advance(frame: GrayFrame, version: Long, publish: Boolean = true) {
        PipelineDiagnostics.mark(frame.frameId, "tracker_start")
        val old = previous ?: return
        val before = points ?: return
        val region = footprint ?: return
        val box = region.box
        val current = asMat(frame)
        var adopted = false
        var warped: Mat? = null
        var resizedPoints: MatOfPoint2f? = null
        var forward: MatOfPoint2f? = null; var backward: MatOfPoint2f? = null
        var forwardStatus: MatOfByte? = null; var backwardStatus: MatOfByte? = null
        var error: MatOfFloat? = null; var backError: MatOfFloat? = null
        var inliers: Mat? = null
        var oldGood: MatOfPoint2f? = null; var newGood: MatOfPoint2f? = null; var affine: Mat? = null
        try {
            forward = MatOfPoint2f(); backward = MatOfPoint2f()
            forwardStatus = MatOfByte(); backwardStatus = MatOfByte()
            error = MatOfFloat(); backError = MatOfFloat(); inliers = Mat()
            val source = checkNotNull(activeFrame)
            val hint = zoomHint(source, frame, reconciledZoom)
            var src = before.toArray()
            if (hint != 1.0) {
                // Digital zoom moves pixels about the optical center. Bring the old image to the
                // predicted magnification before measuring the residual pan with normal FB-LK.
                val cx = (frame.width - 1) * .5
                val cy = (frame.height - 1) * .5
                val warp = Mat(2, 3, CvType.CV_64F)
                try {
                    warp.put(0, 0, hint, 0.0, cx * (1 - hint), 0.0, hint, cy * (1 - hint))
                    warped = Mat()
                    Imgproc.warpAffine(old, warped, warp, current.size())
                } finally { warp.release() }
                fun scaled(p: Point) = Point(cx + (p.x - cx) * hint, cy + (p.y - cy) * hint)
                src = src.filter { val p = scaled(it)
                    p.x >= 1 && p.x < frame.width - 1 && p.y >= 1 && p.y < frame.height - 1 }.toTypedArray()
                if (src.size < MIN_FEATURES) {
                    clearActive(); emit(frame, null, 0f, TrackingResult.Status.LOST, "zoom_support_lost", version); return
                }
                resizedPoints = MatOfPoint2f(*src.map(::scaled).toTypedArray())
            }
            val lkSource = warped ?: old
            val lkPoints = resizedPoints ?: before
            Video.calcOpticalFlowPyrLK(lkSource, current, lkPoints, forward, forwardStatus, error, Size(21.0, 21.0), 3)
            Video.calcOpticalFlowPyrLK(current, lkSource, forward, backward, backwardStatus, backError, Size(21.0, 21.0), 3)
            val seeds = resizedPoints?.toArray() ?: src
            val dst = forward.toArray(); val back = backward.toArray()
            val fs = forwardStatus.toArray(); val bs = backwardStatus.toArray()
            val original = mutableListOf<Point>(); val moved = mutableListOf<Point>()
            for (i in 0 until minOf(src.size, dst.size, back.size, fs.size, bs.size)) {
                if (fs[i].toInt() != 0 && bs[i].toInt() != 0 &&
                    hypot(seeds[i].x - back[i].x, seeds[i].y - back[i].y) <= FB_ERROR_PX &&
                    dst[i].x >= 0.0 && dst[i].x < frame.width && dst[i].y >= 0.0 && dst[i].y < frame.height) {
                    original.add(src[i]); moved.add(dst[i])
                }
            }
            if (original.size < MIN_FEATURES || original.size.toFloat() / src.size < MIN_SURVIVAL ||
                !hasSpread(original, box, frame.width, frame.height)) {
                clearActive(); emit(frame, null, 0f, TrackingResult.Status.LOST, "flow_unreliable", version); return
            }
            oldGood = MatOfPoint2f(*original.toTypedArray()); newGood = MatOfPoint2f(*moved.toTypedArray())
            affine = Calib3d.estimateAffinePartial2D(oldGood, newGood, inliers, Calib3d.RANSAC, 2.5)
            if (affine.empty()) { clearActive(); emit(frame, null, 0f, TrackingResult.Status.LOST, "transform_failed", version); return }
            val flags = ByteArray(inliers.total().toInt())
            inliers.get(0, 0, flags)
            val m = DoubleArray(6)
            affine.get(0, 0, m)
            val nextRegion = region.transform(
                m[0], m[1], m[2], m[3], m[4], m[5], expectedScale = hint,
                allowClipping = frame.zoomRatio != seedZoom)
            val transformed = nextRegion?.box
            // Restrict support to the current target. Background points must not take over the affine fit.
            val retained = moved.filterIndexed { i, point -> i < flags.size && flags[i].toInt() != 0 &&
                nextRegion != null && nextRegion.contains(point.x, point.y) }
            val quality = retained.size.toFloat() / src.size
            if (retained.size < MIN_FEATURES || retained.size.toFloat() / moved.size < MIN_INLIER ||
                nextRegion == null || transformed == null || !hasSpread(retained, transformed, frame.width, frame.height)) {
                clearActive(); emit(frame, null, quality, TrackingResult.Status.LOST, "transform_unreliable", version); return
            }
            flowSteps++
            val replenished = if (retained.size < REPLENISH_BELOW || flowSteps % REPLENISH_INTERVAL == 0)
                replenish(current, retained, nextRegion, frame.width, frame.height) else retained
            // Quality reflects verified old tracks, not the newly discovered points.
            lastReplenished = replenished.size - retained.size
            before.release(); old.release()
            points = MatOfPoint2f(*replenished.toTypedArray()); previous = current; adopted = true
            footprint = nextRegion; activeFrame = frame
            val measuredScale = hypot(m[0], m[3]).toFloat()
            observedScale *= measuredScale
            if (abs(frame.zoomRatio / reconciledZoom - 1f) > .04f) {
                reconciledZoom *= measuredScale
                if (abs(frame.zoomRatio / reconciledZoom - 1f) <= .04f) reconciledZoom = frame.zoomRatio
            }
            activePoint = activePoint?.let { p ->
                val x = p.x * frame.width
                val y = p.y * frame.height
                NormalizedPoint(((m[0] * x + m[1] * y + m[2]) / frame.width).toFloat(),
                    ((m[3] * x + m[4] * y + m[5]) / frame.height).toFloat())
            }
            latestAnchor = activePoint?.takeIf { p -> quality >= .60f &&
                p.x in transformed.left..transformed.right && p.y in transformed.top..transformed.bottom &&
                retained.any { hypot(it.x / frame.width - p.x, it.y / frame.height - p.y) < .09 } }
                ?.let { TrackedAnchor(it, observedScale, activeSeedId, frame.zoomRatio, transformed, frame) }
            if (quality >= .78f) synchronized(lock) {
                if (generation == version && !closed) {
                    latestAnchor?.let { observedAnchors[frame.sensorTimestampNs] = it }
                    if (observedAnchors.size > 40) observedAnchors.remove(observedAnchors.keys.first())
                    observedBoxes[frame.sensorTimestampNs] = transformed
                    if (observedBoxes.size > 64) observedBoxes.remove(observedBoxes.keys.first())
                }
            }
            if (publish) emit(frame, transformed, quality, TrackingResult.Status.TRACKING, "flow", version)
        } finally {
            if (!adopted) current.release()
            warped?.release(); resizedPoints?.release()
            forward?.release(); backward?.release(); forwardStatus?.release(); backwardStatus?.release()
            error?.release(); backError?.release(); inliers?.release(); oldGood?.release(); newGood?.release(); affine?.release()
            PipelineDiagnostics.mark(frame.frameId, "tracker_end")
        }
    }

    /** Detect fresh corners only in the inner ROI, with exclusion disks around verified survivors. */
    private fun replenish(gray: Mat, retained: List<Point>, region: TrackingFootprint, width: Int, height: Int): List<Point> {
        val box = region.box
        if (retained.size >= MAX_FEATURES) return retained
        val mask = Mat.zeros(height, width, CvType.CV_8UC1)
        val corners = MatOfPoint()
        try {
            val insetX = box.width * width * .08f
            val insetY = box.height * height * .08f
            val left = (box.left * width + insetX).toInt().coerceIn(0, width - 1)
            val top = (box.top * height + insetY).toInt().coerceIn(0, height - 1)
            val right = (box.right * width - insetX).toInt().coerceIn(left + 1, width)
            val bottom = (box.bottom * height - insetY).toInt().coerceIn(top + 1, height)
            val roi = mask.submat(Rect(left, top, right - left, bottom - top))
            try { roi.setTo(Scalar(255.0)) } finally { roi.release() }
            retained.forEach { Imgproc.circle(mask, it, 6, Scalar(0.0), -1) }
            Imgproc.goodFeaturesToTrack(gray, corners, MAX_FEATURES - retained.size, .015, 6.0, mask)
            return retained + corners.toArray().filter { region.contains(it.x, it.y) }
        } finally { corners.release(); mask.release() }
    }

    /** A zoom request can precede the sensor pixels. Compare the old view with several centered
     * rescalings before using a camera-reported change as an LK initializer. */
    private fun zoomHint(old: GrayFrame, new: GrayFrame, previousZoom: Float): Double {
        val ratio = (new.zoomRatio / previousZoom).toDouble()
        if (ratio !in .1..10.0 || abs(ratio - 1.0) < .06) return 1.0
        fun agreement(scale: Double): Double {
            var a = 0.0; var b = 0.0; var aa = 0.0; var bb = 0.0; var ab = 0.0
            var count = 0
            for (row in 1..15) for (col in 1..15) {
                val x = col / 16.0
                val y = row / 16.0
                val sx = .5 + (x - .5) / scale
                val sy = .5 + (y - .5) / scale
                if (sx !in .01..0.99 || sy !in .01..0.99) continue
                val u = old.pixels[(sy * (old.height - 1)).roundToInt() * old.width +
                    (sx * (old.width - 1)).roundToInt()].toInt() and 255
                val v = new.pixels[(y * (new.height - 1)).roundToInt() * new.width +
                    (x * (new.width - 1)).roundToInt()].toInt() and 255
                a += u; b += v; aa += u * u; bb += v * v; ab += u * v; count++
            }
            if (count < 12) return -1.0
            val norm = sqrt((aa - a * a / count) * (bb - b * b / count))
            return if (norm > 1) (ab - a * b / count) / norm else -1.0
        }
        return listOf(1.0, ratio.pow(1.0 / 3), ratio.pow(2.0 / 3), ratio).maxBy(::agreement)
    }

    private fun hasSpread(points: List<Point>, box: NormalizedBox, width: Int, height: Int): Boolean {
        if (points.size < MIN_FEATURES) return false
        val xSpan = points.maxOf { it.x } - points.minOf { it.x }
        val ySpan = points.maxOf { it.y } - points.minOf { it.y }
        return xSpan >= max(4.0, box.width * width * 0.2) && ySpan >= max(4.0, box.height * height * 0.2)
    }
    private fun asMat(frame: GrayFrame): Mat {
        val result = Mat(frame.height, frame.width, CvType.CV_8UC1)
        try { result.put(0, 0, frame.pixels); return result }
        catch (error: Throwable) { result.release(); throw error }
    }
    private fun emit(frame: GrayFrame, box: NormalizedBox?, quality: Float, status: TrackingResult.Status, reason: String, version: Long) {
        if (validGeneration(version)) {
            val featureCount = if (status == TrackingResult.Status.TRACKING) points?.total()?.toInt() ?: 0 else 0
            PipelineDiagnostics.gauge("tracking_features", featureCount)
            if (lastReplenished > 0) PipelineDiagnostics.count("tracking_features_replenished", lastReplenished.toLong())
            PipelineDiagnostics.mark(frame.frameId, "tracker_result", "status=$status;reason=$reason;quality=$quality;features=$featureCount;replenished=$lastReplenished")
            if (status == TrackingResult.Status.TRACKING) PipelineDiagnostics.mark(frame.frameId, "tracker_update")
            onResult(TrackingResult(box, quality, status, frame.sensorTimestampNs,
                frame.appUptimeMs, frame.epoch, frame.cameraSessionId, reason, activeSeedId,
                featureCount, lastReplenished, frame.frameId, latestAnchor.takeIf { status == TrackingResult.Status.TRACKING }))
        }
    }
    private fun clearActive() {
        previous?.release(); previous = null; points?.release(); points = null
        footprint = null; activePoint = null; latestAnchor = null; activeFrame = null; activeGeneration = -1
        flowSteps = 0; lastReplenished = 0
    }
    /** A fence for callers that stop frame ingress during an instrumented step. */
    @androidx.annotation.VisibleForTesting
    internal fun afterQueuedWork(action: Runnable) = executor.execute(action)

    override fun close() {
        synchronized(lock) { if (closed) return; closed = true; generation++; pendingFrame = null; pendingSeed = null; runningFrame = null; history.clear() }
        // Enqueue cleanup after any currently executing native call, never block main thread.
        executor.execute { clearActive() }
        executor.shutdown()
    }
    private companion object {
        const val MAX_GAP_MS = 500L
        const val MAX_FEATURES = 80
        const val MIN_FEATURES = 6
        const val REPLENISH_BELOW = 44
        const val REPLENISH_INTERVAL = 8
        const val FB_ERROR_PX = 1.5
        const val MIN_SURVIVAL = .35f
        const val MIN_INLIER = .6f
    }
}
