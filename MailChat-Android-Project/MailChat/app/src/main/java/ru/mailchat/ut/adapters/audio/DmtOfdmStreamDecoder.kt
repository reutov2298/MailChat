package ru.mailchat.ut.adapters.audio

/**
 * Incremental PCM capture front-end for the DMT codec.
 *
 * AudioRecord chunks are arbitrary and may split OFDM symbols. A 150 ms
 * pre-roll preserves the modem's 100 ms leading guard; after carrier activity
 * the decoder accumulates until the trailing quiet guard and then performs one
 * bounded frame decode. Long idle microphone sessions do not grow memory.
 */
class DmtOfdmStreamDecoder(
    private val sampleRate: Int = DmtOfdmCodec.SAMPLE_RATE,
    private val energyThreshold: Double = 180.0,
    private val trailingQuietMs: Int = 70,
    private val maxBufferedMs: Int = 12_500
) {
    private var samples = ShortArray(16_384)
    private var size = 0
    private val preRoll = ShortArray(sampleRate * PRE_ROLL_MS / 1_000)
    private var preRollCursor = 0
    private var preRollCount = 0
    private var signalSeen = false
    private var quietSamples = 0
    @Volatile var lastChannelEstimate: DmtOfdmCodec.ChannelEstimate? = null
        private set

    init {
        require(sampleRate == DmtOfdmCodec.SAMPLE_RATE)
        require(energyThreshold > 0.0 && trailingQuietMs in 30..500)
        require(maxBufferedMs in 1_000..30_000)
    }

    /** Returns a decoded payload only after a complete frame and quiet guard. */
    @Synchronized
    fun push(chunk: ShortArray, length: Int = chunk.size): ByteArray? {
        require(length in 0..chunk.size)
        if (length == 0) return null
        val level = rms(chunk, length)
        if (!signalSeen) {
            if (level < energyThreshold) {
                rememberQuiet(chunk, length)
                return null
            }
            signalSeen = true
            quietSamples = 0
            appendPreRoll()
            append(chunk, length)
            return null
        }

        append(chunk, length)
        if (level >= energyThreshold) quietSamples = 0 else quietSamples += length

        val maxSamples = sampleRate * maxBufferedMs / 1_000
        if (size >= maxSamples) {
            resetFrame()
            return null
        }
        if (quietSamples < sampleRate * trailingQuietMs / 1_000) return null

        val captured = samples.copyOf(size)
        lastChannelEstimate = DmtOfdmCodec.analyzeChannel(captured)
        val decoded = DmtOfdmCodec.demodulate(captured)
        resetFrame()
        return decoded
    }

    @Synchronized
    fun reset() {
        resetFrame()
        preRollCursor = 0
        preRollCount = 0
    }

    private fun resetFrame() {
        size = 0
        signalSeen = false
        quietSamples = 0
    }

    private fun rememberQuiet(chunk: ShortArray, length: Int) {
        for (i in 0 until length) {
            preRoll[preRollCursor] = chunk[i]
            preRollCursor = (preRollCursor + 1) % preRoll.size
            if (preRollCount < preRoll.size) preRollCount++
        }
    }

    private fun appendPreRoll() {
        val start = (preRollCursor - preRollCount + preRoll.size) % preRoll.size
        val first = minOf(preRollCount, preRoll.size - start)
        append(preRoll, start, first)
        if (first < preRollCount) append(preRoll, 0, preRollCount - first)
    }

    private fun append(chunk: ShortArray, length: Int) = append(chunk, 0, length)

    private fun append(chunk: ShortArray, offset: Int, length: Int) {
        val needed = size + length
        if (needed > samples.size) {
            var capacity = samples.size
            val maximum = sampleRate * maxBufferedMs / 1_000
            while (capacity < needed && capacity < maximum) capacity = (capacity * 2).coerceAtMost(maximum)
            if (capacity < needed) return
            samples = samples.copyOf(capacity)
        }
        chunk.copyInto(samples, size, offset, offset + length)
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

    companion object { private const val PRE_ROLL_MS = 150 }
}
