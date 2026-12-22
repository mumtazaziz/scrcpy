package io.github.mumtazaziz.scrcpy.adb

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * SPAKE2 over edwards25519, compatible with BoringSSL's `SPAKE2_CTX` (which predates and differs from RFC 9382).
 *
 * The arithmetic is not constant-time. This is acceptable here: the password is a short-lived single-use code and every
 * exchange uses a fresh ephemeral key.
 */
internal class Spake2(
    private val isClient: Boolean,
    private val clientName: ByteArray,
    private val serverName: ByteArray,
    password: ByteArray,
    random: SecureRandom = SecureRandom(),
) {
    private val passwordHash = sha512(password)
    private val passwordScalar = passwordHash.toLittleEndianInteger().mod(ORDER).let { reduced ->
        // Add multiples of the (odd) group order to get a multiple of the cofactor, like BoringSSL
        (0..7).map { reduced + ORDER * it.toBigInteger() }.first { !it.testBit(0) && !it.testBit(1) && !it.testBit(2) }
    }

    // A multiple of the cofactor, to clear any small-order component of the peer's point
    private val privateKey = ByteArray(64).also(random::nextBytes).toLittleEndianInteger().mod(ORDER).shiftLeft(3)

    /** The 32-byte message to send to the peer. */
    val message: ByteArray = (BASE * privateKey + (if (isClient) M else N) * passwordScalar).encode()

    /** Compute the 64-byte shared key. If the passwords differ, then so do the keys (this is not an error at this level). */
    fun computeKey(peerMessage: ByteArray): ByteArray {
        val peer = Point.decode(peerMessage) ?: throw IllegalArgumentException("Invalid SPAKE2 message")
        val unmasked = peer + (if (isClient) N else M).negate() * passwordScalar
        val shared = (unmasked * privateKey).encode()
        val digest = MessageDigest.getInstance("SHA-512")
        val parts = listOf(
            clientName,
            serverName,
            if (isClient) message else peerMessage,
            if (isClient) peerMessage else message,
            shared,
            passwordHash,
        )
        for (part in parts) {
            digest.update(ByteArray(8) { i -> (part.size.toLong() ushr (8 * i)).toByte() })
            digest.update(part)
        }
        return digest.digest()
    }

    /** A point of the curve -x² + y² = 1 + dx²y², in extended coordinates. */
    private class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger) {

        // Complete addition formula (add-2008-hwcd-3), also valid for doubling
        operator fun plus(o: Point): Point {
            val a = ((y - x) * (o.y - o.x)).mod(P)
            val b = ((y + x) * (o.y + o.x)).mod(P)
            val c = (t * D2).mod(P) * o.t
            val d = (z * o.z).shiftLeft(1)
            val e = b - a
            val f = (d - c).mod(P)
            val g = (d + c).mod(P)
            val h = b + a
            return Point((e * f).mod(P), (g * h).mod(P), (f * g).mod(P), (e * h).mod(P))
        }

        operator fun times(scalar: BigInteger): Point {
            var result = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
            for (i in scalar.bitLength() - 1 downTo 0) {
                result += result
                if (scalar.testBit(i)) result += this
            }
            return result
        }

        fun negate() = Point(P - x, y, z, P - t)

        fun encode(): ByteArray {
            val inverse = z.modInverse(P)
            val affineX = (x * inverse).mod(P)
            val affineY = (y * inverse).mod(P)
            val value = if (affineX.testBit(0)) affineY.setBit(255) else affineY
            return ByteArray(32) { i -> value.shiftRight(8 * i).toByte() }
        }

        companion object {
            fun decode(bytes: ByteArray): Point? {
                if (bytes.size != 32) return null
                val value = bytes.toLittleEndianInteger()
                val y = value.clearBit(255).mod(P)
                val y2 = (y * y).mod(P)
                val x2 = ((y2 - BigInteger.ONE) * (D * y2 + BigInteger.ONE).modInverse(P)).mod(P)
                var x = x2.modPow((P + 3.toBigInteger()).shiftRight(3), P)
                if ((x * x).mod(P) != x2) x = (x * SQRT_MINUS_1).mod(P)
                if ((x * x).mod(P) != x2) return null
                if (x.testBit(0) != value.testBit(255)) x = (P - x).mod(P)
                return Point(x, y, BigInteger.ONE, (x * y).mod(P))
            }
        }
    }

    private companion object {
        val P: BigInteger = BigInteger.ONE.shiftLeft(255) - 19.toBigInteger()
        val ORDER: BigInteger = BigInteger.ONE.shiftLeft(252) + BigInteger("27742317777372353535851937790883648493")
        val D: BigInteger = ((-121665).toBigInteger() * 121666.toBigInteger().modInverse(P)).mod(P)
        val D2: BigInteger = D.shiftLeft(1).mod(P)
        val SQRT_MINUS_1: BigInteger = 2.toBigInteger().modPow((P - BigInteger.ONE).shiftRight(2), P)

        val BASE = point("5866666666666666666666666666666666666666666666666666666666666666")

        // Generated from the SHA-256 of "edwards25519 point generation seed (M)" and "(N)", see BoringSSL's spake25519.cc
        val M = point("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e")
        val N = point("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778")

        fun point(hex: String) = Point.decode(ByteArray(32) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() })!!

        fun sha512(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(data)

        fun ByteArray.toLittleEndianInteger() = BigInteger(1, reversedArray())
    }
}
