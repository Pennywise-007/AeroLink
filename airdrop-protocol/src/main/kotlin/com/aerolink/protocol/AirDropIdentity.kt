package com.aerolink.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * Generates a self-signed EC P-256 X.509v3 certificate using only standard JDK/Android
 * cryptography APIs (zero BouncyCastle / NDK dependencies) for AirDrop HTTPS/TLS.
 */
class AirDropIdentity private constructor(
    val hostLabel: String,
    val certificate: X509Certificate,
    val sslContext: SSLContext,
) {
    companion object {
        private val OID_SHA256_ECDSA = intArrayOf(1, 2, 840, 10045, 4, 3, 2)
        private val OID_COMMON_NAME = intArrayOf(2, 5, 4, 3)

        fun generate(commonName: String = "AeroLink"): AirDropIdentity {
            val sanitizedCn = commonName.trim().ifEmpty { "AeroLink" }.take(64)
            val keyGen = KeyPairGenerator.getInstance("EC")
            keyGen.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
            val keyPair = keyGen.generateKeyPair()

            val serial = BigInteger(63, SecureRandom()).add(BigInteger.ONE)
            val now = System.currentTimeMillis()
            val notBefore = Date(now - 3600_000L) // allow slight clock skew
            val notAfter = Date(now + 365L * 24L * 3600_000L)

            val sigAlg = derSequence(derOid(OID_SHA256_ECDSA))
            val name = derSequence(
                derSet(
                    derSequence(
                        derOid(OID_COMMON_NAME),
                        derUtf8String(sanitizedCn),
                    ),
                ),
            )
            val validity = derSequence(derUtcTime(notBefore), derUtcTime(notAfter))
            val tbs = derSequence(
                derExplicitTag(0, derInteger(BigInteger.valueOf(2))), // v3
                derInteger(serial),
                sigAlg,
                name, // issuer
                validity,
                name, // subject
                keyPair.public.encoded, // already DER SubjectPublicKeyInfo
            )

            val signer = Signature.getInstance("SHA256withECDSA")
            signer.initSign(keyPair.private)
            signer.update(tbs)
            val sigBytes = signer.sign()

            val certDer = derSequence(
                tbs,
                sigAlg,
                derBitString(sigBytes),
            )

            val cf = CertificateFactory.getInstance("X.509")
            val cert = cf.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate

            val password = CharArray(0)
            val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, password)
                setKeyEntry("aerolink", keyPair.private, password, arrayOf(cert))
            }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(ks, password)
            }
            val sslContext = SSLContext.getInstance("TLS").apply {
                init(kmf.keyManagers, null, SecureRandom())
            }
            return AirDropIdentity(sanitizedCn, cert, sslContext)
        }

        private fun derSequence(vararg items: ByteArray): ByteArray = derTag(0x30, concat(*items))
        private fun derSet(vararg items: ByteArray): ByteArray = derTag(0x31, concat(*items))
        private fun derExplicitTag(tag: Int, inner: ByteArray): ByteArray = derTag(0xA0 or tag, inner)

        private fun derInteger(value: BigInteger): ByteArray = derTag(0x02, value.toByteArray())

        private fun derBitString(bytes: ByteArray): ByteArray {
            val out = ByteArray(bytes.size + 1)
            out[0] = 0 // zero unused bits
            System.arraycopy(bytes, 0, out, 1, bytes.size)
            return derTag(0x03, out)
        }

        private fun derUtf8String(text: String): ByteArray =
            derTag(0x0C, text.toByteArray(StandardCharsets.UTF_8))

        private fun derUtcTime(date: Date): ByteArray {
            val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            return derTag(0x17, fmt.format(date).toByteArray(StandardCharsets.US_ASCII))
        }

        private fun derOid(arcs: IntArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(arcs[0] * 40 + arcs[1])
            for (i in 2 until arcs.size) {
                writeBase128(out, arcs[i])
            }
            return derTag(0x06, out.toByteArray())
        }

        private fun writeBase128(out: ByteArrayOutputStream, value: Int) {
            var v = value
            val tmp = IntArray(5)
            var idx = 0
            do {
                tmp[idx++] = v and 0x7F
                v = v ushr 7
            } while (v != 0)
            for (i in idx - 1 downTo 0) {
                val b = if (i > 0) tmp[i] or 0x80 else tmp[i]
                out.write(b)
            }
        }

        private fun derTag(tag: Int, content: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            writeDerLength(out, content.size)
            out.write(content)
            return out.toByteArray()
        }

        private fun writeDerLength(out: ByteArrayOutputStream, length: Int) {
            if (length < 0x80) {
                out.write(length)
            } else {
                val lenBytes = BigInteger.valueOf(length.toLong()).toByteArray()
                val start = if (lenBytes.size > 1 && lenBytes[0] == 0.toByte()) 1 else 0
                val count = lenBytes.size - start
                out.write(0x80 or count)
                out.write(lenBytes, start, count)
            }
        }

        private fun concat(vararg parts: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            for (p in parts) out.write(p)
            return out.toByteArray()
        }
    }
}
