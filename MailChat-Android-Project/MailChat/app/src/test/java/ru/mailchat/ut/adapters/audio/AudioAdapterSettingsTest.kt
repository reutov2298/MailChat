package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioAdapterSettingsTest {
    @Test fun normalizesBeaconIntervalBounds() {
        val settings = AudioAdapterSettings(
            beaconIntervalFromSeconds = 8.0,
            beaconIntervalToSeconds = 3.0
        ).normalized()
        assertEquals(8.0, settings.beaconIntervalFromSeconds, 0.0)
        assertEquals(8.0, settings.beaconIntervalToSeconds, 0.0)
    }

    @Test fun clampsBeaconIntervalToSupportedRange() {
        val settings = AudioAdapterSettings(
            beaconIntervalFromSeconds = -5.0,
            beaconIntervalToSeconds = 200.0
        ).normalized()
        assertEquals(AudioAdapterSettings.MIN_BEACON_INTERVAL_SECONDS, settings.beaconIntervalFromSeconds, 0.0)
        assertEquals(AudioAdapterSettings.MAX_BEACON_INTERVAL_SECONDS, settings.beaconIntervalToSeconds, 0.0)
    }

    @Test fun usesFifteenToTwentySecondBeaconDefaultsForNewSettings() {
        val settings = AudioAdapterSettings().normalized()
        assertEquals(15.0, settings.beaconIntervalFromSeconds, 0.0)
        assertEquals(20.0, settings.beaconIntervalToSeconds, 0.0)
    }

    @Test fun keepsRogerBeepPreferenceIndependent() {
        assertTrue(AudioAdapterSettings(rogerBeepEnabled = true).normalized().rogerBeepEnabled)
        assertEquals(false, AudioAdapterSettings(rogerBeepEnabled = false).normalized().rogerBeepEnabled)
    }
}
