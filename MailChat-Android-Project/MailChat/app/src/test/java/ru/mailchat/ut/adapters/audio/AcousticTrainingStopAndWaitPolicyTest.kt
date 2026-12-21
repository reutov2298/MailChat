package ru.mailchat.ut.adapters.audio

import org.junit.Assert.*
import org.junit.Test

class AcousticTrainingStopAndWaitPolicyTest {
    private val a = "ed25519:" + "11".repeat(32)
    private val b = "ed25519:" + "22".repeat(32)
    private val session = "ab".repeat(16)

    @Test fun initiatorScheduleIsStrictlySequential() {
        val turns = AcousticTrainingStopAndWaitPolicy.turns(AcousticRendezvousPolicy.Role.INITIATOR)
        assertEquals(
            listOf(
                "PROBE_1->REPORT_1",
                "ACK_1->PROBE_2",
                "REPORT_2->ACK_2",
                "ACK_2->NONE"
            ),
            turns.map { "${it.outboundType.name}_${it.outboundSequence}->${AcousticTrainingStopAndWaitPolicy.expectedLabel(it)}" }
        )
        assertEquals(4, turns.size)
        assertNull(turns.last().expectedType)
    }

    @Test fun responderScheduleIsStrictlySequential() {
        val turns = AcousticTrainingStopAndWaitPolicy.turns(AcousticRendezvousPolicy.Role.RESPONDER)
        assertEquals(
            listOf(
                "REPORT_1->ACK_1",
                "PROBE_2->REPORT_2",
                "ACK_2->ACK_2"
            ),
            turns.map { "${it.outboundType.name}_${it.outboundSequence}->${AcousticTrainingStopAndWaitPolicy.expectedLabel(it)}" }
        )
    }

    @Test fun responseMustMatchTypeSequencePeerAndSession() {
        val turn = AcousticTrainingStopAndWaitPolicy.turns(AcousticRendezvousPolicy.Role.INITIATOR).first()
        val expected = AcousticTrainingCodec.Message(
            AcousticTrainingCodec.Type.REPORT, 1, b, a, session
        )
        assertTrue(AcousticTrainingStopAndWaitPolicy.isExpected(expected, turn, a, b, session))
        assertFalse(AcousticTrainingStopAndWaitPolicy.isExpected(expected.copy(sequence = 2), turn, a, b, session))
        assertFalse(AcousticTrainingStopAndWaitPolicy.isExpected(expected.copy(senderNodeId = a), turn, a, b, session))
        assertFalse(AcousticTrainingStopAndWaitPolicy.isExpected(expected.copy(recipientNodeId = b), turn, a, b, session))
        assertFalse(AcousticTrainingStopAndWaitPolicy.isExpected(expected.copy(sessionId = "cd".repeat(16)), turn, a, b, session))
        assertFalse(AcousticTrainingStopAndWaitPolicy.isExpected(expected.copy(type = AcousticTrainingCodec.Type.ACK), turn, a, b, session))
    }

    @Test fun duplicateDetectionIsSessionBoundAndSequenceBound() {
        val previous = AcousticTrainingCodec.Message(
            AcousticTrainingCodec.Type.PROBE, 2, b, a, session
        )
        assertTrue(AcousticTrainingStopAndWaitPolicy.isDuplicate(previous.copy(), previous))
        assertFalse(AcousticTrainingStopAndWaitPolicy.isDuplicate(previous.copy(sequence = 1), previous))
        assertFalse(AcousticTrainingStopAndWaitPolicy.isDuplicate(previous.copy(sessionId = "cd".repeat(16)), previous))
        assertFalse(AcousticTrainingStopAndWaitPolicy.isDuplicate(previous.copy(senderNodeId = a), previous))
        val report = previous.copy(
            type = AcousticTrainingCodec.Type.REPORT,
            metrics = AcousticTrainingCodec.Metrics(32, 32, 20.0, 0.5, List(32) { 0.5 })
        )
        val changedReport = report.copy(metrics = report.metrics!!.copy(snrDb = 19.0))
        assertFalse(AcousticTrainingStopAndWaitPolicy.isDuplicate(changedReport, report))
    }

    @Test fun retryAndResponseWindowAreBoundedAndNonZero() {
        assertEquals(3, AcousticTrainingStopAndWaitPolicy.MAX_ATTEMPTS)
        assertTrue(AcousticTrainingStopAndWaitPolicy.RESPONSE_TIMEOUT_MS >= 5_000L)
    }
}
