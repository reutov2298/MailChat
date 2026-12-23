package ru.mailchat.ut.adapters.audio

/**
 * Bounds AudioTrack output buffering and provides a time-based completion
 * fallback for devices whose streaming playback-head counter does not advance.
 */
internal object AcousticAudioPlaybackPolicy {
    const val PLAYBACK_HEAD_STALL_GRACE_MS = 500L
    const val PLAYBACK_HEAD_TIMEOUT_GRACE_MS = 3_000L
    private const val CONTROL_TONE_TIMEOUT_MARGIN_MS = 500L

    fun outputBufferBytes(minBufferBytes: Int, sampleCount: Int, maxBufferBytes: Int): Int {
        require(minBufferBytes > 0) { "Minimum AudioTrack buffer must be positive" }
        require(sampleCount > 0) { "PCM sample count must be positive" }
        require(maxBufferBytes > 0) { "Maximum AudioTrack buffer must be positive" }
        val pcmBytes = sampleCount.toLong() * Short.SIZE_BYTES
        return maxOf(minBufferBytes, minOf(maxBufferBytes.toLong(), pcmBytes).toInt())
    }

    fun isPlaybackComplete(
        playbackHeadFrames: Int,
        expectedFrames: Int,
        elapsedMs: Long,
        expectedDurationMs: Long,
        playbackIsActive: Boolean
    ): Boolean {
        require(expectedFrames > 0)
        require(expectedDurationMs >= 0)
        return playbackHeadFrames >= expectedFrames ||
            (playbackIsActive && elapsedMs >= expectedDurationMs + PLAYBACK_HEAD_STALL_GRACE_MS)
    }

    fun controlToneTimeoutMs(durationMs: Int, trailingQuietGuardMs: Long): Long {
        require(durationMs > 0)
        require(trailingQuietGuardMs >= 0)
        return durationMs.toLong() + PLAYBACK_HEAD_TIMEOUT_GRACE_MS +
            trailingQuietGuardMs + CONTROL_TONE_TIMEOUT_MARGIN_MS
    }
}
