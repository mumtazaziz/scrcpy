package io.github.mumtazaziz.scrcpy.adb

import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class WrongPairingCodeException(cause: Throwable) : IOException("Wrong pairing code", cause)

/** Wireless debugging pairing (Android 11+), the equivalent of `adb pair`. */
object AdbPairing {
    private const val VERSION: Byte = 1
    private const val TYPE_SPAKE2_MESSAGE: Byte = 0
    private const val TYPE_PEER_INFO: Byte = 1

    private const val PEER_INFO_SIZE = 8192
    private const val PEER_INFO_RSA_PUBLIC_KEY: Byte = 0

    private const val TIMEOUT_MS = 15_000

    // The terminating NULs are part of the names
    internal val CLIENT_NAME = "adb pair client\u0000".toByteArray()
    internal val SERVER_NAME = "adb pair server\u0000".toByteArray()

    /** Register [key] on the device. Blocks until complete. */
    fun pair(address: HostPort, code: String, key: AdbKey) {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(address.host, address.port), TcpTransport.CONNECT_TIMEOUT_MS)
            socket.soTimeout = TIMEOUT_MS
            socket.tcpNoDelay = true
            val tls = AdbTls.connect(socket.getInputStream(), socket.getOutputStream(), key)
            val input = DataInputStream(tls.input)

            fun send(type: Byte, payload: ByteArray) {
                tls.output.write(ByteBuffer.allocate(6 + payload.size).put(VERSION).put(type).putInt(payload.size).put(payload).array())
                tls.output.flush()
            }

            fun receive(expectedType: Byte): ByteArray {
                val version = input.readByte()
                val type = input.readByte()
                val size = input.readInt()
                if (version != VERSION || type != expectedType || size !in 1..2 * PEER_INFO_SIZE) {
                    throw IOException("Unexpected pairing message")
                }
                return ByteArray(size).also(input::readFully)
            }

            val spake = Spake2(true, CLIENT_NAME, SERVER_NAME, code.toByteArray() + tls.exportedKeyingMaterial)
            send(TYPE_SPAKE2_MESSAGE, spake.message)
            val sessionKey = deriveKey(spake.computeKey(receive(TYPE_SPAKE2_MESSAGE)))

            val peerInfo = ByteArray(PEER_INFO_SIZE)
            peerInfo[0] = PEER_INFO_RSA_PUBLIC_KEY
            key.publicKeyLine().toByteArray().copyInto(peerInfo, 1) // NUL-terminated by the padding
            send(TYPE_PEER_INFO, crypt(Cipher.ENCRYPT_MODE, sessionKey, peerInfo))
            try {
                // The device does not answer (and closes) if it could not decrypt our message
                crypt(Cipher.DECRYPT_MODE, sessionKey, receive(TYPE_PEER_INFO))
            } catch (e: GeneralSecurityException) {
                throw WrongPairingCodeException(e)
            } catch (e: IOException) {
                throw WrongPairingCodeException(e)
            }
        }
    }

    /** HKDF-SHA256 without salt, truncated to an AES-128 key. */
    private fun deriveKey(keyMaterial: ByteArray): SecretKeySpec {
        val pseudoRandomKey = hmac(ByteArray(32), keyMaterial)
        val output = hmac(pseudoRandomKey, "adb pairing_auth aes-128-gcm key".toByteArray() + byteArrayOf(1))
        return SecretKeySpec(output, 0, 16, "AES")
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }

    /** The nonce is a per-direction message counter; exactly one message is exchanged in each direction. */
    private fun crypt(mode: Int, key: SecretKeySpec, data: ByteArray, sequence: Long = 0): ByteArray {
        val nonce = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(sequence).array()
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(mode, key, GCMParameterSpec(128, nonce))
            doFinal(data)
        }
    }
}
