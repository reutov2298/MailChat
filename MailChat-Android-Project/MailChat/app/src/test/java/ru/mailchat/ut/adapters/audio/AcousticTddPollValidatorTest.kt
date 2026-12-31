package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AcousticTddPollValidatorTest {
    private val master = "ed25519:aaa-master"
    private val slave = "ed25519:zzz-slave"

    @Test fun acceptsOnlyFreshPollFromBoundMasterToLocalSlave() {
        val poll = AcousticTddPollCodec.Poll(master, slave, 7L)
        assertNull(AcousticTddPollValidator.pollRejectionReason(poll, master, slave, 6L))
    }

    @Test fun rejectsMalformedUnboundMisaddressedWrongRoleAndStalePolls() {
        val valid = AcousticTddPollCodec.Poll(master, slave, 7L)
        assertEquals("malformed", AcousticTddPollValidator.pollRejectionReason(null, master, slave, 0L))
        assertEquals("peer_not_bound", AcousticTddPollValidator.pollRejectionReason(valid, null, slave, 0L))
        assertEquals("sender_mismatch", AcousticTddPollValidator.pollRejectionReason(valid, "other", slave, 0L))
        assertEquals("recipient_mismatch", AcousticTddPollValidator.pollRejectionReason(valid, master, "other", 0L))
        assertEquals("wrong_role", AcousticTddPollValidator.pollRejectionReason(valid.copy(recipientNodeId = "aaa"), master, "aaa", 0L))
        assertEquals("stale_sequence", AcousticTddPollValidator.pollRejectionReason(valid, master, slave, 7L))
    }

    @Test fun acceptsOnlyAckForTheCurrentlyActivePoll() {
        val ack = AcousticTddPollCodec.Poll(slave, master, 9L)
        assertNull(AcousticTddPollValidator.ackRejectionReason(ack, slave, master, 9L))
        assertEquals("no_active_poll", AcousticTddPollValidator.ackRejectionReason(ack, slave, master, null))
        assertEquals("unexpected_sequence", AcousticTddPollValidator.ackRejectionReason(ack, slave, master, 8L))
    }

    @Test fun rejectsAckFromWrongPeerRecipientOrRole() {
        val ack = AcousticTddPollCodec.Poll(slave, master, 9L)
        assertEquals("sender_mismatch", AcousticTddPollValidator.ackRejectionReason(ack, "other", master, 9L))
        assertEquals("recipient_mismatch", AcousticTddPollValidator.ackRejectionReason(ack, slave, "other", 9L))
        assertEquals("wrong_role", AcousticTddPollValidator.ackRejectionReason(ack.copy(recipientNodeId = "z-master"), slave, "z-master", 9L))
    }
}
