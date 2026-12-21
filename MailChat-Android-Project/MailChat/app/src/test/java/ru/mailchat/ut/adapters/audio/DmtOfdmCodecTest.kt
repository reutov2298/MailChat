package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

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
    fun highFrequencyBeaconBandRoundTripsWithoutChangingDefaultDataBand() {
        val payload = "HIGH-FREQUENCY-CALLSIGN".toByteArray()
        val beacon = DmtOfdmCodec.modulate(
            payload,
            firstBin = DmtOfdmCodec.BEACON_FIRST_BIN
        )
        assertEquals(14_062.5, DmtOfdmCodec.frequencyHzForSubcarrier(0, DmtOfdmCodec.BEACON_FIRST_BIN), 0.001)
        assertEquals(19_875.0, DmtOfdmCodec.frequencyHzForSubcarrier(31, DmtOfdmCodec.BEACON_FIRST_BIN), 0.001)
        assertArrayEquals(
            payload,
            DmtOfdmCodec.demodulate(beacon, firstBin = DmtOfdmCodec.BEACON_FIRST_BIN)!!
        )

        val ordinary = DmtOfdmCodec.modulate(payload)
        assertArrayEquals(payload, DmtOfdmCodec.demodulate(ordinary)!!)
        assertNull(DmtOfdmCodec.demodulate(beacon))
    }

    @Test
    fun streamDecoderFindsHighFrequencyBeaconAndKeepsDefaultBandSupport() {
        val payload = "HIGH-FREQUENCY-CALLSIGN".toByteArray()
        val beacon = DmtOfdmCodec.modulate(payload, firstBin = DmtOfdmCodec.BEACON_FIRST_BIN)
        val decoder = DmtOfdmStreamDecoder(
            frequencyFirstBinsProvider = {
                listOf(DmtOfdmCodec.BEACON_FIRST_BIN, DmtOfdmCodec.DEFAULT_FIRST_BIN)
            }
        )
        var decoded: ByteArray? = null
        var offset = 0
        while (offset < beacon.size && decoded == null) {
            val count = minOf(240, beacon.size - offset)
            decoded = decoder.push(beacon.copyOfRange(offset, offset + count))
            offset += count
        }
        repeat(20) {
            if (decoded == null) decoded = decoder.push(ShortArray(240))
        }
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
    fun repeatedBitFecCorrectsOneErrorInEachTriplet() {
        val original = listOf(true, false, true, true, false)
        val damaged = original.flatMap { bit -> listOf(bit, !bit, bit) }
        assertEquals(original, DmtOfdmCodec.decodeRepeatedBits(damaged, original.size))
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
    fun streamDecoderFindsDmtFrameAfterMelodicDiscoveryGreeting() {
        val payload = "DMT AFTER GREETING".toByteArray()
        val greeting = AcousticGreetingCodec.waveform(AcousticGreetingCodec.Role.INITIATOR)
        val modem = DmtOfdmCodec.modulate(payload)
        val combined = ShortArray(greeting.size + modem.size).also {
            greeting.copyInto(it)
            modem.copyInto(it, greeting.size)
        }
        val decoder = DmtOfdmStreamDecoder()
        val greetingDetector = AcousticGreetingDetector()
        var decoded: ByteArray? = null
        var detectedGreeting: AcousticGreetingCodec.Role? = null
        var offset = 0
        val chunks = intArrayOf(240, 317, 512, 127, 701)
        var chunkIndex = 0
        while (offset < combined.size && decoded == null) {
            val count = minOf(chunks[chunkIndex++ % chunks.size], combined.size - offset)
            val block = combined.copyOfRange(offset, offset + count)
            val greetingRole = greetingDetector.push(block)
            if (greetingRole != null) {
                detectedGreeting = greetingRole
                decoder.reset()
            } else {
                decoded = decoder.push(block)
            }
            offset += count
        }
        repeat(30) {
            if (decoded == null) decoded = decoder.push(ShortArray(240))
        }
        assertEquals(AcousticGreetingCodec.Role.INITIATOR, detectedGreeting)
        assertTrue("No complete DMT capture after greeting; frames=${decoder.completedFrames}", decoder.completedFrames > 0)
        assertNotNull("DMT preamble was not found after greeting", decoder.lastChannelEstimate)
        assertNotNull("DMT payload failed after greeting", decoded)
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
