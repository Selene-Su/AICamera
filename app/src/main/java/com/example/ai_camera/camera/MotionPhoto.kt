package com.example.ai_camera.camera

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A bounded sample of the same cropped, upright camera stream used for still photography. */
internal class MotionBuffer {
    internal data class Frame(val time: Long, val width: Int, val height: Int, val rgb: IntArray)
    internal class Shot(val shutter: Long, val frames: MutableList<Frame>) {
        val complete = CountDownLatch(1)
    }
    private val history = ArrayDeque<Frame>()
    private var recording: Shot? = null
    @Volatile var enabled = false
        private set
    private var nextFrame = 0L
    private var session = -1

    @Synchronized fun enable(value: Boolean) {
        enabled = value
        reset()
    }
    @Synchronized fun reset() {
        history.clear()
        recording?.complete?.countDown()
        recording = null
        nextFrame = 0
    }
    @Synchronized fun offer(image: ImageProxy, mirror: Boolean, sessionId: Int) {
        if (!enabled) return
        if (session != sessionId) {
            reset()
            session = sessionId
        }
        val now = SystemClock.elapsedRealtime()
        if (now < nextFrame) return
        nextFrame = now + 95
        val bitmap = RawFilmThumbnail.copyFrom(image, mirror, 480)
        val sample = try {
            val rgb = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(rgb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            Frame(now, bitmap.width, bitmap.height, rgb)
        } finally { bitmap.recycle() }
        if (history.peekLast()?.let { it.width != sample.width || it.height != sample.height } == true) reset()
        while (history.isNotEmpty() && now - history.first.time > 850) history.removeFirst()
        history.addLast(sample)
        recording?.let { shot ->
            shot.frames.add(sample)
            if (now >= shot.shutter + 650) {
                recording = null
                shot.complete.countDown()
            }
        }
    }
    @Synchronized fun capture(): Shot? {
        if (!enabled) return null
        val now = SystemClock.elapsedRealtime()
        return Shot(now, history.filter { now - it.time < 900 }.toMutableList()).also { recording = it }
    }
    fun finish(shot: Shot): List<Frame> {
        shot.complete.await(900, TimeUnit.MILLISECONDS)
        synchronized(this) {
            if (recording === shot) recording = null
            return shot.frames.toList()
        }
    }
}

internal object MotionPhoto {
    private const val MIME = "video/avc"

    /** Encodes a short silent AVC track on the existing serial photo executor. */
    fun encode(frames: List<MotionBuffer.Frame>, file: File) {
        require(frames.size >= 2)
        val width = frames.first().width / 16 * 16
        val height = frames.first().height / 16 * 16
        val codec = MediaCodec.createEncoderByType(MIME)
        try {
            val format = MediaFormat.createVideoFormat(MIME, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, 950_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 10)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val info = MediaCodec.BufferInfo()
                var next = 0
                var track = -1
                var finished = false
                var lastProgress = SystemClock.elapsedRealtime()
                while (!finished) {
                    check(SystemClock.elapsedRealtime() - lastProgress < 2500) { "动态照片编码超时" }
                    val input = if (next <= frames.size) codec.dequeueInputBuffer(10000) else -1
                    if (input >= 0) {
                        if (next == frames.size) {
                            codec.queueInputBuffer(input, 0, 0, (frames.last().time - frames.first().time + 100) * 1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        } else {
                            val frame = frames[next]
                            val image = checkNotNull(codec.getInputImage(input))
                            val planes = image.planes
                            val buffers = planes.map { it.buffer }
                            for (y in 0 until height) {
                                val row = y * frame.height / height * frame.width
                                for (x in 0 until width) {
                                    val rgb = frame.rgb[row + x * frame.width / width]
                                    val r = rgb shr 16 and 255
                                    val g = rgb shr 8 and 255
                                    val b = rgb and 255
                                    buffers[0].put(y * planes[0].rowStride + x * planes[0].pixelStride, ((66*r + 129*g + 25*b + 128 shr 8) + 16).toByte())
                                    if (x % 2 == 0 && y % 2 == 0) {
                                        buffers[1].put(y/2 * planes[1].rowStride + x/2 * planes[1].pixelStride, ((-38*r - 74*g + 112*b + 128 shr 8) + 128).toByte())
                                        buffers[2].put(y/2 * planes[2].rowStride + x/2 * planes[2].pixelStride, ((112*r - 94*g - 18*b + 128 shr 8) + 128).toByte())
                                    }
                                }
                            }
                            codec.queueInputBuffer(input, 0, width * height * 3 / 2, (frame.time - frames.first().time) * 1000, 0)
                        }
                        next++
                        lastProgress = SystemClock.elapsedRealtime()
                    }
                    val index = codec.dequeueOutputBuffer(info, 10000)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                    } else if (index >= 0) {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            muxer.writeSampleData(track, checkNotNull(codec.getOutputBuffer(index)), info)
                        }
                        finished = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(index, false)
                        lastProgress = SystemClock.elapsedRealtime()
                    }
                }
                muxer.stop()
            } finally { muxer.release() }
        } finally { codec.release() }
    }

    /** Android Motion Photo 1.0 JPEG container. The video immediately follows the still. */
    fun combine(jpeg: File, video: File, timestampUs: Long, dest: File) {
        val xmp = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description xmlns:Camera="http://ns.google.com/photos/1.0/camera/" xmlns:Container="http://ns.google.com/photos/1.0/container/" xmlns:Item="http://ns.google.com/photos/1.0/container/item/" Camera:MotionPhoto="1" Camera:MotionPhotoVersion="1" Camera:MotionPhotoPresentationTimestampUs="$timestampUs"><Container:Directory><rdf:Seq><rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary"/></rdf:li><rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="${video.length()}"/></rdf:li></rdf:Seq></Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>"""
        val packet = ("http://ns.adobe.com/xap/1.0/\u0000" + xmp).toByteArray()
        dest.outputStream().buffered().use { output ->
            jpeg.inputStream().buffered().use { input ->
                require(input.read() == 255 && input.read() == 216)
                output.write(byteArrayOf(255.toByte(),216.toByte(),255.toByte(),225.toByte()))
                output.write((packet.size + 2) shr 8)
                output.write((packet.size + 2) and 255)
                output.write(packet)
                input.copyTo(output)
            }
            video.inputStream().use { it.copyTo(output) }
        }
    }
}
