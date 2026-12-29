package app.wamove.core

import java.io.ByteArrayOutputStream
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** A key and self-signed certificate made for one transfer and never stored. */
class Identity private constructor(val context: SSLContext, val fingerprint: ByteArray) {
    companion object {
        fun create(): Identity {
            val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            val body = Der.certificateBody(keys.public.encoded)
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(keys.private)
                update(body)
                sign()
            }
            val certificate = CertificateFactory.getInstance("X.509")
                .generateCertificate(Der.certificate(body, signature).inputStream()) as X509Certificate
            val password = CharArray(0)
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setKeyEntry("wamove", keys.private, password, arrayOf(certificate))
            }
            val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }
            val context = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, SecureRandom()) }
            return Identity(context, sha256(certificate.encoded))
        }
    }
}

internal fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

internal fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

/** Trusts exactly one certificate: the one whose fingerprint was in the QR code. */
internal fun pinnedContext(fingerprint: ByteArray): SSLContext {
    val pinned = object : X509TrustManager {
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            if (!MessageDigest.isEqual(sha256(chain.first().encoded), fingerprint)) {
                throw CertificateException("This is not the phone from the QR code")
            }
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = throw CertificateException("Not a server")

        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }
    return SSLContext.getInstance("TLS").apply { init(null, arrayOf(pinned), SecureRandom()) }
}

/** Just enough DER to write one self-signed certificate, which Android has no public API for. */
private object Der {
    private val ecdsaWithSha256 = sequence(node(0x06, bytes(0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x04, 0x03, 0x02)))
    private val name = sequence(node(0x31, sequence(node(0x06, bytes(0x55, 0x04, 0x03)), node(0x0C, "WaMove".toByteArray()))))

    // Wide on purpose: a phone with a wrong clock can still pair. The fingerprint is what counts.
    private val validity = sequence(node(0x17, "200101000000Z".toByteArray()), node(0x17, "491231235959Z".toByteArray()))

    fun certificateBody(publicKey: ByteArray): ByteArray {
        val serial = ByteArray(16).also { SecureRandom().nextBytes(it) }
        serial[0] = ((serial[0].toInt() and 0x3F) or 0x40).toByte() // positive, no leading zero
        return sequence(node(0xA0, node(0x02, bytes(2))), node(0x02, serial), ecdsaWithSha256, name, validity, name, publicKey)
    }

    fun certificate(body: ByteArray, signature: ByteArray) = sequence(body, ecdsaWithSha256, node(0x03, bytes(0) + signature))

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun sequence(vararg parts: ByteArray) = node(0x30, *parts)

    private fun node(tag: Int, vararg parts: ByteArray): ByteArray {
        val size = parts.sumOf { it.size }
        val out = ByteArrayOutputStream()
        out.write(tag)
        when {
            size < 0x80 -> out.write(size)
            size < 0x100 -> out.write(bytes(0x81, size))
            else -> out.write(bytes(0x82, size shr 8, size and 0xFF))
        }
        parts.forEach(out::write)
        return out.toByteArray()
    }
}
