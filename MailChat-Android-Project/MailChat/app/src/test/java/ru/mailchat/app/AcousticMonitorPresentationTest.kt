package ru.mailchat.app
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
}
