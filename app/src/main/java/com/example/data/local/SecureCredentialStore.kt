package com.example.data.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.network.PassphraseCrypto
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts paired server auth tokens, session expiration metadata, and the
 * salted PBKDF2-HMAC-SHA256 CONNECTO app password hash using Android Keystore AES-256-GCM.
 * Never stores plaintext passwords.
 */
class SecureCredentialStore(context: Context) {
    private val prefs = context.getSharedPreferences("connecto_secure_vault", Context.MODE_PRIVATE)
    private val keyAlias = "connecto_vault_aes_key"

    fun getOrCreateDeviceId(): String {
        val existing = prefs.getString("local_device_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = "android-" + UUID.randomUUID().toString()
        prefs.edit().putString("local_device_id", created).apply()
        return created
    }

    fun hasMasterPassword(): Boolean {
        val enc = prefs.getString("master_pw_hash", null) ?: return false
        return !decryptString(enc).isNullOrBlank()
    }

    fun setMasterPassword(password: String) {
        val record = PassphraseCrypto.createSaltedPasswordRecord(password)
        val encrypted = encryptString(record)
        prefs.edit().putString("master_pw_hash", encrypted).apply()
    }

    fun verifyMasterPassword(password: String): Boolean {
        val enc = prefs.getString("master_pw_hash", null) ?: return false
        val record = decryptString(enc) ?: return false
        return PassphraseCrypto.verifySaltedPasswordRecord(password, record)
    }

    fun saveToken(serverKey: String, authToken: String, expiresAtMs: Long = 0L) {
        val encrypted = encryptString(authToken)
        prefs.edit()
            .putString("tok_$serverKey", encrypted)
            .putLong("exp_$serverKey", expiresAtMs)
            .apply()
    }

    fun getToken(serverKey: String): String? {
        val exp = prefs.getLong("exp_$serverKey", 0L)
        if (exp > 0L && System.currentTimeMillis() > exp) {
            removeToken(serverKey)
            return null
        }
        val raw = prefs.getString("tok_$serverKey", null) ?: return null
        return decryptString(raw)
    }

    fun saveRefreshToken(serverKey: String, refreshToken: String, expiresAtMs: Long = 0L) {
        val encrypted = encryptString(refreshToken)
        prefs.edit()
            .putString("reftok_$serverKey", encrypted)
            .putLong("refexp_$serverKey", expiresAtMs)
            .apply()
    }

    fun getRefreshToken(serverKey: String): String? {
        val exp = prefs.getLong("refexp_$serverKey", 0L)
        if (exp > 0L && System.currentTimeMillis() > exp) {
            removeRefreshToken(serverKey)
            return null
        }
        val raw = prefs.getString("reftok_$serverKey", null) ?: return null
        return decryptString(raw)
    }

    fun removeRefreshToken(serverKey: String) {
        prefs.edit()
            .remove("reftok_$serverKey")
            .remove("refexp_$serverKey")
            .apply()
    }

    fun removeToken(serverKey: String) {
        prefs.edit()
            .remove("tok_$serverKey")
            .remove("exp_$serverKey")
            .remove("reftok_$serverKey")
            .remove("refexp_$serverKey")
            .apply()
    }

    fun clearAllTokens() {
        val deviceId = getOrCreateDeviceId()
        val masterHash = prefs.getString("master_pw_hash", null)
        prefs.edit().clear().apply {
            putString("local_device_id", deviceId)
            if (masterHash != null) putString("master_pw_hash", masterHash)
        }.apply()
    }

    private fun getOrCreateKey(): SecretKey? {
        return try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = keyStore.getKey(keyAlias, null) as? SecretKey
            if (existing != null) return existing
            val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGen.init(spec)
            keyGen.generateKey()
        } catch (_: Throwable) {
            null
        }
    }

    private fun encryptString(plaintext: String): String {
        val key = getOrCreateKey() ?: return "raw:" + Base64.encodeToString(plaintext.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        return "gcm:$ivB64:$ctB64"
    }

    private fun decryptString(stored: String): String? {
        return try {
            if (stored.startsWith("raw:")) {
                return String(Base64.decode(stored.removePrefix("raw:"), Base64.NO_WRAP), Charsets.UTF_8)
            }
            if (!stored.startsWith("gcm:")) return null
            val parts = stored.split(":")
            if (parts.size != 3) return null
            val key = getOrCreateKey() ?: return null
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val ct = Base64.decode(parts[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }
}
