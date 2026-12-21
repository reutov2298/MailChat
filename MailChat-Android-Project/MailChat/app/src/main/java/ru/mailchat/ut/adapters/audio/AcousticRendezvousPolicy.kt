package ru.mailchat.ut.adapters.audio

/**
 * Deterministic two-peer rendezvous for UT Acoustic v2.
 *
 * Roles are derived only from the stable Ed25519 Node IDs. Email addresses,
 * discovery arrival order, and wall-clock timing never affect role selection.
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

    /** In a crossed-request race, the lower Node ID keeps the initiator role. */
    fun shouldYieldToIncomingRequest(localNodeId: String, peerNodeId: String): Boolean {
        selectNodeIds(localNodeId, peerNodeId)
        return localNodeId > peerNodeId
    }

    /** In a crossed-request race, the lower Node ID keeps the initiator role. */
    fun shouldYieldToIncomingRequest(localNodeId: String, peerNodeId: String): Boolean {
        selectNodeIds(localNodeId, peerNodeId)
        return localNodeId > peerNodeId
    }

    private fun isValidNodeId(value: String): Boolean =
        value.matches(Regex("ed25519:[0-9a-f]{64}"))
}
