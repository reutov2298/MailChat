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
            val result = detector.push(waveform, length = 0) // validate empty chunks are harmless
            if (result != null) return result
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
        val noise = ShortArray(48_000).also { Random(91).nextBytes(ByteArray(it.size).also { bytes ->
            it.indices.forEach { index -> bytes[index] = (Random(91).nextInt(-100, 101)).toByte() }
        }).also { bytes -> bytes.forEachIndexed { index, value -> it[index] = value.toShort() } } }
        assertNull(decode(noise))
        val partial = AcousticGreetingCodec.waveform(AcousticGreetingCodec.Role.INITIATOR)
            .copyOf(48_000 * 2 / 10)
        assertNull(decode(partial))
    }
}
