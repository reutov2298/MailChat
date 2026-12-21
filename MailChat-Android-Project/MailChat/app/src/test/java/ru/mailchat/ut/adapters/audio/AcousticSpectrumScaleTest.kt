package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticSpectrumScaleTest {
    @Test
    fun frequencyBinsMatchDmtCarrierBand() {
        assertEquals(1_500.0, AcousticSpectrumScale.frequencyHz(0), 0.001)
        assertEquals(7_312.5, AcousticSpectrumScale.frequencyHz(31), 0.001)
        assertEquals(4_406.25, AcousticSpectrumScale.frequencyAtPositionHz(15.5), 0.001)
    }

    @Test
    fun mapsNegativeDbfsIntoVisibleRange() {
        assertEquals(0f, AcousticSpectrumScale.intensity(-120f), 0.0001f)
        assertEquals(0f, AcousticSpectrumScale.intensity(-105f), 0.0001f)
        assertTrue(AcousticSpectrumScale.intensity(-70f) in 0.45f..0.65f)
        assertEquals(1f, AcousticSpectrumScale.intensity(-30f), 0.0001f)
        assertEquals(1f, AcousticSpectrumScale.intensity(0f), 0.0001f)
    }

    @Test
    fun nonFiniteValuesDoNotIlluminateTheGraph() {
        assertEquals(0f, AcousticSpectrumScale.intensity(Float.NaN), 0.0001f)
        assertEquals(0f, AcousticSpectrumScale.intensity(Float.NEGATIVE_INFINITY), 0.0001f)
    }
}
