package ru.mailchat.ut.adapters.audio

/** Live PCM/FFT snapshot consumed by the acoustic monitor UI. */
data class AcousticSignalSnapshot(
    val waveform: List<Float>,
    val spectrum: List<Float>,
    val levelDb: Float,
    val sampleRate: Int
)
