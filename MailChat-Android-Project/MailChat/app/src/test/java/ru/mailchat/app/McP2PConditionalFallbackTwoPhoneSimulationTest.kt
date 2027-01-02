package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** In-memory two-phone signaling simulation; physical UDP/NAT remains a separate test. */
class McP2PConditionalFallbackTwoPhoneSimulationTest {
    private val sessionId = UUID.randomUUID().toString()
    private val keysA = McCrypto.generate()
    private val keysB = McCrypto.generate()
    private val candidatesA = McP2PDiagnostics.Candidates(
        "198.51.100.10", "", 0, 41000, 0, 0
    )
    private val candidatesB = McP2PDiagnostics.Candidates(
        "203.0.113.20", "", 0, 42000, 0, 0
    )

    @Test
    fun twoVirtualPhonesExchangeUdpCandidatesAndAvoidSecondGmailWhenConnected() {
        // B signs its candidate envelope for A's exact session and identity.
        val wire = McP2PCandidateSignalCodec.encode(
            sessionId, "phone-b@example.com", "phone-a@example.com",
            candidatesB, System.currentTimeMillis(), keysB
        )

        // A receives the UDP candidate probe, validates B's pinned key and starts
        // reverse punching against the candidates carried in that datagram.
        val received = McP2PCandidateSignalCodec.verify(
            wire, sessionId, "phone-b@example.com", "phone-a@example.com",
            McCrypto.publicKey(keysB)
        )
        assertEquals(candidatesB, received.candidates)

        // Virtual B observes A's reverse punch and the signed handshake completes.
        val directChannelAuthenticated = true
        assertFalse(
            McP2PConditionalFallbackPolicy.shouldWaitForReverseProbe(
                candidateSignalAcknowledged = true,
                directChannelAuthenticated = directChannelAuthenticated,
                punchWindowElapsed = false
            )
        )
        assertFalse(McP2PConditionalFallbackPolicy.shouldSendFallback(directChannelAuthenticated))
        assertTrue(McP2PConditionalFallbackPolicy.shouldIgnoreLateFallback(directChannelAuthenticated))
    }

    @Test
    fun twoVirtualPhonesUseGmailFallbackWhenUdpCandidateSignalIsNotDelivered() {
        val candidateSignalAcknowledged = false
        val directChannelAuthenticated = false

        assertFalse(
            McP2PConditionalFallbackPolicy.shouldWaitForReverseProbe(
                candidateSignalAcknowledged,
                directChannelAuthenticated,
                punchWindowElapsed = false
            )
        )
        assertTrue(McP2PConditionalFallbackPolicy.shouldSendFallback(directChannelAuthenticated))
        assertFalse(McP2PConditionalFallbackPolicy.shouldIgnoreLateFallback(directChannelAuthenticated))
    }

    @Test
    fun delayedFallbackCannotReplaceAnAuthenticatedSession() {
        val directChannelAuthenticated = true
        assertTrue(McP2PConditionalFallbackPolicy.shouldIgnoreLateFallback(directChannelAuthenticated))
        assertFalse(McP2PConditionalFallbackPolicy.shouldSendFallback(directChannelAuthenticated))
    }

    @Test
    fun udpCandidateEnvelopeCannotBeReplayedAcrossPeersOrSessions() {
        val wire = McP2PCandidateSignalCodec.encode(
            sessionId, "phone-b@example.com", "phone-a@example.com",
            candidatesB, System.currentTimeMillis(), keysB
        )
        assertTrue(
            runCatching {
                McP2PCandidateSignalCodec.verify(
                    wire, sessionId, "phone-b@example.com", "phone-a@example.com",
                    McCrypto.publicKey(keysB)
                )
            }.isSuccess
        )
        assertFalse(
            runCatching {
                McP2PCandidateSignalCodec.verify(
                    wire, UUID.randomUUID().toString(), "phone-b@example.com", "phone-a@example.com",
                    McCrypto.publicKey(keysB)
                )
            }.isSuccess
        )
        assertFalse(
            runCatching {
                McP2PCandidateSignalCodec.verify(
                    wire, sessionId, "phone-b@example.com", "other@example.com",
                    McCrypto.publicKey(keysB)
                )
            }.isSuccess
        )
    }
}
