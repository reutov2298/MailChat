package ru.mailchat.ut.adapters.audio

/**
 * A decoded DMT payload is complete only after at least one physical
 * end-of-turn frequency is detected: END (4100 Hz), Roger first (1123 Hz),
 * or Roger second (865 Hz). The digital Roger packet is supplemental only.
 */
internal object AcousticTurnBoundaryPolicy {
    fun hasCompletionSignal(
        packetAtMs: Long,
        endToneAtMs: Long,
        rogerAudioAtMs: Long
    ): Boolean {
        if (packetAtMs <= 0L) return true
        return endToneAtMs >= packetAtMs || rogerAudioAtMs >= packetAtMs
    }

    fun latestCompletionSignalAt(
        packetAtMs: Long,
        endToneAtMs: Long,
        rogerAudioAtMs: Long
    ): Long {
        val end = endToneAtMs.takeIf { it >= packetAtMs } ?: 0L
        val roger = rogerAudioAtMs.takeIf { it >= packetAtMs } ?: 0L
        return maxOf(end, roger)
    }

    fun guardRemainingMs(
        packetAtMs: Long,
        endToneAtMs: Long,
        rogerAudioAtMs: Long,
        nowMs: Long,
        guardMs: Long
    ): Long {
        val signalAt = latestCompletionSignalAt(packetAtMs, endToneAtMs, rogerAudioAtMs)
        if (signalAt <= 0L) return Long.MAX_VALUE
        return (guardMs - (nowMs - signalAt)).coerceAtLeast(0L)
    }
}
