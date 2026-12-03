package com.example.ai_camera.tracking

import android.os.SystemClock
import java.io.File
import java.io.RandomAccessFile

/** The replay thread owns this file and buffer. feed() detaches both LK and detector input before returning. */
internal class ReplayRgbaCache private constructor(
    private val file: RandomAccessFile,
    private val entries: List<Entry>,
    val length: Long,
) : AutoCloseable {
    private data class Entry(val offset: Long, val width: Int, val height: Int, val stride: Int, val size: Int)
    private val pixels = ByteArray(entries.maxOf { it.size })

    fun read(frame: ReplayFrame): ReplayImage {
        val started = SystemClock.elapsedRealtimeNanos()
        val entry = entries[frame.index]
        if (file.filePointer != entry.offset) file.seek(entry.offset)
        file.readFully(pixels, 0, entry.size)
        frame.cacheReadMs = elapsedMs(started, SystemClock.elapsedRealtimeNanos())
        return ReplayImage(entry.width, entry.height, entry.stride, pixels, frame.sensorTimestampNs)
    }

    override fun close() = file.close()

    companion object {
        fun prepare(directory: File, frames: List<ReplayFrame>): ReplayRgbaCache {
            require(frames.isNotEmpty())
            val path = File.createTempFile("tracking-replay-", ".rgba", directory)
            var file: RandomAccessFile? = null
            try {
                val handle = RandomAccessFile(path, "rw")
                file = handle
                // Android keeps an open descriptor valid after unlink. A failed decode,
                // cancelled instrumentation or killed process cannot strand a large cache file.
                check(path.delete()) { "Cannot unlink temporary RGBA input in ${directory.path}" }
                val entries = frames.mapIndexed { index, frame ->
                    require(frame.index == index)
                    decodeReplay(frame).use { image ->
                        val plane = image.planes.single()
                        val buffer = plane.buffer
                        val entry = Entry(handle.filePointer, image.width, image.height, plane.rowStride, buffer.remaining())
                        handle.write(buffer.array(), buffer.arrayOffset() + buffer.position(), entry.size)
                        entry
                    }
                }
                return ReplayRgbaCache(handle, entries, handle.length())
            } catch (failure: Throwable) {
                file?.close()
                throw failure
            } finally {
                if (path.exists()) path.delete()
            }
        }
    }
}
