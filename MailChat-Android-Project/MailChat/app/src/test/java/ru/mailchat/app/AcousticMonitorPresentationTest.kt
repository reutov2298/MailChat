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
    @Test fun frequencyAxisLabelsUseTheDmtBand() {
        assertEquals("1,5 кГц", acousticSpectrumFrequencyLabel(0.0))
        assertEquals("4,4 кГц", acousticSpectrumFrequencyLabel(15.5))
        assertEquals("7,3 кГц", acousticSpectrumFrequencyLabel(31.0))
    }
    @Test fun samplingRequiresVisibleMonitorAndEnabledAdapter() {
        assertEquals(false, acousticMonitorSamplingEnabled(false, true))
        assertEquals(false, acousticMonitorSamplingEnabled(true, false))
        assertEquals(false, acousticMonitorSamplingEnabled(false, false))
        assertEquals(true, acousticMonitorSamplingEnabled(true, true))
    }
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

    @Test fun visibleLogWindowAndScrollIndicesUseTheSameLastThreeHundredItems() {
        val events = (0 until 450).map { "event-$it" }
        val visible = acousticVisibleLogEvents(events)
        assertEquals(300, visible.size)
        assertEquals("event-150", visible.first())
        assertEquals("event-449", visible.last())
        assertFalse(acousticLogIsAtEnd(298, visible.size))
        assertTrue(acousticLogIsAtEnd(299, visible.size))
    }

    @Test fun manualLogDragPausesFollowAndReachingBottomResumesIt() {
        assertFalse(acousticLogFollowAfterInteraction(true, isUserDragging = true, atEnd = false))
        assertFalse(acousticLogFollowAfterInteraction(false, isUserDragging = false, atEnd = false))
        assertTrue(acousticLogFollowAfterInteraction(false, isUserDragging = false, atEnd = true))
    }

    @Test fun programmaticScrollDoesNotDisableFollowMode() {
        assertTrue(acousticLogFollowAfterInteraction(true, isUserDragging = false, atEnd = false))
    }
}
