package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioAdapterSettingsTest {
    @Test fun normalizesBeaconIntervalBounds() {
        val settings = AudioAdapterSettings(
            beaconIntervalFromSeconds = 8,
            beaconIntervalToSeconds = 3
        ).normalized()
        assertEquals(8, settings.beaconIntervalFromSeconds)
        assertEquals(8, settings.beaconIntervalToSeconds)
    }

    @Test fun clampsBeaconIntervalToSupportedRange() {
        val settings = AudioAdapterSettings(
            beaconIntervalFromSeconds = -5,
            beaconIntervalToSeconds = 200
        ).normalized()
        assertEquals(AudioAdapterSettings.MIN_BEACON_INTERVAL_SECONDS, settings.beaconIntervalFromSeconds)
        assertEquals(AudioAdapterSettings.MAX_BEACON_INTERVAL_SECONDS, settings.beaconIntervalToSeconds)
    }

    @Test fun keepsRogerBeepPreferenceIndependent() {
        assertTrue(AudioAdapterSettings(rogerBeepEnabled = true).normalized().rogerBeepEnabled)
        assertEquals(false, AudioAdapterSettings(rogerBeepEnabled = false).normalized().rogerBeepEnabled)
    }
}
