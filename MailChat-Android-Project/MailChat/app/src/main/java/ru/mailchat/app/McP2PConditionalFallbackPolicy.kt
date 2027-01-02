package ru.mailchat.app

import java.util.concurrent.ConcurrentHashMap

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

/** Session-scoped one-shot gate shared by callbacks that may race. */
internal class McP2PFallbackSessionGate {
    private val claimedSessions = ConcurrentHashMap.newKeySet<String>()

    fun claim(sessionId: String): Boolean =
        sessionId.isNotBlank() && claimedSessions.add(sessionId)
}
