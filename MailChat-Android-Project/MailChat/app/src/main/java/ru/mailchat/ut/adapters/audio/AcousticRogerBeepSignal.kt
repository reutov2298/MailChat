package ru.mailchat.ut.adapters.audio

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Baofeng UV-5R classic Roger Beep:
 * 1123 Hz for 136 ms immediately followed by 865 Hz for 202 ms.
 *
 * The physical sound is played before the DMT PACKET_ROGER_BEEP marker.
 * The digital marker remains the protocol-level confirmation used by the
 * receiver's turn gate; this waveform is the audible, radio-recognizable cue.
 */
internal object AcousticRogerBeepSignal {
    const val FIRST_FREQUENCY_HZ = 1_123
    const val FIRST_DURATION_MS = 136
    const val SECOND_FREQUENCY_HZ = 865
    const val SECOND_DURATION_MS = 202
    const val FREQUENCY_HZ = FIRST_FREQUENCY_HZ
    const val DURATION_MS = FIRST_DURATION_MS + SECOND_DURATION_MS
    const val FADE_MS = 5
    const val DEFAULT_AMPLITUDE = 0.72

    fun generate(
        sampleRate: Int,
        amplitude: Double = DEFAULT_AMPLITUDE
    ): ShortArray {
        require(sampleRate > 0)
        require(amplitude.isFinite() && amplitude in 0.0..1.0)

        val firstFrameCount = sampleRate * FIRST_DURATION_MS / 1_000
        val secondFrameCount = sampleRate * SECOND_DURATION_MS / 1_000
        val totalFrames = firstFrameCount + secondFrameCount
        val fadeFrames = (sampleRate * FADE_MS / 1_000).coerceAtLeast(1)

        return ShortArray(totalFrames) { index ->
            val firstTone = index < firstFrameCount
            val toneIndex = if (firstTone) index else index - firstFrameCount
            val frequency = if (firstTone) FIRST_FREQUENCY_HZ else SECOND_FREQUENCY_HZ
            val fadeIn = if (index < fadeFrames) index.toDouble() / fadeFrames else 1.0
            val fadeOut = if (index >= totalFrames - fadeFrames) {
                (totalFrames - 1 - index).toDouble() / fadeFrames
            } else {
                1.0
            }
            val envelope = min(1.0, min(fadeIn, fadeOut)).coerceAtLeast(0.0)
            val sample = sin(2.0 * PI * frequency * toneIndex / sampleRate) *
                amplitude * envelope * Short.MAX_VALUE
            sample.toInt().toShort()
        }
    }
}
