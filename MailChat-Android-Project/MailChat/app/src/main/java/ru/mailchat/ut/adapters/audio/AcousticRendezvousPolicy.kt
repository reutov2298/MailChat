package ru.mailchat.ut.adapters.audio

/**
 * Deterministic tie-break policy for crossed UT Acoustic v2 rendezvous requests.
 *
 * The first phone to hear a callsign initiates. The higher Node ID briefly
 * defers its first request so a simultaneous lower-ID initiator can be heard.
 * If requests still cross, the lower Node ID keeps the initiator role.
 */
internal object AcousticRendezvousPolicy {
    enum class Role { INITIATOR, RESPONDER }

    data class Selection(
        val localNodeId: String,
        val peerNodeId: String,
        val localRole: Role
    )

    fun select(localPublicKeyBase64: String, peerPublicKeyBase64: String): Selection =
        selectNodeIds(
            AcousticCallsignCodec.nodeId(localPublicKeyBase64),
            AcousticCallsignCodec.nodeId(peerPublicKeyBase64)
        )

    fun selectNodeIds(localNodeId: String, peerNodeId: String): Selection {
        require(isValidNodeId(localNodeId)) { "Invalid local Ed25519 Node ID" }
        require(isValidNodeId(peerNodeId)) { "Invalid peer Ed25519 Node ID" }
        require(localNodeId != peerNodeId) { "Both devices advertise the same Ed25519 identity" }
        return Selection(
            localNodeId = localNodeId,
            peerNodeId = peerNodeId,
            localRole = if (localNodeId < peerNodeId) Role.INITIATOR else Role.RESPONDER
        )
    }

    /**
     * The higher Node ID gives the lower Node ID a short opportunity to send
     * the deterministic winning request before starting its own attempt.
     */
    fun initialRequestArbitrationDelayMs(localNodeId: String, peerNodeId: String): Long {
        selectNodeIds(localNodeId, peerNodeId)
        return if (localNodeId > peerNodeId) SIMULTANEOUS_REQUEST_ARBITRATION_DELAY_MS else 0L
    }

    /** In a crossed-request race, the lower Node ID keeps the initiator role. */
    fun shouldYieldToIncomingRequest(localNodeId: String, peerNodeId: String): Boolean {
        selectNodeIds(localNodeId, peerNodeId)
        return localNodeId > peerNodeId
    }

    private fun isValidNodeId(value: String): Boolean =
        value.matches(Regex("ed25519:[0-9a-f]{64}"))

    const val SIMULTANEOUS_REQUEST_ARBITRATION_DELAY_MS = 650L

    // Acoustic frames are multi-second half-duplex transmissions. Each REQUEST
    // must be followed by a receive window long enough for ACCEPT + Roger Beep.
    const val MAX_ATTEMPTS = 3
    const val RETRY_DELAY_MS = 350L
    const val ACCEPT_RESPONSE_TIMEOUT_MS = 8_000L
    // Includes a complete ACCEPT turn, the subsequent CONFIRM turn and guards.
    const val RESPONDER_TIMEOUT_MS = 15_000L
}
