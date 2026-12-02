package com.example.network

import android.annotation.SuppressLint
import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

object PinningTlsFactory {
    fun sha256Hex(cert: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * Builds an OkHttpClient pinned to [expectedCertSha256].
     * When [expectedCertSha256] is null (only during initial TOFU certificate inspection),
     * [onObservedFingerprint] receives the presented leaf certificate SHA-256 so the caller
     * can display and pin it.
     */
    @SuppressLint("CustomX509TrustManager")
    fun buildClient(
        expectedCertSha256: String?,
        onObservedFingerprint: ((String) -> Unit)? = null,
        readTimeoutSeconds: Long = 30,
    ): OkHttpClient {
        val normalizedPin = expectedCertSha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull()
                    ?: throw CertificateException("Server presented an empty certificate chain")
                val actualFp = sha256Hex(leaf).lowercase()
                onObservedFingerprint?.invoke(actualFp)
                if (normalizedPin != null && actualFp != normalizedPin) {
                    throw CertificateException(
                        "TLS certificate fingerprint mismatch! Expected $normalizedPin, got $actualFp",
                    )
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }

        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf<TrustManager>(trustManager), SecureRandom())

        // Server connects via dynamic local IP (hotspot/LAN) and uses pinned self-signed cert
        // whose SANs cover local IPs; pinning the leaf SHA-256 authenticates the peer directly.
        val lanPinnedVerifier = HostnameVerifier { hostname, _ ->
            hostname.isNotBlank()
        }

        return OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier(lanPinnedVerifier)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}
