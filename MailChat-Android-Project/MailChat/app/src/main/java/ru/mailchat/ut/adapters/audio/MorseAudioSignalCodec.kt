package ru.mailchat.ut.adapters.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Pure PCM signal generation and single-carrier detection for deterministic tests. */
internal object MorseAudioSignalCodec {
    fun toneSamples(
        frequencyHz: Int,
        durationMs: Int,
        volumePercent: Int,
        sampleRate: Int = 48_000
    ): ShortArray {
        require(frequencyHz in 1 until sampleRate / 2)
        require(durationMs > 0)
        require(volumePercent in 1..100)
        val count = (sampleRate * durationMs / 1000).coerceAtLeast(1)
        val amplitude = 0.58 * (volumePercent / 100.0)
        val fadeSamples = minOf(96, count / 4).coerceAtLeast(1)
        return ShortArray(count) { index ->
            val fade = minOf(
                1.0,
                index.toDouble() / fadeSamples,
                (count - 1 - index).toDouble() / fadeSamples
            ).coerceAtLeast(0.0)
            (sin(2.0 * PI * frequencyHz * index / sampleRate) *
                amplitude * fade * Short.MAX_VALUE).toInt().toShort()
        }
    }

    fun detectCarrier(
        samples: ShortArray,
        count: Int,
        frequencyHz: Int,
        threshold: Int,
        sampleRate: Int = 48_000
    ): Boolean {
        if (count <= 0 || count > samples.size || frequencyHz !in 1 until sampleRate / 2) return false
        var sumSquares = 0.0
        var q0: Double
        var q1 = 0.0
        var q2 = 0.0
        val omega = 2.0 * PI * frequencyHz / sampleRate
        val coefficient = 2.0 * cos(omega)
        for (index in 0 until count) {
            val sample = samples[index].toDouble()
            sumSquares += sample * sample
            q0 = sample + coefficient * q1 - q2
            q2 = q1
            q1 = q0
        }
        val rms = sqrt(sumSquares / count)
        if (rms < threshold * 120.0) return false
        val power = q1 * q1 + q2 * q2 - coefficient * q1 * q2
        val normalizedMagnitude = sqrt(power.coerceAtLeast(0.0)) / (count * rms)
        return normalizedMagnitude > 0.12
    }
}
