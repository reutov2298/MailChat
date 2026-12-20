package ru.mailchat.ut.adapters.audio

import kotlin.math.pow

/**
 * Converts the DMT monitor's negative dBFS bins into visible heat-map intensity.
 * The capture remains untouched: this is display-only dynamic-range compression.
 */
internal object AcousticSpectrumScale {
    const val FLOOR_DBFS = -105f
    const val CEILING_DBFS = -30f

    fun intensity(dbfs: Float): Float {
        if (!dbfs.isFinite()) return 0f
        val normalized = ((dbfs - FLOOR_DBFS) / (CEILING_DBFS - FLOOR_DBFS))
            .coerceIn(0f, 1f)
        return normalized.toDouble().pow(0.82).toFloat().coerceIn(0f, 1f)
    }
}
