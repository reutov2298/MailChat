package ru.mailchat.app

import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.Base64

class McP2PMultiSessionTest {
    private fun keyPair(): KeyPair =
        KeyPairGenerator.getInstance("Ed25519", McCrypto.provider).generateKeyPair()

    @Test fun directChannelsRemainIndependentAcrossTwoPeers() {
        val local = keyPair()
        val peer1 = keyPair()
        val peer2 = keyPair()
        val diagnostics = McP2PDiagnostics()

        diagnostics.configureDirectDataChannel(
            "session-peer-one-0001", "local@example.com", "peer1@example.com",
            "local@example.com", Base64.getEncoder().encodeToString(peer1.public.encoded),
            InetSocketAddress("192.0.2.10", 41001), local
        ) { true }
        diagnostics.configureDirectDataChannel(
            "session-peer-two-0002", "local@example.com", "peer2@example.com",
            "local@example.com", Base64.getEncoder().encodeToString(peer2.public.encoded),
            InetSocketAddress("192.0.2.11", 41002), local
        ) { true }

        assertTrue(diagnostics.markDirectDataChannelAuthenticated("session-peer-one-0001"))
        assertTrue(diagnostics.markDirectDataChannelAuthenticated("session-peer-two-0002"))
        val sessions = diagnostics.authenticatedDirectSessions()
        assertEquals(2, sessions.size)
        assertEquals(setOf("peer1@example.com", "peer2@example.com"), sessions.map { it.peerEmail }.toSet())
        assertEquals(2, sessions.map { it.peerNodeId }.distinct().size)

        assertTrue(diagnostics.clearDirectDataChannel("session-peer-one-0001"))
        val remaining = diagnostics.authenticatedDirectSessions()
        assertEquals(1, remaining.size)
        assertEquals("peer2@example.com", remaining.single().peerEmail)
        assertTrue(diagnostics.hasDirectDataChannel("session-peer-two-0002"))
        assertFalse(diagnostics.hasDirectDataChannel("session-peer-one-0001"))
        diagnostics.shutdown()
    }
}
