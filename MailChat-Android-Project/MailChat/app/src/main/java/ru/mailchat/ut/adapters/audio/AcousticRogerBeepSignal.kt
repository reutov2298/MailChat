package ru.mailchat.ut.adapters.audio

import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Baofeng UV-5R classic Roger Beep:
 * 1123 Hz for 136 ms immediately followed by 865 Hz for 202 ms.
 *
 * The physical sound is played before the optional DMT PACKET_ROGER_BEEP marker.
 * Either physical component can independently complete the acoustic turn gate;
 * the digital marker is additional redundancy and diagnostics only.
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
    const val DETECTION_WINDOW_MS = 120
    const val MIN_DETECTION_RMS = 180.0
    const val MIN_DETECTION_DOMINANCE = 5.0

    enum class Component(val frequencyHz: Int) {
        FIRST(FIRST_FREQUENCY_HZ),
        SECOND(SECOND_FREQUENCY_HZ)
    }

    /**
     * Detects either independently usable Roger component in a rolling PCM window.
     * A 120 ms window fits inside both the 136 ms and 202 ms tones.
     */
    fun detectComponent(
        samples: ShortArray,
        sampleRate: Int,
        minRms: Double = MIN_DETECTION_RMS,
        minDominance: Double = MIN_DETECTION_DOMINANCE
    ): Component? {
        val windowSize = sampleRate * DETECTION_WINDOW_MS / 1_000
        if (sampleRate < 12_000 || samples.size < windowSize || windowSize <= 0) return null
        val window = samples.copyOfRange(samples.size - windowSize, samples.size)
        var total = 0.0
        for (sample in window) total += sample.toDouble() * sample
        val rms = sqrt(total / window.size)
        if (rms < minRms) return null
        val energies = Component.entries.map { component ->
            goertzel(window, sampleRate, component.frequencyHz)
        }
        val bestIndex = energies.indices.maxByOrNull { energies[it] } ?: return null
        val best = energies[bestIndex]
        val second = energies.indices.filter { it != bestIndex }.maxOf { energies[it] }
        if (best <= 0.0 || best / second.coerceAtLeast(1e-12) < minDominance) return null
        return Component.entries[bestIndex]
    }

    private fun goertzel(samples: ShortArray, sampleRate: Int, frequencyHz: Int): Double {
        val omega = 2.0 * PI * frequencyHz / sampleRate
        val coefficient = 2.0 * kotlin.math.cos(omega)
        var previous = 0.0
        var previous2 = 0.0
        for (sample in samples) {
            val current = sample.toDouble() + coefficient * previous - previous2
            previous2 = previous
            previous = current
        }
        return previous2 * previous2 + previous * previous -
            coefficient * previous * previous2
    }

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
