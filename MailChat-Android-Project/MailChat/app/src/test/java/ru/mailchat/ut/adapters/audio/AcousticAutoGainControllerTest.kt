package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticAutoGainControllerTest {
    @Test fun receiveGainRisesForWeakSignalAndStaysBounded() {
        val controller = AcousticAutoGainController()
        repeat(20) { controller.observeReceiveLevel(-45.0) }
        assertTrue(controller.receiveGain > 1.0)
        assertTrue(controller.receiveGain <= 4.0)
    }

    @Test fun receiveGainFallsForOverdrivenSignal() {
        val controller = AcousticAutoGainController()
        repeat(20) { controller.observeReceiveLevel(-4.0) }
        assertTrue(controller.receiveGain < 1.0)
        assertTrue(controller.receiveGain >= 0.5)
    }

    @Test fun peerFeedbackAdjustsTransmitGainAndIgnoresUnavailableLevel() {
        val controller = AcousticAutoGainController()
        repeat(20) { controller.observeRemoteReceiveLevel(-42.0) }
        assertTrue(controller.transmitGain > 1.0)
        assertTrue(controller.transmitGain <= 1.5)
        val before = controller.transmitGain
        assertEquals(before, controller.observeRemoteReceiveLevel(-1200.0), 0.0001)
    }

    @Test fun disablingAutomaticTuningRestoresUnityGainAndStopsFurtherChanges() {
        val controller = AcousticAutoGainController()
        repeat(10) { controller.observeReceiveLevel(-45.0) }
        repeat(10) { controller.observeRemoteReceiveLevel(-45.0) }
        controller.setEnabled(false)
        assertEquals(1.0, controller.receiveGain, 0.0001)
        assertEquals(1.0, controller.transmitGain, 0.0001)
        repeat(10) {
            controller.observeReceiveLevel(-45.0)
            controller.observeRemoteReceiveLevel(-45.0)
        }
        assertEquals(1.0, controller.receiveGain, 0.0001)
        assertEquals(1.0, controller.transmitGain, 0.0001)
    }

    @Test fun transmitGainCanBeResetForANewAcousticSession() {
        val controller = AcousticAutoGainController()
        repeat(10) { controller.observeRemoteReceiveLevel(-45.0) }
        controller.resetTransmitGain()
        assertEquals(1.0, controller.transmitGain, 0.0001)
    }
}
