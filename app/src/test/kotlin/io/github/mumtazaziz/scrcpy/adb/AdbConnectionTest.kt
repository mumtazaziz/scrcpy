package io.github.mumtazaziz.scrcpy.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue

class AdbConnectionTest {
    private val key = AdbKey.generate()

    /** A daemon answering each message with the result of [answer]. A null answer closes the connection. */
    private class FakeDaemon(val answer: (AdbMessage) -> List<AdbMessage>?) : AdbTransport {
        val received = LinkedBlockingQueue<AdbMessage>()
        private val bytes = LinkedBlockingQueue<Int>()

        override fun readFully(buffer: ByteArray) {
            for (i in buffer.indices) {
                val byte = bytes.take()
                if (byte < 0) {
                    bytes.add(byte)
                    throw EOFException()
                }
                buffer[i] = byte.toByte()
            }
        }

        override fun write(message: AdbMessage) {
            received.add(message)
            val answers = answer(message) ?: return close()
            for (reply in answers) (reply.encodeHeader() + reply.payload).forEach { bytes.add(it.toInt() and 0xff) }
        }

        override fun close() {
            bytes.add(-1)
        }
    }

    private val connected = AdbMessage(AdbMessage.CNXN, 0x01000000, 4096, "device::\u0000".toByteArray())
    private fun token(fill: Int) = AdbMessage(AdbMessage.AUTH, AdbMessage.AUTH_TOKEN, 0, ByteArray(20) { fill.toByte() })

    @Test
    fun knownKeyDoesNotNeedAuthorization() {
        val daemon = FakeDaemon { if (it.command == AdbMessage.CNXN) listOf(token(1)) else listOf(connected) }
        AdbConnection.connect(daemon, key) { throw AssertionError() }.close()
        daemon.received.take()
        val signature = daemon.received.take()
        assertEquals(AdbMessage.AUTH_SIGNATURE, signature.arg0)
        assertArrayEquals(key.signToken(ByteArray(20) { 1 }), signature.payload)
    }

    @Test
    fun unknownKeyIsSentForAuthorization() {
        var prompted = false
        val daemon = FakeDaemon {
            when {
                it.command == AdbMessage.CNXN -> listOf(token(1))
                it.arg0 == AdbMessage.AUTH_SIGNATURE -> listOf(token(2))
                else -> listOf(connected)
            }
        }
        AdbConnection.connect(daemon, key) { prompted = true }.close()
        assertTrue(prompted)
        assertEquals(key.publicKeyLine() + "\u0000", String(daemon.received.last().payload))
    }

    @Test
    fun rejectedAuthorization() {
        val daemon = FakeDaemon {
            when {
                it.command == AdbMessage.CNXN -> listOf(token(1))
                it.arg0 == AdbMessage.AUTH_SIGNATURE -> listOf(token(2))
                else -> null
            }
        }
        assertThrows(AdbAuthException::class.java) { AdbConnection.connect(daemon, key) }
    }

    @Test
    fun streams() {
        val daemon = FakeDaemon {
            when (it.command) {
                AdbMessage.CNXN -> listOf(connected)
                AdbMessage.OPEN -> if (String(it.payload) == "echo\u0000") {
                    listOf(AdbMessage(AdbMessage.OKAY, 42, it.arg0))
                } else {
                    listOf(AdbMessage(AdbMessage.CLSE, 0, it.arg0))
                }
                AdbMessage.WRTE -> listOf(AdbMessage(AdbMessage.OKAY, 42, it.arg0), AdbMessage(AdbMessage.WRTE, 42, it.arg0, it.payload))
                else -> emptyList()
            }
        }
        val connection = AdbConnection.connect(daemon, key)
        assertThrows(IOException::class.java) { connection.open("refused") }

        val stream = connection.open("echo")
        // Must be split according to the maximum payload of the device
        val data = ByteArray(10_000) { it.toByte() }
        stream.output.write(data)
        val result = ByteArray(data.size)
        stream.input.readFullyInto(result)
        assertArrayEquals(data, result)
        assertEquals(listOf(4096, 4096, 1808), daemon.received.filter { it.command == AdbMessage.WRTE }.map { it.payload.size })

        // Losing the connection unblocks everything
        connection.close()
        assertEquals(-1, stream.input.read())
        assertThrows(IOException::class.java) { stream.output.write(1) }
        assertThrows(IOException::class.java) { connection.open("echo") }
    }
}
