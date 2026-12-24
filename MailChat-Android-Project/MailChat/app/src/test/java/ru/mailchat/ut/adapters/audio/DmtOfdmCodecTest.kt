package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random
import kotlin.math.PI
import kotlin.math.sin

class DmtOfdmCodecTest {
    @Test
    fun emptyPayloadRoundTrips() {
        val encoded = DmtOfdmCodec.modulate(byteArrayOf())
        assertArrayEquals(byteArrayOf(), DmtOfdmCodec.demodulate(encoded)!!)
    }

    @Test
    fun arbitraryBinaryPayloadRoundTrips() {
        val payload = ByteArray(257).also { Random(42).nextBytes(it) }
        val encoded = DmtOfdmCodec.modulate(payload)
        assertArrayEquals(payload, DmtOfdmCodec.demodulate(encoded)!!)
    }

    @Test
    fun callsignBeaconUsesTheRestoredLegacyBand() {
        val payload = "CALLSIGN-LEGACY-BAND".toByteArray()
        assertEquals(DmtOfdmCodec.DEFAULT_FIRST_BIN, DmtOfdmCodec.BEACON_FIRST_BIN)
        val beacon = DmtOfdmCodec.modulate(payload, firstBin = DmtOfdmCodec.BEACON_FIRST_BIN)
        assertEquals(1_500.0, DmtOfdmCodec.frequencyHzForSubcarrier(0, DmtOfdmCodec.BEACON_FIRST_BIN), 0.001)
        assertEquals(7_312.5, DmtOfdmCodec.frequencyHzForSubcarrier(31, DmtOfdmCodec.BEACON_FIRST_BIN), 0.001)
        assertArrayEquals(payload, DmtOfdmCodec.demodulate(beacon)!!)
    }

    @Test
    fun discoveryDecoderUsesOnlyTheRestoredLegacyBand() {
        val payload = "CALLSIGN-LEGACY-BAND".toByteArray()
        val beacon = DmtOfdmCodec.modulate(payload, firstBin = DmtOfdmCodec.BEACON_FIRST_BIN)
        val decoder = DmtOfdmStreamDecoder(
            frequencyFirstBinsProvider = { listOf(DmtOfdmCodec.DEFAULT_FIRST_BIN) }
        )
        var decoded: ByteArray? = null
        var offset = 0
        while (offset < beacon.size && decoded == null) {
            val count = minOf(240, beacon.size - offset)
            decoded = decoder.push(beacon.copyOfRange(offset, offset + count))
            offset += count
        }
        repeat(20) { if (decoded == null) decoded = decoder.push(ShortArray(240)) }
        assertArrayEquals(payload, decoded!!)
    }

    @Test
    fun negotiatedSubcarrierProfileRoundTripsPayload() {
        val profile = DmtOfdmCodec.SubcarrierProfile((8..23).toList())
        val payload = ByteArray(180).also { Random(991).nextBytes(it) }
        val waveform = DmtOfdmCodec.modulate(payload, profile = profile)
        assertArrayEquals(payload, DmtOfdmCodec.demodulate(waveform, profile)!!)
    }

    @Test
    fun streamDecoderAcceptsDefaultAndCandidateProfileDuringActivation() {
        val selected = DmtOfdmCodec.SubcarrierProfile((4..27).toList())
        val candidates = { listOf(selected, DmtOfdmCodec.DEFAULT_PROFILE) }
        val payloads = listOf("DEFAULT-PROFILE".toByteArray(), "SELECTED-PROFILE".toByteArray())
        for ((index, payload) in payloads.withIndex()) {
            val waveform = if (index == 0) DmtOfdmCodec.modulate(payload)
                else DmtOfdmCodec.modulate(payload, profile = selected)
            val decoder = DmtOfdmStreamDecoder(profileCandidatesProvider = candidates)
            var decoded: ByteArray? = null
            var offset = 0
            while (offset < waveform.size && decoded == null) {
                val count = minOf(240, waveform.size - offset)
                decoded = decoder.push(waveform.copyOfRange(offset, offset + count))
                offset += count
            }
            repeat(20) {
                if (decoded == null) decoded = decoder.push(ShortArray(240))
            }
            assertArrayEquals(payload, decoded!!)
        }
    }

