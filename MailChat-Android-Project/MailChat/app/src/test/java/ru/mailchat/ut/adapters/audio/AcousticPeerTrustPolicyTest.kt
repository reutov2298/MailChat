package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticPeerTrustPolicyTest {
    @Test fun pinnedKeyIsSelectedForNormalHandshake() {
        val pinned = "pinned-ed25519-public-key"
        val selection = AcousticPeerTrustPolicy.selectHandshakeKey(
            pinnedPublicKey = pinned,
            candidatePublicKey = "different-untrusted-candidate"
        )

        assertEquals(pinned, selection.pinnedPublicKey)
        assertFalse(selection.untrustedCandidateIgnored)
    }

    @Test fun candidateKeyAloneNeverAuthorizesNormalHandshake() {
        val selection = AcousticPeerTrustPolicy.selectHandshakeKey(
            pinnedPublicKey = null,
            candidatePublicKey = "untrusted-candidate"
        )

        assertNull(selection.pinnedPublicKey)
        assertTrue(selection.untrustedCandidateIgnored)
    }

    @Test fun missingKeysRequireFirstContactWithoutCandidateWarning() {
        val selection = AcousticPeerTrustPolicy.selectHandshakeKey(
            pinnedPublicKey = null,
            candidatePublicKey = null
        )

        assertNull(selection.pinnedPublicKey)
        assertFalse(selection.untrustedCandidateIgnored)
    }

    @Test fun blankPinnedKeyIsNotTrusted() {
        val selection = AcousticPeerTrustPolicy.selectHandshakeKey(
            pinnedPublicKey = "   ",
            candidatePublicKey = null
        )

        assertNull(selection.pinnedPublicKey)
        assertFalse(selection.untrustedCandidateIgnored)
    }
}
