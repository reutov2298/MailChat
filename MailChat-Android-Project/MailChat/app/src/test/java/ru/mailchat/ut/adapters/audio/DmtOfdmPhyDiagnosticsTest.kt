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
        assertNotNull(result.requiredDataSymbols)
        assertTrue(result.availableSymbols >= result.requiredDataSymbols!!)
        assertEquals(result.availableSymbols, result.symbolMetrics.size)
        result.symbolMetrics.forEachIndexed { symbolIndex, symbol ->
            assertEquals(symbolIndex, symbol.symbolIndex)
            assertEquals(32, symbol.carriers.size)
            assertEquals(
                result.preambleOffsetSamples!! + 2 * DmtOfdmCodec.SYMBOL_SAMPLES +
                    symbolIndex * DmtOfdmCodec.SYMBOL_SAMPLES,
                symbol.offsetSamples
            )
            symbol.carriers.forEachIndexed { carrierIndex, carrier ->
                assertEquals(carrierIndex, carrier.carrierIndex)
                assertEquals(16 + carrierIndex * 2, carrier.fftBin)
                assertEquals("used", carrier.status)
                assertTrue(carrier.receivedMagnitude.isFinite())
                assertTrue(carrier.channelGain.isFinite())
                assertTrue(carrier.normalizedGain.isFinite())
                assertTrue(carrier.normalizedGain >= 0.0)
                assertNotNull(carrier.phaseErrorRadians)
                assertTrue(carrier.phaseErrorRadians!!.isFinite())
            }
        }
    }

    @Test
    fun recordsUsedAndSkippedCarriersForReducedProfile() {
        val profile = DmtOfdmCodec.SubcarrierProfile((16 until 32).toList())
        val payload = "CARRIER-HISTORY".toByteArray(Charsets.US_ASCII)
        val result = DmtOfdmCodec.demodulateWithDiagnostics(
            DmtOfdmCodec.modulate(payload, profile = profile),
            profile = profile
        )

        assertArrayEquals(payload, result.payload)
        assertTrue(result.symbolMetrics.isNotEmpty())
        result.symbolMetrics.forEach { symbol ->
            assertEquals(32, symbol.carriers.size)
            assertEquals(16, symbol.carriers.count { it.status == "used" })
            assertEquals(16, symbol.carriers.count { it.status == "skipped" })
            symbol.carriers.forEach { carrier ->
                if (carrier.status == "used") {
                    assertNotNull(carrier.phaseErrorRadians)
                } else {
                    assertEquals(null, carrier.phaseErrorRadians)
                }
                assertTrue(carrier.normalizedGain.isFinite())
            }
        }
    }

    @Test
    fun reportsPilotPhaseDriftUnderDeterministicSampleClockOffset() {
        val payload = ByteArray(173) { ((it * 19 + 7) and 0xFF).toByte() }
        val waveform = DmtOfdmCodec.modulate(payload)
        val ppm = 500.0
        val ratio = 1.0 + ppm / 1_000_000.0
        val outputSize = ((waveform.size - 1) / ratio).toInt() + 1
        val resampled = ShortArray(outputSize) { index ->
            val sourcePosition = index * ratio
            val left = sourcePosition.toInt().coerceIn(0, waveform.lastIndex)
            val right = (left + 1).coerceAtMost(waveform.lastIndex)
            val fraction = sourcePosition - left
            (waveform[left] * (1.0 - fraction) + waveform[right] * fraction)
                .toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }

        val result = DmtOfdmCodec.demodulateWithDiagnostics(resampled)

        assertNotNull(result.preambleOffsetSamples)
        assertNotNull(result.estimatedCfoHz)
        assertTrue("sample clock drift must produce measurable pilot phase drift",
            abs(result.estimatedCfoHz!!) > 0.5)
        assertNotNull(result.pilotPhaseSpreadRadians)
        assertTrue(result.pilotPhaseSpreadRadians!! > 0.01)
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
