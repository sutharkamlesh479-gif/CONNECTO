package com.example.network

import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * PBKDF2-HMAC-SHA256 + HMAC-SHA256 password hashing & challenge-response proof generator.
 * Produces byte-for-byte identical hashes to Python's hashlib.pbkdf2_hmac("sha256", ...)
 * across all Android API levels (24+) and local JVM tests.
 */
object PassphraseCrypto {
    private const val HEX_CHARS = "0123456789abcdef"
    const val DEFAULT_MASTER_ITERATIONS = 210_000

    fun createSaltedPasswordRecord(
        password: String,
        iterations: Int = DEFAULT_MASTER_ITERATIONS,
    ): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val dk = pbkdf2HmacSha256(
            password = password.toByteArray(Charsets.UTF_8),
            salt = salt,
            iterations = iterations,
            dkLenBytes = 32,
        )
        return "pbkdf2_sha256\$$iterations\$${bytesToHex(salt)}\$${bytesToHex(dk)}"
    }

    fun verifySaltedPasswordRecord(password: String, storedRecord: String): Boolean {
        val parts = storedRecord.split('$')
        if (parts.size != 4 || parts[0] != "pbkdf2_sha256") return false
        val iterations = parts[1].toIntOrNull() ?: return false
        if (iterations < 10_000) return false
        val salt = runCatching { hexToBytes(parts[2]) }.getOrNull() ?: return false
        val expected = runCatching { hexToBytes(parts[3]) }.getOrNull() ?: return false
        val actual = pbkdf2HmacSha256(
            password = password.toByteArray(Charsets.UTF_8),
            salt = salt,
            iterations = iterations,
            dkLenBytes = expected.size,
        )
        return constantTimeEquals(expected, actual)
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].toInt() xor b[i].toInt())
        }
        return diff == 0
    }

    fun computeChallengeProofHex(
        passphrase: String,
        saltHex: String,
        iterations: Int,
        nonce: String,
        deviceId: String,
    ): String {
        val salt = hexToBytes(saltHex)
        val verifier = pbkdf2HmacSha256(
            password = passphrase.toByteArray(Charsets.UTF_8),
            salt = salt,
            iterations = iterations,
            dkLenBytes = 32,
        )
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(verifier, "HmacSHA256"))
        val digest = mac.doFinal("$nonce:$deviceId".toByteArray(Charsets.UTF_8))
        return bytesToHex(digest)
    }

    fun pbkdf2HmacSha256(
        password: ByteArray,
        salt: ByteArray,
        iterations: Int,
        dkLenBytes: Int = 32,
    ): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password, "HmacSHA256"))
        val hLen = 32
        val blocks = (dkLenBytes + hLen - 1) / hLen
        val out = ByteArray(blocks * hLen)
        val intBuf = ByteArray(4)

        for (blockIndex in 1..blocks) {
            intBuf[0] = ((blockIndex ushr 24) and 0xFF).toByte()
            intBuf[1] = ((blockIndex ushr 16) and 0xFF).toByte()
            intBuf[2] = ((blockIndex ushr 8) and 0xFF).toByte()
            intBuf[3] = (blockIndex and 0xFF).toByte()

            mac.reset()
            mac.update(salt)
            mac.update(intBuf)
            var u = mac.doFinal()
            val t = u.copyOf()

            for (i in 2..iterations) {
                mac.reset()
                u = mac.doFinal(u)
                for (j in t.indices) {
                    t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                }
            }
            System.arraycopy(t, 0, out, (blockIndex - 1) * hLen, hLen)
        }
        return out.copyOf(dkLenBytes)
    }

    fun bytesToHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0) { "Invalid hex length" }
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = clean[i * 2].digitToInt(16)
            val lo = clean[i * 2 + 1].digitToInt(16)
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}
