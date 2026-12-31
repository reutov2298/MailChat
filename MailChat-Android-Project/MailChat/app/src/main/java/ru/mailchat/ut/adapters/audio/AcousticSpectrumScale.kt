package ru.mailchat.ut.adapters.audio

import kotlin.math.pow

/**
 * Converts the DMT monitor's negative dBFS bins into visible heat-map intensity.
 * The capture remains untouched: this is display-only dynamic-range compression.
 */
internal object AcousticSpectrumScale {
    const val FLOOR_DBFS = -105f
    const val CEILING_DBFS = -30f
    const val MONITOR_FIRST_BIN = 16
    const val MONITOR_BIN_STEP = 2
    const val MONITOR_BIN_COUNT = 32
    const val MONITOR_SAMPLE_RATE = DmtOfdmCodec.SAMPLE_RATE
    const val MONITOR_FFT_SIZE = DmtOfdmCodec.FFT_SIZE

    fun frequencyBin(index: Int): Int {
        require(index in 0 until MONITOR_BIN_COUNT)
        return MONITOR_FIRST_BIN + index * MONITOR_BIN_STEP
    }

    fun frequencyHz(index: Int): Double =
        frequencyBin(index).toDouble() * MONITOR_SAMPLE_RATE / MONITOR_FFT_SIZE

    fun frequencyAtPositionHz(position: Double): Double {
        require(position.isFinite() && position in 0.0..(MONITOR_BIN_COUNT - 1).toDouble())
        return (MONITOR_FIRST_BIN + position * MONITOR_BIN_STEP) *
            MONITOR_SAMPLE_RATE.toDouble() / MONITOR_FFT_SIZE
    }

    fun intensity(dbfs: Float): Float {
        if (!dbfs.isFinite()) return 0f
        val normalized = ((dbfs - FLOOR_DBFS) / (CEILING_DBFS - FLOOR_DBFS))
            .coerceIn(0f, 1f)
        return normalized.toDouble().pow(0.82).toFloat().coerceIn(0f, 1f)
    }
}
