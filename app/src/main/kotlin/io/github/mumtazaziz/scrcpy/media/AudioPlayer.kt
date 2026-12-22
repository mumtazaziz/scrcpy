package io.github.mumtazaziz.scrcpy.media

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import io.github.mumtazaziz.scrcpy.protocol.MediaStream
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decodes and plays the Opus audio stream. Must be used from a single thread. */
class AudioPlayer : MediaStream.Listener, Closeable {
    private var codec: MediaCodec? = null
    private val info = MediaCodec.BufferInfo()
    private val track: AudioTrack

    init {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        val minSize = AudioTrack.getMinBufferSize(SAMPLE_RATE, format.channelMask, format.encoding)
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()
        val bufferSize = maxOf(minSize, SAMPLE_RATE * FRAME_SIZE * BUFFER_MS / 1000)
        track = if (Build.VERSION.SDK_INT >= 26) {
            AudioTrack.Builder()
                .setAudioFormat(format)
                .setAudioAttributes(attributes)
                .setBufferSizeInBytes(bufferSize)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        } else {
            AudioTrack(attributes, format, bufferSize, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE)
        }
        track.play()
    }

    override fun onPacket(data: ByteArray, length: Int, pts: Long, isConfig: Boolean, isKeyFrame: Boolean) {
        if (isConfig) {
            codec?.release()
            codec = null
            codec = createDecoder(data.copyOf(length))
            return
        }
        val codec = codec ?: return
        while (true) {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index >= 0) {
                codec.getInputBuffer(index)!!.apply { clear() }.put(data, 0, length)
                codec.queueInputBuffer(index, 0, length, pts, 0)
                break
            }
            play(codec) // make room
        }
        play(codec)
    }

    private fun play(codec: MediaCodec) {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (index < 0) return
            if (info.size > 0) {
                val buffer = codec.getOutputBuffer(index)!!
                buffer.position(info.offset).limit(info.offset + info.size)
                // If the buffer is full (after a network hiccup for example), drop the excess: the latency remains bounded
                track.write(buffer, info.size, AudioTrack.WRITE_NON_BLOCKING)
            }
            codec.releaseOutputBuffer(index, false)
        }
    }

    /** [opusHead] is the "OpusHead" identification header (RFC 7845). */
    private fun createDecoder(opusHead: ByteArray): MediaCodec {
        fun nanos(value: Long) = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(value).apply { flip() }

        val preSkip = if (opusHead.size < 12) 0 else {
            ByteBuffer.wrap(opusHead).order(ByteOrder.LITTLE_ENDIAN).getShort(10).toInt() and 0xffff
        }
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, SAMPLE_RATE, 2)
        format.setByteBuffer("csd-0", ByteBuffer.wrap(opusHead))
        format.setByteBuffer("csd-1", nanos(preSkip * 1_000_000_000L / SAMPLE_RATE))
        format.setByteBuffer("csd-2", nanos(80_000_000)) // recommended seek pre-roll
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            throw e
        }
        return codec
    }

    override fun close() {
        codec?.release()
        track.release()
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val FRAME_SIZE = 4 // 16-bit stereo
        const val BUFFER_MS = 100
        const val TIMEOUT_US = 5_000L
    }
}
