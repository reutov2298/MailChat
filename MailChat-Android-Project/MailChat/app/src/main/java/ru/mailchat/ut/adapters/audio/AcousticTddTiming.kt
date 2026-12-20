package ru.mailchat.ut.adapters.audio

/** Timing budget for the half-duplex acoustic turn protocol. */
internal object AcousticTddTiming {
    const val PEER_TURN_GUARD_MS = 600L
    const val POLL_INTERVAL_MS = 1_500L
    // A full ACK waveform is under one second; this budget includes RX restart and scheduling jitter.
    const val RESPONSE_TIMEOUT_MS = 4_000L
    const val GRANT_TIMEOUT_MS = 6_000L
}
