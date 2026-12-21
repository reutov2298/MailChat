package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DmtOfdmPhyDiagnosticsTest {
    @Test
    fun cleanFrameReportsPreamblePilotAndPerSymbolMetrics() {
        val payload = ByteArray(173) { ((it * 37 + 11) and 0xFF).toByte() }
        val waveform = DmtOfdmCodec.modulate(payload)
        val result = DmtOfdmCodec.demodulateWithDiagnostics(waveform)

        assertArrayEquals(payload, result.payload)
        assertEquals(DmtOfdmCodec.SAMPLE_RATE / 10, result.preambleOffsetSamples)
        assertNotNull(result.preambleCorrelation)
        assertTrue(result.preambleCorrelation!! > 0.95)
        assertNotNull(result.estimatedCfoHz)
        assertTrue(abs(result.estimatedCfoHz!!) < 0.5)
        assertNotNull(result.pilotPhaseDeltaRadians)
        assertTrue(abs(result.pilotPhaseDeltaRadians!!) < 0.05)
        assertNotNull(result.pilotPhaseSpreadRadians)
        assertTrue(result.pilotPhaseSpreadRadians!! < 0.05)
        assertNotNull(result.pilotGainDeltaDb)
        assertTrue(abs(result.pilotGainDeltaDb!!) < 0.5)
        assertNotNull(result.firstDataPhaseErrorRadians)
        assertNotNull(result.lastDataPhaseErrorRadians)
        assertNotNull(result.maxDataPhaseErrorRadians)
    }

    @Test
    fun reportsExactPreambleOffsetAfterArbitraryLeadingSamples() {
        val leadingSamples = 137
        val payload = "TIMING-DIAGNOSTIC".toByteArray(Charsets.US_ASCII)
        val waveform = DmtOfdmCodec.modulate(payload)
        val shifted = ShortArray(leadingSamples + waveform.size)
        waveform.copyInto(shifted, leadingSamples)

        val result = DmtOfdmCodec.demodulateWithDiagnostics(shifted)

        assertArrayEquals(payload, result.payload)
        assertEquals(DmtOfdmCodec.SAMPLE_RATE / 10 + leadingSamples, result.preambleOffsetSamples)
        assertTrue((result.preambleCorrelation ?: 0.0) > 0.95)
    }
}
