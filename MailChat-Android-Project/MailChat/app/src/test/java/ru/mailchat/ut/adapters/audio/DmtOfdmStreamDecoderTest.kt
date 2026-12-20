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
