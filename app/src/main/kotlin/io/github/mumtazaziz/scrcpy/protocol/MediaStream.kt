package io.github.mumtazaziz.scrcpy.protocol

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream

/** Parser of the video and audio sockets, excluding the initial codec id. The format is written by `Streamer` on the server. */
class MediaStream(input: InputStream) {

    interface Listener {
        /** A new capture session starts (only for video), typically because the device has been rotated. */
        fun onSession(size: Size) {}

        /** [data] is only valid during the call. [isConfig] is set for codec-specific data (then [pts] is meaningless). */
        fun onPacket(data: ByteArray, length: Int, pts: Long, isConfig: Boolean, isKeyFrame: Boolean)
    }

    private val input = DataInputStream(input)
    private var buffer = ByteArray(256 * 1024)

    fun readCodecId(): Int = input.readInt()

    /** Read one session or media packet. Throws EOFException at the end of the stream. */
    fun readPacket(listener: Listener) {
        val header = input.readLong()
        val last = input.readInt()
        if (header < 0) {
            // flags: 32 bits, width: 32 bits, height: 32 bits
            val size = Size(header.toInt(), last)
            if (size.width !in 1..0xffff || size.height !in 1..0xffff) throw IOException("Invalid video size: $size")
            listener.onSession(size)
            return
        }
        // flags: 3 bits, pts: 61 bits, size: 32 bits
        if (last !in 1..MAX_PACKET_SIZE) throw IOException("Invalid packet size: $last")
        if (buffer.size < last) buffer = ByteArray(maxOf(last, buffer.size * 2))
        input.readFully(buffer, 0, last)
        listener.onPacket(buffer, last, header and PTS_MASK, header and FLAG_CONFIG != 0L, header and FLAG_KEY_FRAME != 0L)
    }

    companion object {
        /** Sent instead of the codec id if the device could not capture the audio. */
        const val CODEC_DISABLED = 0

        /** Sent instead of the codec id on configuration error. */
        const val CODEC_ERROR = 1

        private const val FLAG_CONFIG = 1L shl 62
        private const val FLAG_KEY_FRAME = 1L shl 61
        private const val PTS_MASK = FLAG_KEY_FRAME - 1
        private const val MAX_PACKET_SIZE = 64 * 1024 * 1024
    }
}
