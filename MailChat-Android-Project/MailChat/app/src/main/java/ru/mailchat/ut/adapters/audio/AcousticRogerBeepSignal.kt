package ru.mailchat.ut.adapters.audio

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Audible, deterministic Roger Beep tone. The DMT Roger Beep marker is sent
 * after this waveform so the peer only opens its next-turn gate after the
 * acoustic cue has completed and the marker has been decoded.
 */
internal object AcousticRogerBeepSignal {
    const val FREQUENCY_HZ = 880
    const val DURATION_MS = 240
    const val FADE_MS = 8
    const val DEFAULT_AMPLITUDE = 0.72

    fun generate(
        sampleRate: Int,
        amplitude: Double = DEFAULT_AMPLITUDE
    ): ShortArray {
        require(sampleRate > 0)
        require(amplitude.isFinite() && amplitude in 0.0..1.0)
        val frameCount = sampleRate * DURATION_MS / 1_000
        val fadeFrames = (sampleRate * FADE_MS / 1_000).coerceAtLeast(1)
        return ShortArray(frameCount) { index ->
            val fadeIn = min(1.0, index.toDouble() / fadeFrames)
            val fadeOut = min(1.0, (frameCount - 1 - index).toDouble() / fadeFrames)
            val envelope = min(fadeIn, fadeOut)
            val sample = sin(2.0 * PI * FREQUENCY_HZ * index / sampleRate) *
                amplitude * envelope * Short.MAX_VALUE
            sample.toInt().toShort()
        }
    }
}
