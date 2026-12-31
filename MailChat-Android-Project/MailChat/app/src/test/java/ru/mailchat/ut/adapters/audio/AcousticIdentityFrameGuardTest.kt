package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticIdentityFrameGuardTest {
    private fun evaluate(
        session: String = "session-a",
        expectedSession: String? = "session-a",
        sender: String = "peer-node",
        expectedPeer: String? = "peer-node",
        recipient: String = "local-node",
        state: String = "CHANNEL_VALIDATION"
    ) = AcousticIdentityFrameGuard.evaluate(
        receivedSessionId = session,
        expectedSessionId = expectedSession,
        receivedSenderNodeId = sender,
        expectedPeerNodeId = expectedPeer,
        receivedRecipientNodeId = recipient,
        expectedLocalNodeId = "local-node",
        currentState = state,
        allowedStates = setOf("IDENTIFICATION", "KEY_ESTABLISHMENT", "CHANNEL_VALIDATION", "CONNECTED", "RETRAINING")
    )

    @Test fun acceptsOnlyMatchingSessionAddressAndAllowedState() {
        val result = evaluate()
        assertTrue(result.accepted)
        assertTrue(result.failedChecks.isEmpty())
    }

    @Test fun reportsEachFailedPredicateIndependently() {
        assertEquals(listOf("session"), evaluate(session = "other-session").failedChecks)
        assertEquals(listOf("sender"), evaluate(sender = "unexpected-peer").failedChecks)
        assertEquals(listOf("recipient"), evaluate(recipient = "unexpected-recipient").failedChecks)
        assertEquals(listOf("state"), evaluate(state = "DISCOVERY").failedChecks)
    }

    @Test fun rejectsMissingExpectedSessionOrPeer() {
        val noSession = evaluate(expectedSession = null)
        assertFalse(noSession.accepted)
        assertEquals(listOf("session"), noSession.failedChecks)
        val noPeer = evaluate(expectedPeer = null)
        assertFalse(noPeer.accepted)
        assertEquals(listOf("sender"), noPeer.failedChecks)
    }

    @Test fun reportsMultipleFailuresWithoutHidingAnyOfThem() {
        val result = evaluate(session = "wrong", sender = "wrong-peer", recipient = "wrong-recipient", state = "DISCOVERY")
        assertFalse(result.accepted)
        assertEquals(listOf("session", "sender", "recipient", "state"), result.failedChecks)
    }
}
