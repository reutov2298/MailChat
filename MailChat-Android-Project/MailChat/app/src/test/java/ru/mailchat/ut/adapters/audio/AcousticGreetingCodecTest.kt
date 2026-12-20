package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class AcousticGreetingCodecTest {
    private fun decode(waveform: ShortArray): AcousticGreetingCodec.Role? {
        val detector = AcousticGreetingDetector()
        val chunks = intArrayOf(240, 317, 512, 127, 701)
        var offset = 0
        var index = 0
        while (offset < waveform.size) {
            val count = minOf(chunks[index++ % chunks.size], waveform.size - offset)
            val chunk = waveform.copyOfRange(offset, offset + count)
            val detected = detector.push(chunk)
            if (detected != null) return detected
            offset += count
        }
        return null
    }

    @Test fun detectsInitiatorMelodyAcrossArbitraryAudioChunks() {
        assertEquals(
            AcousticGreetingCodec.Role.INITIATOR,
            decode(AcousticGreetingCodec.waveform(AcousticGreetingCodec.Role.INITIATOR))
        )
    }

    @Test fun detectsResponderMelodyAcrossArbitraryAudioChunks() {
        assertEquals(
            AcousticGreetingCodec.Role.RESPONDER,
            decode(AcousticGreetingCodec.waveform(AcousticGreetingCodec.Role.RESPONDER))
        )
    }

    @Test fun rejectsBroadbandNoiseAndTruncatedGreeting() {
        val random = Random(91)
        val noise = ShortArray(48_000) { random.nextInt(-1_000, 1_001).toShort() }
        assertNull(decode(noise))
        assertNull(decode(DmtOfdmCodec.modulate("ordinary DMT data".toByteArray())))
        val partial = AcousticGreetingCodec.waveform(AcousticGreetingCodec.Role.INITIATOR)
            .copyOf(48_000 * 2 / 10)
        assertNull(decode(partial))
    }
}
