package ru.mailchat.ut.adapters.audio

/** Chooses one conservative session-only profile from both peers' saved preferences. */
object AcousticHandshakeProfileNegotiator {
    fun negotiate(
        local: AudioAdapterSettings,
        remoteAutomaticTuning: Boolean,
        remoteFrequencyHz: Int,
        remoteDotDurationMs: Int,
        remoteInterPulseGapUnits: Int,
        remoteInterByteGapUnits: Int,
        remoteEndOfFrameGapUnits: Int
    ): AudioAdapterSettings {
        val current = local.normalized()
        if (!current.automaticTuning || !remoteAutomaticTuning) {
            return current.copy(
                frequencyHz = remoteFrequencyHz,
                dotDurationMs = remoteDotDurationMs,
                interPulseGapUnits = remoteInterPulseGapUnits,
                interByteGapUnits = remoteInterByteGapUnits,
                endOfFrameGapUnits = remoteEndOfFrameGapUnits
            ).normalized()
        }
        val byteGap = maxOf(current.interByteGapUnits, remoteInterByteGapUnits)
        return current.copy(
            frequencyHz = remoteFrequencyHz,
            dotDurationMs = maxOf(current.dotDurationMs, remoteDotDurationMs),
            interPulseGapUnits = maxOf(current.interPulseGapUnits, remoteInterPulseGapUnits),
            interByteGapUnits = byteGap,
            endOfFrameGapUnits = maxOf(
                current.endOfFrameGapUnits,
                remoteEndOfFrameGapUnits,
                byteGap + 2
            )
        ).normalized()
    }
}
