package com.noveldl.app.core.network

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Device-backed cookie encryption using the Android Keystore (AES-256-GCM). The key never
 * leaves the Keystore, so on a rooted or backup-compromised device the cookie ciphertext
 * cannot be decrypted offline. Each encryption uses a fresh random 96-bit IV.
 *
 * Chosen over `androidx.security:security-crypto`/`EncryptedSharedPreferences` because
 * EncryptedSharedPreferences decrypts transparently on read and does not expose extractable
 * ciphertext bytes we could store in a plain SharedPreferences file, and it is not
 * unit-testable on the JVM without Robolectric. This keeps [EncryptedCookiePersistence]
 * testable with a fake [CookieCrypto]. (Plan 004 allows this alternative when security-crypto
 * is unsuitable.)
 */
@Singleton
class AndroidKeystoreCookieCrypto @Inject constructor() : CookieCrypto {
    private val keyStore: KeyStore by lazy {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    }
    private val keyLock = Any()

    override fun encryptToBase64(plaintext: String): String {
        val key = secretKey()
        val iv = ByteArray(IV_SIZE_BYTES)
        SecureRandom().nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + ciphertext, Base64.NO_WRAP)
    }

    override fun decryptFromBase64(ciphertext: String): String {
        val data = Base64.decode(ciphertext, Base64.DEFAULT)
        if (data.size <= IV_SIZE_BYTES) {
            throw IllegalArgumentException("Ciphertext too short.")
        }
        val iv = data.copyOfRange(0, IV_SIZE_BYTES)
        val body = data.copyOfRange(IV_SIZE_BYTES, data.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(body), Charsets.UTF_8)
    }

    private fun secretKey(): javax.crypto.SecretKey = synchronized(keyLock) {
        runCatching {
            (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
                ?: generateAndStoreKey()
        }.getOrElse { generateAndStoreKey() }
    }

    private fun generateAndStoreKey(): javax.crypto.SecretKey {
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        val key = generator.generateKey()
        keyStore.setEntry(KEY_ALIAS, KeyStore.SecretKeyEntry(key), null)
        return key
    }

    private companion object {
        const val KEY_ALIAS = "noveldl_cookie_v1"
        const val IV_SIZE_BYTES = 12
    }
}
