package io.github.mumtazaziz.scrcpy.adb

import org.bouncycastle.crypto.params.RSAPrivateCrtKeyParameters
import org.bouncycastle.crypto.util.PrivateKeyFactory
import org.bouncycastle.util.encoders.Base64
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.RSAPrivateCrtKeySpec

/** The RSA key identifying this app to the devices it controls (the equivalent of `~/.android/adbkey`). */
class AdbKey(val privateKey: RSAPrivateCrtKey) {

    init {
        require(privateKey.modulus.bitLength() == KEY_BITS) { "ADB requires a $KEY_BITS-bit RSA key" }
    }

    /** Sign an authentication token: PKCS#1 v1.5, treating the 20-byte token as an already computed SHA-1 digest. */
    fun signToken(token: ByteArray): ByteArray {
        require(token.size == 20) { "Unexpected token size: ${token.size}" }
        val digestInfo = SHA1_DIGEST_INFO + token
        val block = ByteArray(KEY_BYTES) { 0xff.toByte() }
        block[0] = 0
        block[1] = 1
        block[KEY_BYTES - digestInfo.size - 1] = 0
        digestInfo.copyInto(block, KEY_BYTES - digestInfo.size)
        return BigInteger(1, block).modPow(privateKey.privateExponent, privateKey.modulus).toFixedBytes()
    }

    /** The public key in the format of `adbkey.pub`: base64 of Android's `RSAPublicKey` struct, then a comment. */
    fun publicKeyLine(): String {
        val modulus = privateKey.modulus
        val word = BigInteger.ONE.shiftLeft(32)
        val n0inv = word - modulus.mod(word).modInverse(word)
        val rr = BigInteger.ONE.shiftLeft(KEY_BITS * 2).mod(modulus)
        val struct = ByteBuffer.allocate(4 + 4 + KEY_BYTES * 2 + 4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(KEY_BYTES / 4)
            .putInt(n0inv.toInt())
            .put(modulus.toFixedBytes().reversedArray())
            .put(rr.toFixedBytes().reversedArray())
            .putInt(privateKey.publicExponent.toInt())
            .array()
        return encodeBase64(struct) + " scrcpy@android"
    }

    // java.util.Base64 requires Android 8, and android.util.Base64 is not available in unit tests
    private fun encodeBase64(data: ByteArray): String = Base64.toBase64String(data)

    private fun BigInteger.toFixedBytes(): ByteArray {
        val bytes = toByteArray() // may have a leading 0 sign byte, or be shorter than KEY_BYTES
        val result = ByteArray(KEY_BYTES)
        val length = minOf(bytes.size, KEY_BYTES)
        bytes.copyInto(result, KEY_BYTES - length, bytes.size - length)
        return result
    }

    companion object {
        private const val KEY_BITS = 2048
        private const val KEY_BYTES = KEY_BITS / 8

        // DER prefix of DigestInfo { SHA-1, OCTET STRING (20 bytes) }
        private val SHA1_DIGEST_INFO = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        )

        fun generate(): AdbKey {
            val generator = KeyPairGenerator.getInstance("RSA")
            generator.initialize(KEY_BITS)
            return AdbKey(generator.generateKeyPair().private as RSAPrivateCrtKey)
        }

        /** Decode a PKCS#8 key. */
        private fun decode(encoded: ByteArray): AdbKey {
            // On Android 5, a key generated from a PKCS8EncodedKeySpec is not a RSAPrivateCrtKey
            val key = PrivateKeyFactory.createKey(encoded) as RSAPrivateCrtKeyParameters
            val spec = RSAPrivateCrtKeySpec(
                key.modulus, key.publicExponent, key.exponent, key.p, key.q, key.dp, key.dq, key.qInv,
            )
            return AdbKey(KeyFactory.getInstance("RSA").generatePrivate(spec) as RSAPrivateCrtKey)
        }

        @Synchronized
        fun loadOrCreate(file: File): AdbKey {
            if (file.exists()) return decode(file.readBytes())
            val key = generate()
            // Write then rename, to never leave a truncated key behind
            val temp = File(file.path + ".tmp")
            temp.writeBytes(key.privateKey.encoded)
            check(temp.renameTo(file)) { "Could not save the ADB key" }
            return key
        }
    }
}
