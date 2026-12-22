package io.github.mumtazaziz.scrcpy.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.security.SecureRandom

class Spake2Test {
    private fun client(password: String, random: SecureRandom = SecureRandom()) =
        Spake2(true, AdbPairing.CLIENT_NAME, AdbPairing.SERVER_NAME, password.toByteArray(), random)

    private fun server(password: String) = Spake2(false, AdbPairing.CLIENT_NAME, AdbPairing.SERVER_NAME, password.toByteArray())

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    private fun String.unhex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun samePasswordGivesSameKey() = repeat(5) {
        val client = client("123456")
        val server = server("123456")
        assertArrayEquals(client.computeKey(server.message), server.computeKey(client.message))
    }

    @Test
    fun differentPasswordsGiveDifferentKeys() {
        val client = client("123456")
        val server = server("123457")
        assertFalse(client.computeKey(server.message).contentEquals(server.computeKey(client.message)))
    }

    /** The server message and the key were computed by BoringSSL, in response to our (deterministic) message. */
    @Test
    fun boringSslInteroperability() {
        val fixed = object : SecureRandom() {
            override fun nextBytes(bytes: ByteArray) = bytes.indices.forEach { bytes[it] = (it * 7 + 1).toByte() }
        }
        val client = client("123456", fixed)
        assertEquals("16eccf999bbb16fb9667d4b3c8bd35024c54269c40893532dfd3442fa83c98d4", client.message.hex())
        assertEquals("0826a695a13870a17904825c7e4827e5f5059937f248ae869b279d3c9eb129c88e4f8e9e760c97bd902bd40a1f45be339e8a4cb61f9f9da5269645291e99a1a5", client.computeKey("ada32f0c7bc2afcfd0d579b614c0c457c53042aeb96fab46c29c5388ffe104f1".unhex()).hex())
    }
}
