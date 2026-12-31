package ru.mailchat.ut.adapters.audio

import java.util.concurrent.ConcurrentHashMap

/** Process-local gate for application traffic: set only after local CHANNEL_VALIDATION completes. */
internal object AcousticV2SessionRegistry {
    data class ActiveSession(val peerNodeId: String, val sessionId: String)

    private val sessions = ConcurrentHashMap<String, ActiveSession>()
    private val nodeIdPattern = Regex("ed25519:[0-9a-f]{64}")
    private val sessionPattern = Regex("[0-9a-f]{32}")

    fun markConnected(localNodeId: String, peerNodeId: String, sessionId: String) {
        require(localNodeId.matches(nodeIdPattern) && peerNodeId.matches(nodeIdPattern))
        require(localNodeId != peerNodeId)
        require(sessionId.matches(sessionPattern))
        sessions[localNodeId] = ActiveSession(peerNodeId, sessionId)
    }

    fun activeSession(localNodeId: String, peerNodeId: String): ActiveSession? =
        sessions[localNodeId]?.takeIf { it.peerNodeId == peerNodeId }

    fun clear(localNodeId: String, peerNodeId: String? = null) {
        if (peerNodeId == null) {
            sessions.remove(localNodeId)
        } else {
            sessions.computeIfPresent(localNodeId) { _, active ->
                if (active.peerNodeId == peerNodeId) null else active
            }
        }
    }
}
