package io.github.mumtazaziz.scrcpy.media

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import io.github.mumtazaziz.scrcpy.protocol.CodecCandidate
import io.github.mumtazaziz.scrcpy.protocol.MediaStream
import io.github.mumtazaziz.scrcpy.protocol.Size
import java.io.IOException
import kotlin.concurrent.thread

/** The video could not be decoded by this device. */
class VideoDecoderException(cause: Throwable) : IOException("This device could not decode the video", cause)

/**
 * Decodes the video stream to a surface with the lowest possible latency.
 *
 * The surface may be replaced or removed at any time from the UI thread, independently of the stream. As a decoder must
 * be started from a config packet and a key frame, [requestReset] is then called to get new ones.
 */
class VideoDecoder(
    private val requestReset: () -> Unit,
    private val onSizeChanged: (Size) -> Unit,
) : MediaStream.Listener {

    private class Running(val codec: MediaCodec) {
        @Volatile
        var stopped = false
        lateinit var output: Thread
    }

    // Guarded by this
    private var surface: Surface? = null
    private var running: Running? = null
    private var size: Size? = null
    private var failures = 0
    private var candidate: CodecCandidate? = null

    /** Whether at least one media packet has been received since the last call to [prepare]. */
    @Volatile
    var hasReceivedVideo = false
        private set

    /** To be called before each new stream. */
    @Synchronized
    fun prepare(candidate: CodecCandidate) {
        stop()
        this.candidate = candidate
        size = null
        failures = 0
        hasReceivedVideo = false
    }

    @Synchronized
    fun setSurface(newSurface: Surface?) {
        if (newSurface === surface) return
        // On return, the previous surface must not be used anymore
        stop()
        surface = newSurface
        if (newSurface != null && size != null) requestReset()
    }

    @Synchronized
    fun release() {
        stop()
        surface = null
    }

    override fun onSession(size: Size) {
        Log.i(TAG, "Video size: ${size.width}x${size.height}")
        synchronized(this) {
            stop()
            this.size = size
        }
        onSizeChanged(size)
    }

    override fun onPacket(data: ByteArray, length: Int, pts: Long, isConfig: Boolean, isKeyFrame: Boolean) {
        if (!isConfig) hasReceivedVideo = true
        while (true) {
            // Only hold the lock for a short time, to never block the UI thread
            synchronized(this) {
                try {
                    if (running == null && (isConfig || isKeyFrame && candidate?.codec?.startsOnKeyFrame == true)) start()
                    val codec = running?.codec ?: return // no surface: drop the packet
                    val index = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index)!!
                        if (buffer.capacity() < length) throw IllegalStateException("Packet too big: $length bytes")
                        buffer.clear()
                        buffer.put(data, 0, length)
                        codec.queueInputBuffer(index, 0, length, pts, if (isConfig) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0)
                        if (isKeyFrame) failures = 0
                        return
                    }
                } catch (e: IOException) { // could not create the codec
                    recover(e)
                    return
                } catch (e: IllegalArgumentException) { // could not configure the codec
                    recover(e)
                    return
                } catch (e: IllegalStateException) { // includes CodecException
                    recover(e)
                    return
                }
            }
        }
    }

    private fun start() {
        val surface = surface?.takeIf { it.isValid } ?: return
        val size = size ?: return
        val candidate = candidate ?: return
        val mimeType = candidate.codec.mimeType
        val codec = if (candidate.decoder != null) MediaCodec.createByCodecName(candidate.decoder) else MediaCodec.createDecoderByType(mimeType)
        val result = Running(codec)
        try {
            val format = MediaFormat.createVideoFormat(mimeType, size.width, size.height)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(size.width * size.height * 3 / 2, 512 * 1024))
            format.setInteger(MediaFormat.KEY_PRIORITY, 0) // realtime
            if (Build.VERSION.SDK_INT >= 30) {
                val capabilities = codec.codecInfo.getCapabilitiesForType(mimeType)
                if (capabilities.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)) {
                    format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
            }
            codec.configure(format, surface, null, 0)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            throw e
        }
        result.output = thread(name = "video-output") { render(result) }
        running = result
    }

    private fun render(running: Running) {
        val info = MediaCodec.BufferInfo()
        try {
            while (!running.stopped) {
                val index = running.codec.dequeueOutputBuffer(info, OUTPUT_TIMEOUT_US)
                if (index >= 0) running.codec.releaseOutputBuffer(index, info.size > 0)
            }
        } catch (e: IllegalStateException) {
            // The input side fails too, and handles it
            Log.w(TAG, "Video output stopped", e)
        }
    }

    private fun stop() {
        val current = running ?: return
        running = null
        current.stopped = true
        current.output.join()
        try {
            current.codec.stop()
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Could not stop the video decoder", e)
        } finally {
            current.codec.release()
        }
    }

    private fun recover(e: Exception) {
        Log.w(TAG, "Video decoder failure", e)
        stop()
        if (++failures >= MAX_FAILURES) throw VideoDecoderException(e)
        requestReset()
    }

    private companion object {
        const val TAG = "scrcpy"
        const val INPUT_TIMEOUT_US = 5_000L
        const val OUTPUT_TIMEOUT_US = 10_000L
        const val MAX_FAILURES = 3
    }
}
