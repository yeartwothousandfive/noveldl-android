package com.noveldl.app.core.plugin.security

import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Verifies LNReader plugin JavaScript bundles against the embedded publisher public key.
 *
 * Only the publisher's public key is embedded in the app. The matching private key never
 * ships with the client. Repository manifests must carry a `signature` field — a
 * Base64-encoded SHA-256withECDSA signature over the script's UTF-8 bytes — and [verify]
 * gates QuickJS evaluation on a valid signature. Blank or invalid signatures are rejected
 * with [PluginRuntimeException] before any QuickJS session is created.
 *
 * Key rotation: on compromise, rotate the embedded key here and ship a signing tool with
 * the new private key to plugin publishers. Existing installed plugins keep working until
 * they are re-installed from a repository that publishes signatures under the new key.
 */
@Singleton
class PluginSignatureVerifier internal constructor(
    private val publisherPublicKey: PublicKey,
) {
    @Inject
    constructor() : this(EmbeddedPublisherKeys.PUBLIC_KEY)

    /**
     * Returns true if [signature] is a valid SHA-256withECDSA signature of [scriptCode]
     * under the embedded publisher public key. Blank inputs always return false.
     */
    fun verify(scriptCode: String, signature: String): Boolean =
        verify(scriptCode, signature, publisherPublicKey)

    private fun verify(scriptCode: String, signature: String, publicKey: PublicKey): Boolean {
        if (scriptCode.isBlank() || signature.isBlank()) return false
        return runCatching {
            val sig = Signature.getInstance("SHA256withECDSA").apply {
                initVerify(publicKey)
                update(scriptCode.toByteArray(Charsets.UTF_8))
            }
            sig.verify(Base64.getDecoder().decode(signature))
        }.getOrDefault(false)
    }

    companion object {
        const val REJECTION_MESSAGE = "Plugin script is not signed by a trusted publisher"
    }
}

/**
 * Embedded publisher public key. Only the public key is kept here; the private key is held
 * offline by the publisher and is used to sign plugin scripts before a repository publishes
 * them. Unsigned scripts cannot be installed or executed once plan 003 is enforced.
 */
object EmbeddedPublisherKeys {
    // ECDSA P-256 (secp256r1), X.509 SubjectPublicKeyInfo, PEM encoded.
    val PUBLIC_KEY_PEM = """
        -----BEGIN PUBLIC KEY-----
        MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE23tucZVtop7M3ooTHUpd1BLf583A
        qadY2lhRAMAQzGhhhaEYrOydkj76P+nQFsjm6utN0BWSrKJ7wU4yuPPmNQ==
        -----END PUBLIC KEY-----
    """.trimIndent()

    val PUBLIC_KEY: PublicKey = loadPublicKey(PUBLIC_KEY_PEM)

    private fun loadPublicKey(pem: String): PublicKey = runCatching {
        val der = Base64.getDecoder().decode(
            pem
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .filter { !it.isWhitespace() }
        )
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
    }.getOrElse {
        throw IllegalStateException("Embedded publisher public key is invalid.", it)
    }
}
