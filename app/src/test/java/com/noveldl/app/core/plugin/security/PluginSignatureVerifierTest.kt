package com.noveldl.app.core.plugin.security

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginSignatureVerifierTest {

    private val scriptCode = """
        exports.default = {
          id: 'test-plugin',
          name: 'Test Plugin',
          version: '1.0.0',
          site: 'https://example.com',
          icon: '',
          async popularNovels() { return []; },
        };
    """.trimIndent()

    private fun newKeyPair(): KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        return kpg.generateKeyPair()
    }

    private fun sign(scriptCode: String, privateKey: PrivateKey): String {
        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(privateKey)
            update(scriptCode.toByteArray(Charsets.UTF_8))
        }
        return Base64.getEncoder().encodeToString(sig.sign())
    }

    @Test
    fun validSignatureUnderCorrectKeyVerifies() {
        val pair = newKeyPair()
        val verifier = PluginSignatureVerifier(pair.public)
        val signature = sign(scriptCode, pair.private)
        assertTrue("Expected valid signature to verify", verifier.verify(scriptCode, signature))
    }

    @Test
    fun tamperedScriptRejected() {
        val pair = newKeyPair()
        val verifier = PluginSignatureVerifier(pair.public)
        val signature = sign(scriptCode, pair.private)
        assertFalse("Expected tampered script to fail verification", verifier.verify(scriptCode + "\n// tampered", signature))
    }

    @Test
    fun signatureFromWrongKeyRejected() {
        val pair = newKeyPair()
        val other = newKeyPair()
        val verifier = PluginSignatureVerifier(pair.public)
        val signature = sign(scriptCode, other.private)
        assertFalse("Expected signature from a different key to fail verification", verifier.verify(scriptCode, signature))
    }

    @Test
    fun blankSignatureRejected() {
        val verifier = PluginSignatureVerifier(newKeyPair().public)
        assertFalse("Expected blank signature to fail verification", verifier.verify(scriptCode, ""))
        assertFalse("Expected whitespace-only signature to fail verification", verifier.verify(scriptCode, "   "))
    }

    @Test
    fun garbageSignatureRejected() {
        val verifier = PluginSignatureVerifier(newKeyPair().public)
        assertFalse("Expected non-base64 signature to fail verification", verifier.verify(scriptCode, "not-a-signature"))
        assertFalse(
            "Expected wrong-length signature to fail verification",
            verifier.verify(scriptCode, Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3))),
        )
    }

    @Test
    fun blankScriptRejected() {
        val pair = newKeyPair()
        val verifier = PluginSignatureVerifier(pair.public)
        val signature = sign("", pair.private)
        assertFalse("Expected blank script to fail verification", verifier.verify("", signature))
    }
}
