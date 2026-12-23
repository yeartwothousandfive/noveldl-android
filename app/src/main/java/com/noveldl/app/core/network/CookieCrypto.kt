package com.noveldl.app.core.network

/**
 * Encrypts cookie JSON at rest. Implementations are bound to a device-backed key so that
 * `cf_clearance` and source session cookies are not readable in plaintext from a rooted or
 * backup-compromised device.
 */
interface CookieCrypto {
    /** Encrypts [plaintext] and returns a Base64-encoded ciphertext. */
    fun encryptToBase64(plaintext: String): String

    /** Decrypts ciphertext produced by [encryptToBase64]. Throws on tampering or key loss. */
    fun decryptFromBase64(ciphertext: String): String
}
