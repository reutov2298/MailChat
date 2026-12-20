package ru.mailchat.ut.adapters.audio

/**
 * Incremental PCM capture front-end for the DMT codec.
 *
 * AudioRecord chunks are arbitrary and may split an OFDM symbol. The decoder
 * therefore accumulates samples until it observes the modem's trailing quiet
 * guard, then runs one bounded frame decode. It never assumes read() boundaries
 * are frame boundaries and caps memory for noisy/unframed input.
 */
class DmtOfdmStreamDecoder(
    private val sampleRate: Int = DmtOfdmCodec.SAMPLE_RATE,
    private val energyThreshold: Double = 180.0,
    private val trailingQuietMs: Int = 70,
    private val maxBufferedMs: Int = 12_500
) {
    private var samples = ShortArray(16_384)
    private var size = 0
    private var signalSeen = false
    private var quietSamples = 0

    init {
        require(sampleRate == DmtOfdmCodec.SAMPLE_RATE)
        require(energyThreshold > 0.0 && trailingQuietMs in 30..500)
    }

    /** Returns a decoded payload only after a complete frame and quiet guard. */
    @Synchronized
    fun push(chunk: ShortArray, length: Int = chunk.size): ByteArray? {
        require(length in 0..chunk.size)
        if (length == 0) return null
        append(chunk, length)
        val rms = rms(chunk, length)
        if (rms >= energyThreshold) {
            signalSeen = true
            quietSamples = 0
        } else if (signalSeen) {
            quietSamples += length
        }

        val maxSamples = sampleRate * maxBufferedMs / 1_000
        if (size >= maxSamples) {
            reset()
            return null
        }
        if (!signalSeen || quietSamples < sampleRate * trailingQuietMs / 1_000) return null

        val frame = samples.copyOf(size)
        val decoded = DmtOfdmCodec.demodulate(frame)
        reset()
        return decoded
    }

    @Synchronized
    fun reset() {
        size = 0
        signalSeen = false
        quietSamples = 0
    }

    private fun append(chunk: ShortArray, length: Int) {
        val needed = size + length
        if (needed > samples.size) {
            var capacity = samples.size
            while (capacity < needed) capacity = (capacity * 2).coerceAtMost(sampleRate * maxBufferedMs / 1_000)
            if (capacity < needed) return
            samples = samples.copyOf(capacity)
        }
        chunk.copyInto(samples, size, 0, length)
        size += length
    }

    private fun rms(values: ShortArray, length: Int): Double {
        var energy = 0.0
        for (i in 0 until length) {
            val value = values[i].toDouble()
            energy += value * value
        }
        return kotlin.math.sqrt(energy / length)
    }
}
