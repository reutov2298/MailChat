package ru.mailchat.ut.adapters.audio

/**
 * AudioTrack exposes playbackHeadPosition as a signed Int even though it is
 * an unsigned frame counter. Compare it unsigned so normal wraparound does
 * not make a completed playback appear to move backwards.
 */
internal object AudioPlaybackProgress {
    fun hasDrained(samplesWritten: Long, playbackHeadPosition: Int): Boolean {
        require(samplesWritten >= 0L)
        return Integer.toUnsignedLong(playbackHeadPosition) >= samplesWritten
    }
}
