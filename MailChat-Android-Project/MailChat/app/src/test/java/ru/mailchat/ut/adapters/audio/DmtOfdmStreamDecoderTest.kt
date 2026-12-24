package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DmtOfdmStreamDecoderTest {
    private fun decode(
        transmitProfile: DmtOfdmCodec.SubcarrierProfile,
        receiveProfiles: List<DmtOfdmCodec.SubcarrierProfile>
    ): Pair<ByteArray?, Long> {
        val payload = "negotiated acoustic profile".toByteArray(Charsets.US_ASCII)
        val waveform = DmtOfdmCodec.modulate(payload, profile = transmitProfile)
        val decoder = DmtOfdmStreamDecoder(profileCandidatesProvider = { receiveProfiles })
        var decoded: ByteArray? = null
        var offset = 0
        while (offset < waveform.size) {
            val count = minOf(240, waveform.size - offset)
            val chunk = waveform.copyOfRange(offset, offset + count)
            decoder.push(chunk)?.let { decoded = it }
            offset += count
        }
        repeat(8) {
            decoder.push(ShortArray(240))?.let { decoded = it }
        }
        return decoded to decoder.completedFrames
    }

    @Test fun decodesIdentitySizedMarkedControlFrameWithNegotiatedProfile() {
        val identityPayload = ByteArray(450).also { java.util.Random(20261221L).nextBytes(it) }
        val marked = AcousticTurnMarkerCodec.wrap(13, identityPayload)
        val negotiated = DmtOfdmCodec.SubcarrierProfile((0 until 16).toList())
        val waveform = DmtOfdmCodec.modulate(marked, profile = negotiated)
        val decoder = DmtOfdmStreamDecoder(profileCandidatesProvider = { listOf(negotiated) })
        var decoded: ByteArray? = null
        var offset = 0
        while (offset < waveform.size && decoded == null) {
            val count = minOf(240, waveform.size - offset)
            decoded = decoder.push(waveform.copyOfRange(offset, offset + count))
            offset += count
        }
        repeat(30) {
            if (decoded == null) decoded = decoder.push(ShortArray(240))
        }
        assertArrayEquals(marked, decoded)
        assertTrue(decoder.lastDecodeFailureReason == null)
        assertTrue(decoder.lastFrameSampleCount > 0)
        assertTrue("all 32 carriers must have a quality value", decoder.lastSubcarrierQuality.size == 32)
        assertTrue("selected profile must be retained", decoder.lastDiagnosticSubcarrierIndices == negotiated.indices)
        assertTrue("attempted profile must be retained", decoder.lastAttemptedSubcarrierIndices == negotiated.indices)
        assertTrue("channel estimate must cover all 32 physical carriers", decoder.lastChannelEstimate?.gains?.size == 32)
        assertTrue("successful frame must mark profile carriers as used", decoder.lastSubcarrierDecodeSucceeded)
        assertTrue("quality values must be finite", decoder.lastSubcarrierQuality.all { it.isFinite() && it >= 0.0 })
        assertTrue(decoder.lastDecodePayloadLength == marked.size)
        assertTrue(decoder.lastDecodeAvailableSymbols > 0)
        assertTrue((decoder.lastDecodeRequiredSymbols ?: 0) > 0)
        assertTrue(decoder.lastDecodeAvailableSymbols >= (decoder.lastDecodeRequiredSymbols ?: Int.MAX_VALUE))
    }

    @Test fun streamDecoderRetainsPilotAndTimingDiagnostics() {
        val payload = "stream diagnostic propagation".toByteArray(Charsets.US_ASCII)
        val waveform = DmtOfdmCodec.modulate(payload)
        val decoder = DmtOfdmStreamDecoder()
        var decoded: ByteArray? = null
        var offset = 0
        while (offset < waveform.size) {
            val count = minOf(240, waveform.size - offset)
            decoder.push(waveform.copyOfRange(offset, offset + count))?.let { decoded = it }
            offset += count
        }
        repeat(12) {
            decoder.push(ShortArray(240))?.let { decoded = it }
        }

        assertArrayEquals(payload, decoded)
        assertTrue(decoder.lastPreambleOffsetSamples != null)
        assertTrue(decoder.lastPreambleOffsetSamples!! > 0)
        assertTrue((decoder.lastPreambleCorrelation ?: 0.0) > 0.95)
        assertTrue(decoder.lastEstimatedCfoHz != null)
        assertTrue(kotlin.math.abs(decoder.lastEstimatedCfoHz!!) < 0.5)
        assertTrue(decoder.lastPilotPhaseSpreadRadians != null)
        assertTrue(decoder.lastFrameClippedSamples == 0)
        assertTrue(decoder.lastFrameRmsDbfs != null)
        assertTrue("completed PCM frame must retain its start timestamp", decoder.lastCompletedFrameStartedAtMs > 0L)
        assertTrue("frame start cannot be in the future", decoder.lastCompletedFrameStartedAtMs <= System.currentTimeMillis())
    }

    @Test fun reportsCaptureBufferOverflowInsteadOfSilentlyDroppingFrame() {
        val payload = ByteArray(300) { (it % 251).toByte() }
        val waveform = DmtOfdmCodec.modulate(
            payload,
            profile = DmtOfdmCodec.SubcarrierProfile((0 until 16).toList())
        )
        val decoder = DmtOfdmStreamDecoder(
            maxBufferedMs = 1_000,
            profileCandidatesProvider = { listOf(DmtOfdmCodec.SubcarrierProfile((0 until 16).toList())) }
        )
        var offset = 0
        while (offset < waveform.size && decoder.bufferOverflowCount == 0L) {
            val count = minOf(240, waveform.size - offset)
            decoder.push(waveform.copyOfRange(offset, offset + count))
            offset += count
        }
        assertTrue("oversized capture must be counted", decoder.bufferOverflowCount > 0L)
        assertTrue("overflow must retain the captured sample count", decoder.lastBufferOverflowSamples >= 48_000)
    }

    @Test fun detailedDemodulatorReportsPreambleFailure() {
        val result = DmtOfdmCodec.demodulateWithDiagnostics(ShortArray(4_000))
        assertTrue(result.payload == null)
        assertTrue(result.failureReason == "preamble_not_found")
    }

    @Test fun decodesUsingNegotiatedReducedSubcarrierProfile() {
        val negotiated = DmtOfdmCodec.SubcarrierProfile((0 until 16).toList())
        val payload = "negotiated acoustic profile".toByteArray(Charsets.US_ASCII)
        val (decoded, completed) = decode(negotiated, listOf(negotiated))
        assertArrayEquals(payload, decoded)
        assertTrue(completed > 0)
    }

    @Test fun retainsDefaultProfileAsTransitionFallback() {
        val negotiated = DmtOfdmCodec.SubcarrierProfile((0 until 16).toList())
        val payload = "negotiated acoustic profile".toByteArray(Charsets.US_ASCII)
        val (decoded, completed) = decode(DmtOfdmCodec.DEFAULT_PROFILE, listOf(negotiated, DmtOfdmCodec.DEFAULT_PROFILE))
        assertArrayEquals(payload, decoded)
        assertTrue(completed > 0)
    }
}
