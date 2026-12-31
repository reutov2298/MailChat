package ru.mailchat.ut.adapters.audio

/**
 * Pure acceptance and retry rules for the final pre-authentication rendezvous
 * exchange. The session-bound ACK confirms delivery; it never grants TDD TX.
 */
internal object AcousticRendezvousConfirmPolicy {
    const val MAX_ATTEMPTS = AcousticRendezvousPolicy.MAX_ATTEMPTS
    const val ACK_TIMEOUT_MS = 4_000L

    fun shouldRetry(attemptIndex: Int, acknowledged: Boolean): Boolean {
        require(attemptIndex in 0 until MAX_ATTEMPTS)
        return !acknowledged && attemptIndex < MAX_ATTEMPTS - 1
    }

    fun acceptsAck(
        localNodeId: String,
        peerNodeId: String,
        sessionId: String,
        activePeerNodeId: String?,
        activeSessionId: String?,
        activeRole: AcousticRendezvousPolicy.Role?,
        activeState: AcousticProtocolV2StateMachine.State
    ): Boolean =
        isValidNodeId(localNodeId) &&
            isValidNodeId(peerNodeId) &&
            localNodeId != peerNodeId &&
            isValidSessionId(sessionId) &&
            activeRole == AcousticRendezvousPolicy.Role.INITIATOR &&
            activePeerNodeId == peerNodeId &&
            activeSessionId == sessionId &&
            activeState == AcousticProtocolV2StateMachine.State.RENDEZVOUS

    fun acceptsConfirm(
        localNodeId: String,
        peerNodeId: String,
        sessionId: String,
        activePeerNodeId: String?,
        activeSessionId: String?,
        activeRole: AcousticRendezvousPolicy.Role?,
        activeState: AcousticProtocolV2StateMachine.State
    ): Boolean =
        isValidNodeId(localNodeId) &&
            isValidNodeId(peerNodeId) &&
            localNodeId != peerNodeId &&
            isValidSessionId(sessionId) &&
            activeRole == AcousticRendezvousPolicy.Role.RESPONDER &&
            activePeerNodeId == peerNodeId &&
            activeSessionId == sessionId &&
            activeState in setOf(
                AcousticProtocolV2StateMachine.State.RENDEZVOUS,
                AcousticProtocolV2StateMachine.State.CHANNEL_SURVEY
            )

    private fun isValidNodeId(value: String): Boolean =
        value.matches(Regex("ed25519:[0-9a-f]{64}"))

    private fun isValidSessionId(value: String): Boolean =
        value.matches(Regex("[0-9a-f]{32}"))
}
