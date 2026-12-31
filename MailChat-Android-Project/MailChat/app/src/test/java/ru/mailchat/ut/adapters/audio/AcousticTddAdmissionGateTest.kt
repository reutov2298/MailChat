package ru.mailchat.ut.adapters.audio

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticTddAdmissionGateTest {
    @Test
    fun pollReservesAckBeforeLaterSendCanEnterTurn() = runBlocking {
        val gate = AcousticTddAdmissionGate()
        val decision = gate.reservePollResponse()
        assertTrue(decision is AcousticTddAdmissionGate.PollDecision.ReserveAck)
        val ack = (decision as AcousticTddAdmissionGate.PollDecision.ReserveAck).reservation

        val send = gate.registerSend()
        assertSame(ack, send.ackToWaitFor)
        assertEquals(1, gate.pendingSendCount)

        val waiting = async { gate.awaitAckTurn(send); true }
        assertTrue(!waiting.isCompleted)
        gate.releaseAck(ack)
        assertTrue(withTimeout(1_000L) { waiting.await() })

        gate.completeSend(send)
        assertEquals(0, gate.pendingSendCount)
    }

    @Test
    fun sendRegisteredBeforePollReceivesGrantInsteadOfSchedulingAck() {
        val gate = AcousticTddAdmissionGate()
        val send = gate.registerSend()

        assertSame(
            AcousticTddAdmissionGate.PollDecision.GrantPendingSend,
            gate.reservePollResponse()
        )
        assertEquals(1, gate.pendingSendCount)
        gate.completeSend(send)
        assertEquals(0, gate.pendingSendCount)
    }

    @Test
    fun repeatedCompletionAndAckReleaseAreSafe() {
        val gate = AcousticTddAdmissionGate()
        val ack = (gate.reservePollResponse() as AcousticTddAdmissionGate.PollDecision.ReserveAck).reservation
        gate.releaseAck(ack)
        gate.releaseAck(ack)

        val send = gate.registerSend()
        gate.completeSend(send)
        gate.completeSend(send)
        assertEquals(0, gate.pendingSendCount)
    }
}
