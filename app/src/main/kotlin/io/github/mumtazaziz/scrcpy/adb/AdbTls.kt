package io.github.mumtazaziz.scrcpy.adb

import org.bouncycastle.asn1.ASN1Encoding
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import org.bouncycastle.crypto.params.RSAKeyParameters
import org.bouncycastle.crypto.util.PrivateKeyFactory
import org.bouncycastle.crypto.util.SubjectPublicKeyInfoFactory
import org.bouncycastle.tls.Certificate
import org.bouncycastle.tls.CertificateEntry
import org.bouncycastle.tls.CertificateRequest
import org.bouncycastle.tls.CipherSuite
import org.bouncycastle.tls.DefaultTlsClient
import org.bouncycastle.tls.ProtocolVersion
import org.bouncycastle.tls.SignatureAndHashAlgorithm
import org.bouncycastle.tls.TlsAuthentication
import org.bouncycastle.tls.TlsClientProtocol
import org.bouncycastle.tls.TlsCredentials
import org.bouncycastle.tls.TlsServerCertificate
import org.bouncycastle.tls.crypto.TlsCryptoParameters
import org.bouncycastle.tls.crypto.impl.bc.BcDefaultTlsCredentialedSigner
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.security.Signature
import java.util.Date

/** TLS 1.3 client authenticated by the ADB key, as used by wireless debugging (Android 11+). */
class AdbTls private constructor(val input: InputStream, val output: OutputStream, val exportedKeyingMaterial: ByteArray) {

    private class Client(crypto: BcTlsCrypto, private val key: AdbKey) : DefaultTlsClient(crypto) {
        lateinit var exported: ByteArray

        override fun getSupportedVersions(): Array<ProtocolVersion> = ProtocolVersion.TLSv13.only()

        override fun getSupportedCipherSuites() = intArrayOf(
            CipherSuite.TLS_AES_128_GCM_SHA256,
            CipherSuite.TLS_AES_256_GCM_SHA384,
            CipherSuite.TLS_CHACHA20_POLY1305_SHA256,
        )

        override fun getAuthentication() = object : TlsAuthentication {
            // Like the official adb client, accept any (self-signed) certificate: it is the device which authenticates
            // the client. During pairing, the pairing code authenticates both sides.
            override fun notifyServerCertificate(serverCertificate: TlsServerCertificate) = Unit

            override fun getClientCredentials(request: CertificateRequest): TlsCredentials {
                val bcCrypto = crypto as BcTlsCrypto
                val entry = CertificateEntry(bcCrypto.createCertificate(createCertificate(key)), null)
                return BcDefaultTlsCredentialedSigner(
                    TlsCryptoParameters(context),
                    bcCrypto,
                    PrivateKeyFactory.createKey(key.privateKey.encoded),
                    Certificate(request.certificateRequestContext, arrayOf(entry)),
                    SignatureAndHashAlgorithm.rsa_pss_rsae_sha256,
                )
            }
        }

        override fun notifyHandshakeComplete() {
            super.notifyHandshakeComplete()
            // adb includes the terminating NUL in the label
            exported = context.exportKeyingMaterial("adb-label\u0000", null, EXPORTED_SIZE)
        }
    }

    companion object {
        private const val EXPORTED_SIZE = 64

        fun connect(input: InputStream, output: OutputStream, key: AdbKey): AdbTls {
            val client = Client(BcTlsCrypto(SecureRandom()), key)
            val protocol = TlsClientProtocol(input, output)
            protocol.connect(client)
            return AdbTls(protocol.inputStream, protocol.outputStream, client.exported)
        }

        /** A self-signed certificate; the device only looks at its public key. */
        internal fun createCertificate(key: AdbKey): ByteArray {
            val algorithm = AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption, DERNull.INSTANCE)
            val name = X500Name("C=US,O=Android,CN=Adb")
            val publicKey: SubjectPublicKeyInfo = SubjectPublicKeyInfoFactory.createSubjectPublicKeyInfo(
                RSAKeyParameters(false, key.privateKey.modulus, key.privateKey.publicExponent),
            )
            val now = System.currentTimeMillis()
            val day = 24L * 60 * 60 * 1000
            val tbs = V3TBSCertificateGenerator().apply {
                setSerialNumber(ASN1Integer(1))
                setSignature(algorithm)
                setIssuer(name)
                setSubject(name)
                // Tolerate devices with a wrong clock
                setStartDate(Time(Date(now - 365 * day)))
                setEndDate(Time(Date(now + 3650 * day)))
                setSubjectPublicKeyInfo(publicKey)
            }.generateTBSCertificate()
            val signature = Signature.getInstance("SHA256withRSA").run {
                initSign(key.privateKey)
                update(tbs.getEncoded(ASN1Encoding.DER))
                sign()
            }
            return DERSequence(arrayOf(tbs, algorithm, DERBitString(signature))).getEncoded(ASN1Encoding.DER)
        }
    }
}
