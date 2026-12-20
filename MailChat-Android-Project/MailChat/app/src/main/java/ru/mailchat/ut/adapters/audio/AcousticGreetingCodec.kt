package ru.mailchat.ut.adapters.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Audible discovery carrier inspired by classic modem call-progress tones.
 * The melody is a real protocol preamble: its ordered notes identify the
 * initiating or answering side before the DMT beacon that follows it.
 */
object AcousticGreetingCodec {
    const val SAMPLE_RATE = 48_000

    enum class Role { INITIATOR, RESPONDER }

    private const val TONE_MS = 80
    private const val GAP_MS = 25
    private const val TAIL_MS = 150
    private const val AMPLITUDE = 0.24
    private const val FADE_MS = 8

    private val initiatorNotes = doubleArrayOf(783.99, 987.77, 1174.66, 1567.98)
    private val responderNotes = doubleArrayOf(587.33, 783.99, 987.77, 1174.66)

    fun waveform(role: Role, amplitude: Double = AMPLITUDE): ShortArray {
        require(amplitude in 0.03..0.5)
        val notes = if (role == Role.INITIATOR) initiatorNotes else responderNotes
        val toneSamples = SAMPLE_RATE * TONE_MS / 1_000
        val gapSamples = SAMPLE_RATE * GAP_MS / 1_000
        val tailSamples = SAMPLE_RATE * TAIL_MS / 1_000
        val output = ShortArray(notes.size * toneSamples + (notes.size - 1) * gapSamples + tailSamples)
        var offset = 0
        notes.forEachIndexed { noteIndex, frequency ->
            for (i in 0 until toneSamples) {
                val fade = minOf(
                    (i.toDouble() / (SAMPLE_RATE * FADE_MS / 1_000)).coerceIn(0.0, 1.0),
                    ((toneSamples - 1 - i).toDouble() / (SAMPLE_RATE * FADE_MS / 1_000)).coerceIn(0.0, 1.0)
                )
                val phase = 2.0 * PI * frequency * i / SAMPLE_RATE
                // A very quiet second harmonic softens the pure sine without
                // compromising narrow-band detection of the fundamental.
                val value = (sin(phase) + 0.035 * sin(phase * 2.0)) * amplitude * fade
                output[offset + i] = (value * Short.MAX_VALUE).toInt().toShort()
            }
            offset += toneSamples
            if (noteIndex != notes.lastIndex) offset += gapSamples
        }
        return output
    }
}

/**
 * Streaming note-sequence detector. It consumes arbitrary AudioRecord chunks,
 * requires a dominant narrow-band tone in every note window and rejects
 * ordinary broadband DMT symbols/noise.
 */
class AcousticGreetingDetector(
    private val sampleRate: Int = AcousticGreetingCodec.SAMPLE_RATE,
    private val toneMs: Int = 80,
    private val gapMs: Int = 25,
    private val startThreshold: Int = 250,
    private val minimumPurity: Double = 0.55
) {
    private val windowSamples = sampleRate * toneMs / 1_000
    private val gapSamples = sampleRate * gapMs / 1_000
    private val window = ShortArray(windowSamples)
    private var capturing = false
    private var position = 0
    private var gapRemaining = 0
    private var noteIndex = 0
    private var role: AcousticGreetingCodec.Role? = null

    init {
        require(sampleRate == AcousticGreetingCodec.SAMPLE_RATE)
        require(toneMs in 50..100 && gapMs in 10..60)
        require(startThreshold in 50..4_000 && minimumPurity in 0.2..0.95)
    }

    @Synchronized
    fun push(samples: ShortArray, length: Int = samples.size): AcousticGreetingCodec.Role? {
        require(length in 0..samples.size)
        for (index in 0 until length) {
            val sample = samples[index]
            if (!capturing) {
                if (abs(sample.toInt()) >= startThreshold) {
                    capturing = true
                    position = 0
                    noteIndex = 0
                    role = null
                    window[position++] = sample
                }
                continue
            }
            if (gapRemaining > 0) {
                gapRemaining--
                continue
            }
            window[position++] = sample
            if (position < window.size) continue

            if (noteIndex == 0) {
                val first = bestFirstNote()
                if (first == null) {
                    reset()
                    continue
                }
                role = first
            } else {
                val expected = notes(role!!)[noteIndex]
                if (tonePurity(expected) < minimumPurity) {
                    reset()
                    continue
                }
            }

            noteIndex++
            if (noteIndex == 4) {
                val detected = role
                reset()
                return detected
            }
            position = 0
            gapRemaining = gapSamples
        }
        return null
    }

    @Synchronized
    fun reset() {
        capturing = false
        position = 0
        gapRemaining = 0
        noteIndex = 0
        role = null
    }

    private fun bestFirstNote(): AcousticGreetingCodec.Role? {
        val initiator = tonePurity(783.99)
        val responder = tonePurity(587.33)
        return when {
            maxOf(initiator, responder) < minimumPurity -> null
            initiator >= responder -> AcousticGreetingCodec.Role.INITIATOR
            else -> AcousticGreetingCodec.Role.RESPONDER
        }
    }

    private fun notes(value: AcousticGreetingCodec.Role): DoubleArray = when (value) {
        AcousticGreetingCodec.Role.INITIATOR -> doubleArrayOf(783.99, 987.77, 1174.66, 1567.98)
        AcousticGreetingCodec.Role.RESPONDER -> doubleArrayOf(587.33, 783.99, 987.77, 1174.66)
    }

    private fun tonePurity(frequency: Double): Double {
        val omega = 2.0 * PI * frequency / sampleRate
        val coefficient = 2.0 * cos(omega)
        var q1 = 0.0
        var q2 = 0.0
        var energy = 0.0
        for (i in window.indices) {
            val taper = 0.5 - 0.5 * cos(2.0 * PI * i / (window.size - 1))
            val value = window[i].toDouble() * taper
            energy += value * value
            val q0 = coefficient * q1 - q2 + value
            q2 = q1
            q1 = q0
        }
        if (energy <= 1.0) return 0.0
        val power = q1 * q1 + q2 * q2 - coefficient * q1 * q2
        return (2.0 * power / (window.size * energy)).coerceIn(0.0, 1.0)
    }
}
