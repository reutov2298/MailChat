package ru.mailchat.app

/** Deterministic decision rules for the conditional second Gmail signaling message. */
internal object McP2PConditionalFallbackPolicy {
    fun shouldWaitForReverseProbe(
        candidateSignalAcknowledged: Boolean,
        directChannelAuthenticated: Boolean,
        punchWindowElapsed: Boolean
    ): Boolean = candidateSignalAcknowledged && !directChannelAuthenticated && !punchWindowElapsed

    fun shouldSendFallback(directChannelAuthenticated: Boolean): Boolean =
        !directChannelAuthenticated

    fun shouldIgnoreLateFallback(directChannelAuthenticated: Boolean): Boolean =
        directChannelAuthenticated
}
