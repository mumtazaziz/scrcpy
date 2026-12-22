package io.github.mumtazaziz.scrcpy.adb

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.cert.CertificateFactory
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher

class AdbKeyTest {
    private val key = AdbKey.generate()
    private val publicKey = KeyFactory.getInstance("RSA")
        .generatePublic(RSAPublicKeySpec(key.privateKey.modulus, key.privateKey.publicExponent))

    @Test
    fun publicKeyStruct() {
        val struct = ByteBuffer.wrap(Base64.getDecoder().decode(key.publicKeyLine().substringBefore(' ')))
            .order(ByteOrder.LITTLE_ENDIAN)
        fun bigInteger() = BigInteger(1, ByteArray(256).also { struct.get(it) }.reversedArray())
        val word = BigInteger.ONE.shiftLeft(32)

        assertEquals(64, struct.getInt())
        val n0inv = struct.getInt().toLong() and 0xffffffffL
        assertEquals(key.privateKey.modulus, bigInteger())
        assertEquals(word - BigInteger.ONE, (key.privateKey.modulus * n0inv.toBigInteger()).mod(word))
        assertEquals(BigInteger.ONE.shiftLeft(4096).mod(key.privateKey.modulus), bigInteger())
        assertEquals(65537, struct.getInt())
        assertEquals(0, struct.remaining())
    }

    @Test
    fun tokenSignature() {
        val token = ByteArray(20) { it.toByte() }
        val digestInfo = Cipher.getInstance("RSA/ECB/PKCS1Padding").run {
            init(Cipher.DECRYPT_MODE, publicKey)
            doFinal(key.signToken(token))
        }
        assertEquals("3021300906052b0e03021a05000414", digestInfo.take(15).joinToString("") { "%02x".format(it) })
        assertEquals(token.toList(), digestInfo.drop(15))
    }

    @Test
    fun keyIsReloaded() {
        val file = File.createTempFile("adbkey", null)
        try {
            file.delete()
            val created = AdbKey.loadOrCreate(file)
            assertEquals(created.publicKeyLine(), AdbKey.loadOrCreate(file).publicKeyLine())
        } finally {
            file.delete()
        }
    }

    @Test
    fun certificateIsValid() {
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(AdbTls.createCertificate(key).inputStream())
        certificate.verify(publicKey)
        assertEquals(publicKey, certificate.publicKey)
    }
}
