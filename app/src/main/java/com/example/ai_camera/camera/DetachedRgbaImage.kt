package com.example.ai_camera.camera

import android.graphics.Rect
import androidx.core.util.Pools
import androidx.camera.core.ImageProxy
import com.example.ai_camera.tracking.TargetAppearanceRequest
import com.example.ai_camera.tracking.GrayFrame
import java.nio.ByteBuffer

/** Owns a bounded pixel copy. Metadata is snapshotted before the CameraX buffer is closed. */
class DetachedRgbaImage private constructor(
    source: ImageProxy,
    private val bytes: ByteArray,
    private val savedCrop: Rect,
    private var bufferPool: Pools.SynchronizedPool<ByteArray>?,
    val capturedAtMs: Long,
    val appearanceRequest: TargetAppearanceRequest?,
    val recoverySource: GrayFrame?,
) : ImageProxy {
    private val savedWidth = source.width
    private val savedHeight = source.height
    private val savedFormat = source.format
    private val savedSensorTimestampNs: Long = source.imageInfo.timestamp
    private val rotation = source.imageInfo.rotationDegrees
    private val matrix = android.graphics.Matrix(source.imageInfo.sensorToBufferTransformMatrix)
    // ImageInfo mandates tag/EXIF methods whose types are marked library-internal.
    // This copy is only an inference input, never a CameraX capture/EXIF input.
    @android.annotation.SuppressLint("RestrictedApi")
    private val savedInfo = object : androidx.camera.core.ImageInfo {
        override fun getTimestamp(): Long = savedSensorTimestampNs
        override fun getRotationDegrees() = rotation
        override fun getSensorToBufferTransformMatrix() = android.graphics.Matrix(matrix)
        override fun getTagBundle() = androidx.camera.core.impl.TagBundle.emptyBundle()
        override fun populateExifData(builder: androidx.camera.core.impl.utils.ExifData.Builder) = Unit
    }
    private val copiedPlane = object : ImageProxy.PlaneProxy {
        override fun getBuffer(): ByteBuffer = ByteBuffer.wrap(bytes)
        override fun getRowStride(): Int = savedWidth * 4
        override fun getPixelStride(): Int = 4
    }
    override fun getWidth() = savedWidth
    override fun getHeight() = savedHeight
    override fun getFormat() = savedFormat
    override fun getImageInfo() = savedInfo
    override fun getCropRect() = Rect(savedCrop)
    override fun setCropRect(rect: Rect?) { if (rect != null) savedCrop.set(rect) }
    override fun getPlanes(): Array<ImageProxy.PlaneProxy> = arrayOf(copiedPlane)
    @androidx.camera.core.ExperimentalGetImage
    override fun getImage(): android.media.Image? = null
    @Synchronized override fun close() {
        bufferPool?.release(bytes)
        bufferPool = null
    }

    companion object {
        fun copyFrom(
            image: ImageProxy, capturedAtMs: Long, appearanceRequest: TargetAppearanceRequest? = null,
            bufferPool: Pools.SynchronizedPool<ByteArray>? = null,
            recoverySource: GrayFrame? = null,
        ): DetachedRgbaImage {
            require(image.format == android.graphics.PixelFormat.RGBA_8888)
            val size = image.width * image.height * 4
            val bytes = bufferPool?.acquire()?.takeIf { it.size == size } ?: ByteArray(size)
            val plane = image.planes[0]
            val buffer = plane.buffer.duplicate()
            val start = buffer.position()
            if (plane.pixelStride == 4 && plane.rowStride == image.width * 4) {
                buffer.get(bytes)
            } else for (y in 0 until image.height) {
                if (plane.pixelStride == 4) {
                    buffer.position(start + y * plane.rowStride)
                    buffer.get(bytes, y * image.width * 4, image.width * 4)
                } else for (x in 0 until image.width) {
                    buffer.position(start + y * plane.rowStride + x * plane.pixelStride)
                    buffer.get(bytes, (y * image.width + x) * 4, 4)
                }
            }
            return DetachedRgbaImage(image, bytes, Rect(image.cropRect), bufferPool, capturedAtMs, appearanceRequest, recoverySource)
        }
    }
}
