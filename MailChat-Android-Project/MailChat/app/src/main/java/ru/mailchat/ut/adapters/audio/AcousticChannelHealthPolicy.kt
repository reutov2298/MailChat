package ru.mailchat.ut.adapters.audio

/** Shared quality gate for passive channel estimates and negotiated training. */
internal object AcousticChannelHealthPolicy {
    const val MIN_ACTIVE_SUBCARRIERS = 16
    const val MIN_SNR_DB = 6.0

    fun isUsable(
        activeSubcarriers: Int,
        totalSubcarriers: Int,
        estimatedSnrDb: Double,
        medianGain: Double
    ): Boolean =
        totalSubcarriers > 0 &&
            activeSubcarriers >= minOf(MIN_ACTIVE_SUBCARRIERS, totalSubcarriers) &&
            activeSubcarriers <= totalSubcarriers &&
            estimatedSnrDb.isFinite() && estimatedSnrDb >= MIN_SNR_DB &&
            medianGain.isFinite() && medianGain >= 0.0
}
