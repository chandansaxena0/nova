package com.nova.assistant

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts sensitive API keys on-device using Android Keystore (AES-256-GCM).
 * v17.0 Hardening:
 * - Automatic Keystore key corruption recovery (deletes corrupted alias & regenerates cleanly).
 * - Tracks encryption health (`lastOperationEncrypted`) for diagnostics without silently hiding failures.
 * - Zero external crypto dependencies; transparently handles legacy plaintext migration.
 */
object SecureVault {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "nova_secure_vault_v7"
    private const val PREFIX = "enc_v1:"

    @Volatile
    var lastOperationEncrypted: Boolean = true
        private set

    fun isEncryptedValue(stored: String?): Boolean =
        stored?.trim()?.startsWith(PREFIX) == true

    private fun createFreshKey(): SecretKey {
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        kg.init(spec)
        return kg.generateKey()
    }

    private fun resetKeyAlias(): SecretKey? {
        return try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) {
                ks.deleteEntry(KEY_ALIAS)
            }
            createFreshKey()
        } catch (_: Throwable) {
            null
        }
    }

    private fun getOrCreateKey(allowRecovery: Boolean = true): SecretKey? {
        return try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: createFreshKey()
        } catch (_: Throwable) {
            if (!allowRecovery) return null
            resetKeyAlias()
        }
    }

    /**
     * Encrypts [plain] strictly using Android Keystore AES-256-GCM.
     * Returns null if Keystore encryption is unavailable (e.g. JVM unit test environment).
     */
    fun encryptStrict(plain: String): String? {
        val clean = plain.trim()
        if (clean.isEmpty()) return ""
        val key = getOrCreateKey() ?: return null
        return try {
            encryptWithKey(clean, key)
        } catch (_: Throwable) {
            // Handle keys invalidated across OS or app upgrades by regenerating once
            val freshKey = resetKeyAlias() ?: run {
                lastOperationEncrypted = false
                return null
            }
            try {
                encryptWithKey(clean, freshKey)
            } catch (_: Throwable) {
                lastOperationEncrypted = false
                null
            }
        }
    }

    private fun encryptWithKey(clean: String, key: SecretKey): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val enc = cipher.doFinal(clean.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + enc.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(enc, 0, combined, iv.size, enc.size)
        lastOperationEncrypted = true
        return PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    fun encrypt(plain: String): String {
        val clean = plain.trim()
        if (clean.isEmpty()) return ""
        val strict = encryptStrict(clean)
        if (strict != null) return strict
        // Fallback only when running outside Android Keystore (e.g., restricted OEM keystore)
        lastOperationEncrypted = false
        return clean
    }

    fun decrypt(stored: String?): String {
        val s = stored?.trim().orEmpty()
        if (s.isEmpty()) return ""
        if (!s.startsWith(PREFIX)) return s // Legacy plaintext support
        val key = getOrCreateKey(allowRecovery = false) ?: return ""
        return try {
            val data = Base64.decode(s.removePrefix(PREFIX), Base64.NO_WRAP)
            if (data.size <= 12) return ""
            val iv = data.copyOfRange(0, 12)
            val enc = data.copyOfRange(12, data.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(enc), Charsets.UTF_8).trim()
        } catch (_: Throwable) {
            ""
        }
    }
}
