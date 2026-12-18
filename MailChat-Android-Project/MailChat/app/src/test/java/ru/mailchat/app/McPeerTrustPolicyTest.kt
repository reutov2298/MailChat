package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class McPeerTrustPolicyTest {
    private val firstKey = McCrypto.publicKey(McCrypto.generate())
    private val secondKey = McCrypto.publicKey(McCrypto.generate())

    @Test
    fun unknownPeerRequiresExplicitTrust() {
        assertEquals(
            McPeerTrustPolicy.Decision.TRUST_REQUIRED,
            McPeerTrustPolicy.evaluate(null, firstKey)
        )
    }

    @Test
    fun exactPinnedKeyIsTrusted() {
        assertEquals(
            McPeerTrustPolicy.Decision.TRUSTED,
            McPeerTrustPolicy.evaluate(firstKey, firstKey)
        )
    }

    @Test
    fun changedKeyIsRejectedUntilExplicitRotation() {
        assertEquals(
            McPeerTrustPolicy.Decision.KEY_CHANGED,
            McPeerTrustPolicy.evaluate(firstKey, secondKey)
        )
    }

    @Test
    fun malformedKeyIsRejected() {
        assertEquals(
            McPeerTrustPolicy.Decision.INVALID_KEY,
            McPeerTrustPolicy.evaluate(null, "not-a-public-key")
        )
    }

    @Test
    fun fingerprintIsStableAndDistinguishesKeys() {
        assertEquals(
            McPeerTrustPolicy.fingerprint(firstKey),
            McPeerTrustPolicy.fingerprint(firstKey)
        )
        assertNotEquals(
            McPeerTrustPolicy.fingerprint(firstKey),
            McPeerTrustPolicy.fingerprint(secondKey)
        )
    }
}
