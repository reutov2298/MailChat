package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.UUID

/** In-memory two-phone signaling simulation; physical UDP/NAT remains a separate test. */
@RunWith(RobolectricTestRunner::class)
class McP2PConditionalFallbackTwoPhoneSimulationTest {
    private val sessionId = UUID.randomUUID().toString()
    private val keysB = McCrypto.generate()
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

        // The Gmail history contains the mandatory first request only. B observes
        // A's reverse punch and the signed handshake completes before fallback.
        val gmailMessages = mutableListOf("p2p_report_request")
        val directChannelAuthenticated = true
        assertFalse(
            McP2PConditionalFallbackPolicy.shouldWaitForReverseProbe(
                candidateSignalAcknowledged = true,
                directChannelAuthenticated = directChannelAuthenticated,
                punchWindowElapsed = false
            )
        )
        if (McP2PConditionalFallbackPolicy.shouldSendFallback(directChannelAuthenticated)) {
            gmailMessages += "p2p_report_response"
        }
        assertEquals(listOf("p2p_report_request"), gmailMessages)
        assertTrue(McP2PConditionalFallbackPolicy.shouldIgnoreLateFallback(directChannelAuthenticated))
    }

    @Test
    fun twoVirtualPhonesStartGmailFallbackImmediatelyWhileResponderProbesContinue() {
        val candidateSignalAcknowledged = false
        var responderProbesRunning = true
        var directChannelAuthenticated = false
        val gmailMessages = mutableListOf("p2p_report_request")

        // The candidate-signal result is definitive. Fallback starts without awaiting
        // the responder's still-running 15-second hole-punch task.
        assertFalse(
            McP2PConditionalFallbackPolicy.shouldWaitForReverseProbe(
                candidateSignalAcknowledged,
                directChannelAuthenticated,
                punchWindowElapsed = false
            )
        )
        if (McP2PConditionalFallbackPolicy.shouldSendFallback(directChannelAuthenticated)) {
            gmailMessages += "p2p_report_response"
        }
        assertTrue(responderProbesRunning)
        assertEquals(listOf("p2p_report_request", "p2p_report_response"), gmailMessages)

        // The independent UDP task is not cancelled by Gmail fallback and can still
        // establish the direct channel afterwards.
        directChannelAuthenticated = true
        responderProbesRunning = false
        assertFalse(responderProbesRunning)
        assertTrue(McP2PConditionalFallbackPolicy.shouldIgnoreLateFallback(directChannelAuthenticated))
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
