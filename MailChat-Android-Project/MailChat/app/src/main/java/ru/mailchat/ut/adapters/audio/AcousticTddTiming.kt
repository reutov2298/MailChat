package ru.mailchat.ut.adapters.audio

/** Timing budget for the half-duplex acoustic turn protocol. */
internal object AcousticTddTiming {
    const val PEER_TURN_GUARD_MS = 1_500L
    const val ROGER_MARKER_COPIES = 2
    const val ROGER_MARKER_INTER_COPY_GAP_MS = 180L
    const val POLL_INTERVAL_MS = 250L
    // Budget the complete slowest authenticated identity response: 1.5s peer guard +
    // up to 1.77s DMT frame + 150ms END + 338ms Roger + two 330ms markers
    // separated by 180ms + 500ms RX guard + scheduling margin. The old 4s
    // timeout expired mid-frame and injected NACK into the peer's transmission.
    const val RESPONSE_TIMEOUT_MS = 7_000L
    const val GRANT_TIMEOUT_MS = 6_000L
}
