package ru.mailchat.app
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
class AcousticMonitorPresentationTest {
    @Test fun graphTapCyclesThroughAllThreeModes() {
        assertEquals("spectrum", nextAcousticGraphMode("waveform"))
        assertEquals("frequency", nextAcousticGraphMode("spectrum"))
        assertEquals("waveform", nextAcousticGraphMode("frequency"))
    }
    @Test fun unknownModeReturnsToMovingSpectrogram() { assertEquals("frequency", nextAcousticGraphMode("unexpected")) }
    @Test fun statusUsesConnectionStage() {
        assertEquals("Обмен ключами", acousticMonitorStatusLabel("waiting_key_ack", "verbose"))
        assertEquals("Канал подключён", acousticMonitorStatusLabel("completed", "verbose"))
    }
    @Test fun missingSignalCollectorIsRestartedEvenWhenCoreCollectorsAreActive() {
        assertTrue(shouldStartUtIntegrationCollectors(true, true, true, false, true))
    }
    @Test fun allCollectorsActiveDoesNotCreateDuplicates() {
        assertFalse(shouldStartUtIntegrationCollectors(true, true, true, true, true))
    }
    @Test fun absentAudioAdapterDoesNotBlockCoreCollectors() {
        assertFalse(shouldStartUtIntegrationCollectors(true, true, true, false, false))
        assertTrue(shouldStartUtIntegrationCollectors(false, true, true, false, false))
    }
}
