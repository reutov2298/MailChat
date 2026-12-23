package ru.mailchat.ut.adapters.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Narrow-band, half-duplex control tones. These are physical turn hints only;
 * authenticated UT/TDD frames remain authoritative for session and send grants.
 */
internal enum class AcousticControlTone(val frequencyHz: Int) {
    END(4_100),
    ACK(4_350),
    READY(4_600),
    NACK(4_850)
}

internal object AcousticControlToneCodec {
    const val DURATION_MS = 150
    const val RX_GUARD_MS = 500
    const val MIN_RMS = 180.0
    const val MIN_DOMINANCE = 5.0

    fun generate(
        tone: AcousticControlTone,
        sampleRate: Int,
        amplitude: Double = 0.65
    ): ShortArray {
        require(sampleRate >= 12_000) { "Sample rate must support 4.85 kHz control tones" }
        require(amplitude.isFinite() && amplitude in 0.0..1.0)
        val count = sampleRate * DURATION_MS / 1_000
        val fade = (sampleRate * 5 / 1_000).coerceAtLeast(1)
        return ShortArray(count) { index ->
            val edge = minOf(1.0, index.toDouble() / fade, (count - 1 - index).toDouble() / fade)
                .coerceAtLeast(0.0)
            (sin(2.0 * PI * tone.frequencyHz * index / sampleRate) *
                amplitude * edge * Short.MAX_VALUE).toInt().toShort()
        }
    }

    /**
     * Classifies one complete candidate window using Goertzel energy at the
     * four assigned frequencies. Returns null for silence, noise or ambiguity.
     */
    fun detect(
        samples: ShortArray,
        sampleRate: Int,
        minRms: Double = MIN_RMS,
        minDominance: Double = MIN_DOMINANCE
    ): AcousticControlTone? {
        if (sampleRate < 12_000 || samples.size < sampleRate * DURATION_MS / 1_000) return null
        val window = samples.takeLast(sampleRate * DURATION_MS / 1_000)
        var total = 0.0
        for (sample in window) total += sample.toDouble() * sample
        val rms = sqrt(total / window.size)
        if (rms < minRms) return null
        val energies = AcousticControlTone.entries.map { tone ->
            goertzel(window, sampleRate, tone.frequencyHz)
        }
        val bestIndex = energies.indices.maxByOrNull { energies[it] } ?: return null
        val best = energies[bestIndex]
        val second = energies.indices.filter { it != bestIndex }.maxOf { energies[it] }
        if (best <= 0.0 || best / second.coerceAtLeast(1e-12) < minDominance) return null
        return AcousticControlTone.entries[bestIndex]
    }

    private fun goertzel(samples: List<Short>, sampleRate: Int, frequencyHz: Int): Double {
        val omega = 2.0 * PI * frequencyHz / sampleRate
        val coefficient = 2.0 * cos(omega)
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
}
