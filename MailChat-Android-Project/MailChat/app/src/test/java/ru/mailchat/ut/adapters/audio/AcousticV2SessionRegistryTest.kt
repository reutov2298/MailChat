package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AcousticV2SessionRegistryTest {
    private val local = "ed25519:" + "11".repeat(32)
    private val peer = "ed25519:" + "22".repeat(32)
    private val other = "ed25519:" + "33".repeat(32)

    @Test fun onlyExactAuthenticatedPeerHasAnActiveSession() {
        AcousticV2SessionRegistry.clear(local)
        try {
            assertNull(AcousticV2SessionRegistry.activeSession(local, peer))
            AcousticV2SessionRegistry.markConnected(local, peer, "ab".repeat(16))
            assertEquals("ab".repeat(16), AcousticV2SessionRegistry.activeSession(local, peer)?.sessionId)
            assertNull(AcousticV2SessionRegistry.activeSession(local, other))
        } finally {
            AcousticV2SessionRegistry.clear(local)
        }
    }

    @Test fun peerScopedClearDoesNotRemoveAnotherActivePeer() {
        AcousticV2SessionRegistry.clear(local)
        try {
            AcousticV2SessionRegistry.markConnected(local, peer, "cd".repeat(16))
            AcousticV2SessionRegistry.clear(local, other)
            assertNotNull(AcousticV2SessionRegistry.activeSession(local, peer))
            AcousticV2SessionRegistry.clear(local, peer)
            assertNull(AcousticV2SessionRegistry.activeSession(local, peer))
        } finally {
            AcousticV2SessionRegistry.clear(local)
        }
    }

    @Test fun newConnectedSessionReplacesPreviousSession() {
        AcousticV2SessionRegistry.clear(local)
        try {
            AcousticV2SessionRegistry.markConnected(local, peer, "01".repeat(16))
            AcousticV2SessionRegistry.markConnected(local, peer, "02".repeat(16))
            assertEquals("02".repeat(16), AcousticV2SessionRegistry.activeSession(local, peer)?.sessionId)
        } finally {
            AcousticV2SessionRegistry.clear(local)
        }
    }
}
