package com.example.network

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * Manages the Android device's persistent ECDSA P-256 (secp256r1) identity keypair.
 * Uses hardware-backed AndroidKeyStore when available, with a persisted software P-256
 * fallback for JVM/Robolectric test environments or devices lacking EC Keystore support.
 */
class DeviceKeyManager(context: Context) {
    private val prefs = context.getSharedPreferences("connecto_device_key_vault", Context.MODE_PRIVATE)
    private val keyAlias = "connecto_device_ecdsa_v4"
    private val secureRandom = SecureRandom()

    private var cachedPrivateKey: PrivateKey? = null
    private var cachedPublicKey: PublicKey? = null

    @Synchronized
    fun ensureKeyPair(): Pair<PublicKey, PrivateKey> {
        cachedPublicKey?.let { pub ->
            cachedPrivateKey?.let { priv ->
                return pub to priv
            }
        }

        // 1. Try AndroidKeyStore hardware-backed P-256 ECDSA
        try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existingEntry = ks.getEntry(keyAlias, null) as? KeyStore.PrivateKeyEntry
            if (existingEntry != null) {
                cachedPublicKey = existingEntry.certificate.publicKey
                cachedPrivateKey = existingEntry.privateKey
                return existingEntry.certificate.publicKey to existingEntry.privateKey
            }

            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
            )
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
            kpg.initialize(spec)
            val pair = kpg.generateKeyPair()
            cachedPublicKey = pair.public
            cachedPrivateKey = pair.private
            return pair.public to pair.private
        } catch (_: Throwable) {
            // Fall through to software P-256 fallback (e.g., Robolectric JVM)
        }

        // 2. Software P-256 fallback persisted in app-private SharedPreferences
        val storedPub = prefs.getString("fallback_pub_spki", null)
        val storedPriv = prefs.getString("fallback_priv_pkcs8", null)
        if (!storedPub.isNullOrBlank() && !storedPriv.isNullOrBlank()) {
            try {
                val kf = KeyFactory.getInstance("EC")
                val pub = kf.generatePublic(X509EncodedKeySpec(Base64.decode(storedPub, Base64.NO_WRAP)))
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(storedPriv, Base64.NO_WRAP)))
                cachedPublicKey = pub
                cachedPrivateKey = priv
                return pub to priv
            } catch (_: Throwable) {
                // Regenerate below if corrupted
            }
        }

        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val pair = kpg.generateKeyPair()
        prefs.edit()
            .putString("fallback_pub_spki", Base64.encodeToString(pair.public.encoded, Base64.NO_WRAP))
            .putString("fallback_priv_pkcs8", Base64.encodeToString(pair.private.encoded, Base64.NO_WRAP))
            .apply()
        cachedPublicKey = pair.public
        cachedPrivateKey = pair.private
        return pair.public to pair.private
    }

    fun getPublicKeySpkiB64(): String {
        val (pub, _) = ensureKeyPair()
        return Base64.encodeToString(pub.encoded, Base64.NO_WRAP)
    }

    fun getKeyFingerprintHex(): String {
        val (pub, _) = ensureKeyPair()
        val digest = MessageDigest.getInstance("SHA-256").digest(pub.encoded)
        return digest.joinToString("") { "%02x".format(it) }.lowercase()
    }

    fun generateNonce(byteCount: Int = 16): String {
        val bytes = ByteArray(byteCount.coerceAtLeast(12))
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun signCanonical(canonicalMessage: String): String {
        val (_, priv) = ensureKeyPair()
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(priv)
        sig.update(canonicalMessage.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(sig.sign(), Base64.NO_WRAP)
    }

    companion object {
        fun buildWakeCanonicalMessage(
            deviceId: String,
            keyFingerprint: String,
            timestampMs: Long,
            nonce: String,
        ): String {
            return "CONNECTO_WAKE_V1|$deviceId|${keyFingerprint.lowercase()}|$timestampMs|$nonce"
        }

        fun buildEmergencyCanonicalMessage(
            deviceId: String,
            keyFingerprint: String,
            action: String,
            delaySeconds: Int,
            timestampMs: Long,
            nonce: String,
        ): String {
            return "CONNECTO_EMERGENCY_V1|$deviceId|${keyFingerprint.lowercase()}|${action.lowercase()}|$delaySeconds|$timestampMs|$nonce"
        }
    }
}
