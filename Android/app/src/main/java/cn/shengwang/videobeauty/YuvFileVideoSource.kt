package cn.shengwang.videobeauty

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import io.agora.base.JavaI420Buffer
import io.agora.base.NV12Buffer
import io.agora.base.VideoFrame
import io.agora.rtc2.RtcEngineEx
import java.io.BufferedInputStream
import java.nio.ByteBuffer
import java.util.concurrent.locks.LockSupport

/** Raw YUV420 layout used by the file source. */
enum class YuvFormat(val label: String) {
    I420("I420 (YUV420 planar)"),
    NV12("NV12 (YUV420 semi-planar)")
}

data class YuvSourceConfig(
    val uri: Uri,
    val width: Int,
    val height: Int,
    val fps: Int,
    val format: YuvFormat
)

/** Reads a raw YUV file and feeds one external video frame at the requested cadence. */
class YuvFileVideoSource(
    private val resolver: ContentResolver,
    private val engine: RtcEngineEx,
    private val config: YuvSourceConfig
) {
    private val tag = "YuvFileVideoSource"
    @Volatile private var stopped = true
    private var worker: Thread? = null

    fun start() {
        if (!stopped) return
        stopped = false
        worker = Thread(::run, "yuv-file-source").also {
            it.isDaemon = true
            it.start()
        }
    }

    fun stop() {
        stopped = true
        worker?.interrupt()
        worker = null
    }

    private fun run() {
        val framePeriodNs = 1_000_000_000L / config.fps
        var nextFrameNs = System.nanoTime()
        var input: BufferedInputStream? = null
        try {
            while (!stopped) {
                if (input == null) {
                    input = resolver.openInputStream(config.uri)?.buffered()
                    if (input == null) throw IllegalStateException("Unable to open YUV file")
                }
                val frameBytes = readFrame(input!!)
                if (frameBytes == null) {
                    input!!.close()
                    input = null
                    continue
                }
                push(frameBytes)
                nextFrameNs += framePeriodNs
                val waitNs = nextFrameNs - System.nanoTime()
                if (waitNs > 0) LockSupport.parkNanos(waitNs)
                else nextFrameNs = System.nanoTime()
            }
        } catch (error: Throwable) {
            if (!stopped) Log.e(tag, "YUV playback stopped", error)
        } finally {
            input?.close()
        }
    }

    private fun readFrame(input: BufferedInputStream): ByteArray? {
        val width = config.width
        val height = config.height
        val ySize = width * height
        val chromaWidth = (width + 1) / 2
        val chromaHeight = (height + 1) / 2
        val frameSize = ySize + 2 * chromaWidth * chromaHeight
        val bytes = ByteArray(frameSize)
        var offset = 0
        while (offset < frameSize && !stopped) {
            val count = input.read(bytes, offset, frameSize - offset)
            if (count < 0) return null
            offset += count
        }
        return if (offset == frameSize) bytes else null
    }

    private fun push(bytes: ByteArray) {
        val width = config.width
        val height = config.height
        val ySize = width * height
        val chromaWidth = (width + 1) / 2
        val chromaHeight = (height + 1) / 2
        val frame: VideoFrame = when (config.format) {
            YuvFormat.I420 -> {
                val chromaSize = chromaWidth * chromaHeight
                JavaI420Buffer.wrap(
                    width,
                    height,
                    directBuffer(bytes, 0, ySize),
                    width,
                    directBuffer(bytes, ySize, chromaSize),
                    chromaWidth,
                    directBuffer(bytes, ySize + chromaSize, chromaSize),
                    chromaWidth,
                    null
                ).let { VideoFrame(it, 0, System.nanoTime()) }
            }
            YuvFormat.NV12 -> {
                val buffer = directBuffer(bytes, 0, bytes.size)
                NV12Buffer(width, height, width, height, buffer, null).let {
                    VideoFrame(it, 0, System.nanoTime())
                }
            }
        }
        try {
            if (!engine.pushExternalVideoFrame(frame)) {
                Log.w(tag, "Agora rejected an external YUV frame")
            }
        } finally {
            frame.release()
        }
    }

    private fun directBuffer(bytes: ByteArray, offset: Int, length: Int): ByteBuffer {
        return ByteBuffer.allocateDirect(length).put(bytes, offset, length).flip() as ByteBuffer
    }
}
