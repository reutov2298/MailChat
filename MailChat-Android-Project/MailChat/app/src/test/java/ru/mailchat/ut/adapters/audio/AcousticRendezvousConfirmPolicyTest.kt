package ru.mailchat.ut.adapters.audio

import org.junit.Assert.*
import org.junit.Test

class AcousticRendezvousConfirmPolicyTest {
    private val local = "ed25519:" + "11".repeat(32)
    private val peer = "ed25519:" + "22".repeat(32)
    private val session = "ab".repeat(16)

    @Test fun confirmAckRequiresInitiatorAndExactPeerSession() {
        assertTrue(AcousticRendezvousConfirmPolicy.acceptsAck(
            local, peer, session, peer, session,
            AcousticRendezvousPolicy.Role.INITIATOR,
            AcousticProtocolV2StateMachine.State.RENDEZVOUS
        ))
        assertFalse(AcousticRendezvousConfirmPolicy.acceptsAck(
            local, peer, session, peer, "cd".repeat(16),
            AcousticRendezvousPolicy.Role.INITIATOR,
            AcousticProtocolV2StateMachine.State.RENDEZVOUS
        ))
        assertFalse(AcousticRendezvousConfirmPolicy.acceptsAck(
            local, peer, session, peer, session,
            AcousticRendezvousPolicy.Role.RESPONDER,
            AcousticProtocolV2StateMachine.State.RENDEZVOUS
        ))
        assertFalse(AcousticRendezvousConfirmPolicy.acceptsAck(
            local, peer, session, peer, session,
            AcousticRendezvousPolicy.Role.INITIATOR,
            AcousticProtocolV2StateMachine.State.CHANNEL_SURVEY
        ))
    }

    @Test fun duplicateConfirmIsAcceptedOnlyForResponderInRendezvousOrSurvey() {
        assertTrue(AcousticRendezvousConfirmPolicy.acceptsConfirm(
            local, peer, session, peer, session,
            AcousticRendezvousPolicy.Role.RESPONDER,
            AcousticProtocolV2StateMachine.State.RENDEZVOUS
        ))
        assertTrue(AcousticRendezvousConfirmPolicy.acceptsConfirm(
            local, peer, session, peer, session,
            AcousticRendezvousPolicy.Role.RESPONDER,
            AcousticProtocolV2StateMachine.State.CHANNEL_SURVEY
        ))
        assertFalse(AcousticRendezvousConfirmPolicy.acceptsConfirm(
            local, peer, session, peer, session,
            AcousticRendezvousPolicy.Role.INITIATOR,
            AcousticProtocolV2StateMachine.State.RENDEZVOUS
        ))
        assertFalse(AcousticRendezvousConfirmPolicy.acceptsConfirm(
            local, peer, session, peer, session,
            AcousticRendezvousPolicy.Role.RESPONDER,
            AcousticProtocolV2StateMachine.State.CHANNEL_TRAINING
        ))
    }

    @Test fun confirmRetriesAreBoundedAndStopImmediatelyAfterAck() {
        assertTrue(AcousticRendezvousConfirmPolicy.shouldRetry(0, false))
        assertTrue(AcousticRendezvousConfirmPolicy.shouldRetry(1, false))
        assertFalse(AcousticRendezvousConfirmPolicy.shouldRetry(2, false))
        assertFalse(AcousticRendezvousConfirmPolicy.shouldRetry(0, true))
        assertEquals(3, AcousticRendezvousConfirmPolicy.MAX_ATTEMPTS)
        assertTrue(AcousticRendezvousConfirmPolicy.ACK_TIMEOUT_MS > 0L)
    }
}
