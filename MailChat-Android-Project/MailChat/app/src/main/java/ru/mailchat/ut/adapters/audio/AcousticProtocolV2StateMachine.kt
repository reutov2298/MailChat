package ru.mailchat.ut.adapters.audio

/**
 * Explicit state machine for the two-peer UT Acoustic v2 connection lifecycle.
 *
 * It is deliberately transport-I/O agnostic: the adapter drives transitions
 * only after it has validated the corresponding frame or PHY measurement.
 */
internal class AcousticProtocolV2StateMachine(
    private val clock: () -> Long = System::currentTimeMillis
) {
    enum class State {
        DISCONNECTED,
        DISCOVERY,
        RENDEZVOUS,
        CHANNEL_SURVEY,
        CHANNEL_TRAINING,
        IDENTIFICATION,
        KEY_ESTABLISHMENT,
        CHANNEL_VALIDATION,
        CONNECTED,
        RETRAINING,
        RECOVERY
    }

    enum class Direction { LOCAL_TO_PEER, PEER_TO_LOCAL }

    data class TrainingResult(
        val activeSubcarriers: Int,
        val totalSubcarriers: Int,
        val snrDb: Double,
        val medianGain: Double,
        val subcarrierGains: List<Double> = emptyList()
    ) {
        fun isUsable(): Boolean =
            totalSubcarriers > 0 &&
                activeSubcarriers in MIN_ACTIVE_SUBCARRIERS..totalSubcarriers &&
                snrDb.isFinite() && snrDb >= MIN_SNR_DB &&
                medianGain.isFinite() && medianGain >= 0.0 &&
                subcarrierGains.size == totalSubcarriers &&
                subcarrierGains.all { it.isFinite() && it >= 0.0 }
    }

    data class Snapshot(
        val state: State,
        val peerNodeId: String?,
        val role: AcousticRendezvousPolicy.Role?,
        val sessionId: String?,
        val changedAtMs: Long,
        val localToPeerTraining: TrainingResult?,
        val peerToLocalTraining: TrainingResult?,
        val identityVerified: Boolean,
        val keysEstablished: Boolean
    )

    @Volatile
    private var current = Snapshot(
        state = State.DISCONNECTED,
        peerNodeId = null,
        role = null,
        sessionId = null,
        changedAtMs = clock(),
        localToPeerTraining = null,
        peerToLocalTraining = null,
        identityVerified = false,
        keysEstablished = false
    )

    @Synchronized
    fun startDiscovery(): Snapshot {
        require(current.state in setOf(State.DISCONNECTED, State.RECOVERY, State.DISCOVERY))
        return transition(
            state = State.DISCOVERY,
            peerNodeId = null,
            role = null,
            sessionId = null,
            localToPeerTraining = null,
            peerToLocalTraining = null,
            identityVerified = false,
            keysEstablished = false
        )
    }

    @Synchronized
    fun onCallsignDetected(peerNodeId: String): Snapshot {
        require(current.state == State.DISCOVERY || current.state == State.RENDEZVOUS)
        require(peerNodeId.matches(Regex("ed25519:[0-9a-f]{64}")))
        val existing = current.peerNodeId
        require(existing == null || existing == peerNodeId) { "A different peer is already selected" }
        return transition(State.RENDEZVOUS, peerNodeId = peerNodeId)
    }

    @Synchronized
    fun selectRoles(
        localNodeId: String,
        peerNodeId: String,
        sessionId: String,
        preferredRole: AcousticRendezvousPolicy.Role? = null
    ): Snapshot {
        require(current.state == State.RENDEZVOUS)
        require(current.peerNodeId == peerNodeId) { "Rendezvous peer does not match discovered callsign" }
        require(sessionId.isNotBlank() && sessionId.length <= 128)
        val selection = AcousticRendezvousPolicy.selectNodeIds(localNodeId, peerNodeId)
        return transition(
            State.RENDEZVOUS,
            peerNodeId = peerNodeId,
            role = preferredRole ?: selection.localRole,
            sessionId = sessionId,
            localToPeerTraining = null,
            peerToLocalTraining = null,
            identityVerified = false,
            keysEstablished = false
        )
    }

    /** Rendezvous opens the mandatory pre-training channel survey stage. */
    @Synchronized
    fun rendezvousCompleted(peerNodeId: String, sessionId: String): Snapshot {
        require(current.state == State.RENDEZVOUS)
        require(current.peerNodeId == peerNodeId && current.sessionId == sessionId)
        require(current.role != null)
        return transition(State.CHANNEL_SURVEY)
    }

    /** Training is allowed only after both peers have completed the survey for this session. */
    @Synchronized
    fun channelSurveyCompleted(peerNodeId: String, sessionId: String): Snapshot {
        require(current.state == State.CHANNEL_SURVEY)
        require(current.peerNodeId == peerNodeId && current.sessionId == sessionId)
        require(current.role != null)
        return transition(State.CHANNEL_TRAINING)
    }

    @Synchronized
    fun recordTraining(direction: Direction, result: TrainingResult): Snapshot {
        require(current.state == State.CHANNEL_TRAINING || current.state == State.RETRAINING)
        val valid = result.isUsable()
        val outbound = if (direction == Direction.LOCAL_TO_PEER) result else current.localToPeerTraining
        val inbound = if (direction == Direction.PEER_TO_LOCAL) result else current.peerToLocalTraining
        if (!valid) {
            return transition(
                State.RETRAINING,
                localToPeerTraining = if (direction == Direction.LOCAL_TO_PEER) null else outbound,
                peerToLocalTraining = if (direction == Direction.PEER_TO_LOCAL) null else inbound
            )
        }
        val bothReady = outbound?.isUsable() == true && inbound?.isUsable() == true
        val next = when {
            bothReady && current.identityVerified -> State.CONNECTED
            bothReady -> State.IDENTIFICATION
            else -> current.state
        }
        return transition(
            next,
            localToPeerTraining = outbound,
            peerToLocalTraining = inbound
        )
    }

    @Synchronized
    fun identityVerified(peerNodeId: String, sessionId: String): Snapshot {
        require(current.state == State.IDENTIFICATION)
        require(current.peerNodeId == peerNodeId && current.sessionId == sessionId)
        require(trainingIsReady())
        return transition(State.KEY_ESTABLISHMENT, identityVerified = true)
    }

    @Synchronized
    fun keysEstablished(peerNodeId: String, sessionId: String): Snapshot {
        require(current.state == State.KEY_ESTABLISHMENT)
        require(current.peerNodeId == peerNodeId && current.sessionId == sessionId)
        require(current.identityVerified)
        return transition(State.CHANNEL_VALIDATION, keysEstablished = true)
    }

    @Synchronized
    fun channelValidated(peerNodeId: String, sessionId: String): Snapshot {
        require(current.state == State.CHANNEL_VALIDATION)
        require(current.peerNodeId == peerNodeId && current.sessionId == sessionId)
        require(current.keysEstablished && trainingIsReady())
        return transition(State.CONNECTED)
    }

    @Synchronized
    fun channelDegraded(): Snapshot {
        require(current.state in setOf(State.CONNECTED, State.RETRAINING))
        return transition(
            State.RETRAINING,
            localToPeerTraining = null,
            peerToLocalTraining = null
        )
    }

    @Synchronized
    fun disconnect(): Snapshot = transition(
        State.DISCONNECTED,
        peerNodeId = null,
        role = null,
        sessionId = null,
        localToPeerTraining = null,
        peerToLocalTraining = null,
        identityVerified = false,
        keysEstablished = false
    )

    @Synchronized
    fun connectionLost(): Snapshot {
        require(current.state != State.DISCONNECTED)
        return transition(
            State.RECOVERY,
            peerNodeId = null,
            role = null,
            sessionId = null,
            localToPeerTraining = null,
            peerToLocalTraining = null,
            identityVerified = false,
            keysEstablished = false
        )
    }

    @Synchronized
    fun snapshot(): Snapshot = current

    private fun trainingIsReady(): Boolean =
        current.localToPeerTraining?.isUsable() == true &&
            current.peerToLocalTraining?.isUsable() == true

    private fun transition(
        state: State,
        peerNodeId: String? = current.peerNodeId,
        role: AcousticRendezvousPolicy.Role? = current.role,
        sessionId: String? = current.sessionId,
        localToPeerTraining: TrainingResult? = current.localToPeerTraining,
        peerToLocalTraining: TrainingResult? = current.peerToLocalTraining,
        identityVerified: Boolean = current.identityVerified,
        keysEstablished: Boolean = current.keysEstablished
    ): Snapshot {
        current = Snapshot(
            state = state,
            peerNodeId = peerNodeId,
            role = role,
            sessionId = sessionId,
            changedAtMs = if (state != current.state) clock() else current.changedAtMs,
            localToPeerTraining = localToPeerTraining,
            peerToLocalTraining = peerToLocalTraining,
            identityVerified = identityVerified,
            keysEstablished = keysEstablished
        )
        return current
    }

    companion object {
        const val MIN_ACTIVE_SUBCARRIERS = 16
        const val MIN_SNR_DB = 6.0
    }
}