    @Test
    fun subcarrierProfileRejectsInvalidOrTooSmallCarrierSets() {
        assertTrue(runCatching { DmtOfdmCodec.SubcarrierProfile((0..14).toList()) }.isFailure)
        assertTrue(runCatching { DmtOfdmCodec.SubcarrierProfile((0..15).toList() + 15) }.isFailure)
        assertTrue(runCatching { DmtOfdmCodec.SubcarrierProfile((0..15).toList().reversed()) }.isFailure)
    }

    @Test
    fun channelTrainingFindsAllSubcarriersOnCleanLoopback() {
        val encoded = DmtOfdmCodec.modulate("DMT TRAINING".toByteArray())
        val report = DmtOfdmCodec.analyzeChannel(encoded)
        assertNotNull(report)
        assertEquals(DmtOfdmCodec.SUBCARRIER_COUNT, report!!.totalSubcarriers)
        assertEquals(DmtOfdmCodec.SUBCARRIER_COUNT, report.activeSubcarriers)
        assertEquals(DmtOfdmCodec.SUBCARRIER_COUNT, report.gains.size)
    }

    @Test
    fun preambleDetectionSurvivesModerateEchoGainAndNoise() {
        val payload = "PILOT-SYNC-ROBUSTNESS".toByteArray()
        val encoded = DmtOfdmCodec.modulate(payload)
        val delayedEchoSamples = 24 // 0.5 ms, within the 64-sample cyclic prefix.
        val noiseGenerator = Random(20261224L)
        val received = ShortArray(encoded.size) { index ->
            val direct = encoded[index] * 0.55
            val echo = if (index >= delayedEchoSamples) {
                encoded[index - delayedEchoSamples] * 0.18
            } else {
                0.0
            }
            val noiseSample = noiseGenerator.nextInt(-100, 101)
            (direct + echo + noiseSample).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        val result = DmtOfdmCodec.demodulateWithDiagnostics(received)
        assertArrayEquals(payload, result.payload)
        assertNotNull(result.preambleOffsetSamples)
        assertNotNull(result.preambleCorrelation)
    }

    @Test
    fun preambleDetectorRejectsEndAndRogerPureTones() {
        for (frequencyHz in listOf(4_100.0, 1_123.0, 865.0, 5_750.0)) {
            val tone = ShortArray(16_000) { index ->
                (sin(2.0 * PI * frequencyHz * index / DmtOfdmCodec.SAMPLE_RATE) * 20_000.0).toInt().toShort()
            }
            val result = DmtOfdmCodec.demodulateWithDiagnostics(tone)
            assertEquals(
                "single $frequencyHz Hz control tone must not look like a DMT preamble",
                "preamble_not_found",
                result.failureReason
            )
            assertNotNull(result.preambleCorrelation)
            if (frequencyHz == 5_750.0) {
                assertTrue(
                    "broadband pilot occupancy must reject a narrow tone even when correlation reaches threshold",
                    result.preambleCorrelation!! >= 0.22
                )
            } else {
                assertTrue(result.preambleCorrelation!! < 0.22)
            }
        }
    }

    @Test
    fun repeatedBitFecCorrectsOneErrorInEachTriplet() {
        val original = listOf(true, false, true, true, false)
        val damaged = original.flatMap { bit -> listOf(bit, !bit, bit) }
        assertEquals(original, DmtOfdmCodec.decodeRepeatedBits(damaged, original.size))
    }

    @Test
    fun softFecWeightsClearObservationsAboveTwoWeakWrongVotes() {
        val original = listOf(true, false, true, false)
        val bits = listOf(
            true, false, false,
            false, true, true,
            true, false, true,
            false, false, true
        )
        val weights = listOf(
            0.95, 0.10, 0.12,
            0.90, 0.08, 0.11,
            0.5, 0.5, 0.5,
            0.5, 0.5, 0.5
        )
        assertEquals(original, DmtOfdmCodec.decodeRepeatedSoftBits(bits, weights, original.size))
    }

    @Test
    fun softFecRecoversWhenTwoCopiesAreErased() {
        val original = List(64) { it % 3 == 0 }
        val bits = original.flatMap { bit -> listOf(!bit, !bit, bit) }
        val weights = original.flatMap { listOf(0.0, 0.0, 1.0) }
        assertEquals(original, DmtOfdmCodec.decodeRepeatedSoftBits(bits, weights, original.size))
    }

    @Test
    fun softFecRecoversWhenOneCopyIsErasedAndAnotherIsWeaklyWrong() {
        val original = List(64) { it % 2 == 0 }
        val bits = original.flatMap { bit -> listOf(bit, !bit, !bit) }
        val weights = original.flatMap { listOf(0.9, 0.1, 0.0) }
        assertEquals(original, DmtOfdmCodec.decodeRepeatedSoftBits(bits, weights, original.size))
    }

    @Test
    fun softFecRejectsIncompleteReliabilityVector() {
        assertNull(DmtOfdmCodec.decodeRepeatedSoftBits(listOf(true, false, true), listOf(0.9, 0.8), 1))
    }

    @Test
    fun truncatedAndUnframedSignalsAreRejected() {
        val encoded = DmtOfdmCodec.modulate("HELLO".toByteArray())
        assertNull(DmtOfdmCodec.demodulate(encoded.copyOf(encoded.size / 2)))
        assertNull(DmtOfdmCodec.demodulate(ShortArray(4_000)))
    }

    @Test
    fun streamDecoderHandlesArbitraryAudioRecordChunkBoundaries() {
        val payload = ByteArray(113).also { Random(77).nextBytes(it) }
        val waveform = DmtOfdmCodec.modulate(payload)
        val decoder = DmtOfdmStreamDecoder()
        var decoded: ByteArray? = null
        var offset = 0
        val chunkSizes = intArrayOf(240, 317, 512, 127, 701)
        var chunkIndex = 0
        while (offset < waveform.size && decoded == null) {
            val count = minOf(chunkSizes[chunkIndex++ % chunkSizes.size], waveform.size - offset)
            decoded = decoder.push(waveform.copyOfRange(offset, offset + count))
            offset += count
        }
        repeat(20) {
            if (decoded == null) decoded = decoder.push(ShortArray(240))
        }
        assertArrayEquals(payload, decoded!!)
    }

    @Test
    fun streamDecoderAdaptsReceiveGainBetweenFramesWithoutChangingGainMidFrame() {
        val payload = "LOW LEVEL DMT".toByteArray()
        val waveform = DmtOfdmCodec.modulate(payload, amplitude = 0.15)
        val decoder = DmtOfdmStreamDecoder()
        var decoded: ByteArray? = null
        var offset = 0
        while (offset < waveform.size && decoded == null) {
            val count = minOf(240, waveform.size - offset)
            decoded = decoder.push(waveform.copyOfRange(offset, offset + count))
            offset += count
        }
        repeat(20) {
            if (decoded == null) decoded = decoder.push(ShortArray(240))
        }
        assertArrayEquals(payload, decoded!!)
        assertTrue(decoder.lastFrameRmsDbfs != null)
        assertTrue(decoder.currentReceiveGain > 1.0)
        assertTrue(decoder.currentReceiveGain <= 4.0)
    }

    @Test
    fun streamDecoderRejectsNoiseAndResetsAfterIncompleteSignal() {
        val decoder = DmtOfdmStreamDecoder()
        repeat(40) { decoder.push(ShortArray(240) { if (it % 2 == 0) 90 else -90 }) }
        assertNull(decoder.push(ShortArray(240)))
    }
}
