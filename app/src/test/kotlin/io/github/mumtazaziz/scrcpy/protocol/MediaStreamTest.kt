package io.github.mumtazaziz.scrcpy.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException

class MediaStreamTest {
    private val events = mutableListOf<String>()
    private val listener = object : MediaStream.Listener {
        override fun onSession(size: Size) {
            events += "session ${size.width}x${size.height}"
        }

        override fun onPacket(data: ByteArray, length: Int, pts: Long, isConfig: Boolean, isKeyFrame: Boolean) {
            events += "packet ${data.take(length)} pts=$pts config=$isConfig key=$isKeyFrame"
        }
    }

    private fun stream(write: DataOutputStream.() -> Unit): MediaStream {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).write()
        return MediaStream(bytes.toByteArray().inputStream())
    }

    @Test
    fun parseVideo() {
        val stream = stream {
            writeInt(0x68323634)
            writeInt(1 shl 31); writeInt(1080); writeInt(2400)
            writeLong(1L shl 62); writeInt(2); write(byteArrayOf(1, 2))
            writeLong((1L shl 61) or 1234); writeInt(3); write(byteArrayOf(3, 4, 5))
            writeLong(5678); writeInt(1); write(byteArrayOf(6))
        }
        assertEquals(VideoCodec.H264.id, stream.readCodecId())
        repeat(4) { stream.readPacket(listener) }
        assertEquals(
            listOf(
                "session 1080x2400",
                "packet [1, 2] pts=0 config=true key=false",
                "packet [3, 4, 5] pts=1234 config=false key=true",
                "packet [6] pts=5678 config=false key=false",
            ),
            events,
        )
        assertThrows(EOFException::class.java) { stream.readPacket(listener) }
    }

    @Test
    fun rejectInvalidSizes() {
        assertThrows(IOException::class.java) { stream { writeLong(0); writeInt(-1) }.readPacket(listener) }
        assertThrows(IOException::class.java) { stream { writeInt(1 shl 31); writeInt(0); writeInt(5) }.readPacket(listener) }
    }
}
