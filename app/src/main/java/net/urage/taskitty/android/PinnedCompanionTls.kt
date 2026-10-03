package net.urage.taskitty.android

import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

/** Trusts exactly the leaf certificate fingerprint shown by the paired desktop. */
class PinnedCompanionTls(fingerprint: String) : X509TrustManager {
    private val expected = fingerprint.replace(Regex("[^0-9A-Fa-f]"), "").uppercase()
        .also { require(it.length == 64) { "Desktop TLS fingerprint must be a SHA-256 value." } }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("Client certificates are not supported.")
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val leaf = chain.firstOrNull() ?: throw CertificateException("Desktop did not provide a TLS certificate.")
        val actual = MessageDigest.getInstance("SHA-256").digest(leaf.encoded).joinToString("") { "%02X".format(it) }
        if (actual != expected) throw CertificateException("Desktop certificate fingerprint does not match the paired companion.")
    }
}
