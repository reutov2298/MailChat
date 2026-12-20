package ru.mailchat.ut.adapters.audio

/**
 * ADSL-inspired session controller for the acoustic UT link.
 *
 * The PHY performs a known OFDM training preamble on every decoded frame;
 * this manager records the resulting channel quality and coordinates the
 * higher-level discovery/handshake/showtime/keepalive/retrain lifecycle.
 */
class AcousticConnectionManager(
    private val clock: () -> Long = System::currentTimeMillis
) {
    enum class State {
        DISCONNECTED,
        SCANNING,
        DISCOVERED,
        HANDSHAKE,
        TRAINING,
        SHOWTIME,
        KEEPALIVE,
        RETRAINING,
        RECONNECTING
    }

    data class Snapshot(
        val state: State,
        val peerNodeId: String?,
        val changedAtMs: Long,
        val lastActivityAtMs: Long,
        val lastKeepaliveAtMs: Long,
        val activeSubcarriers: Int,
        val totalSubcarriers: Int,
        val estimatedSnrDb: Double,
        val medianGain: Double,
        val reconnectAttempts: Int
    )

    @Volatile
    private var handshakeConfirmed = false

    @Volatile
    private var current = Snapshot(
        state = State.DISCONNECTED,
        peerNodeId = null,
        changedAtMs = clock(),
        lastActivityAtMs = 0L,
        lastKeepaliveAtMs = 0L,
        activeSubcarriers = 0,
        totalSubcarriers = 0,
        estimatedSnrDb = Double.NaN,
        medianGain = 0.0,
        reconnectAttempts = 0
    )

    @Synchronized
    fun startDiscovery(): Snapshot {
        handshakeConfirmed = false
        return update(State.SCANNING, peerNodeId = null)
    }

    @Synchronized
    fun peerDiscovered(peerNodeId: String): Snapshot {
        require(peerNodeId.isNotBlank())
        if (current.state !in setOf(State.SCANNING, State.DISCOVERED)) {
            // A delayed/repeated broadcast beacon must never roll an active
            // handshake, training session or SHOWTIME back to DISCOVERED.
            if (current.peerNodeId == null || current.peerNodeId == peerNodeId) {
                current = current.copy(
                    peerNodeId = peerNodeId,
                    lastActivityAtMs = clock()
                )
            }
            return current
        }
        return update(State.DISCOVERED, peerNodeId = peerNodeId, activity = true)
    }

    @Synchronized
    fun beginHandshake(peerNodeId: String): Snapshot {
        require(peerNodeId.isNotBlank())
        handshakeConfirmed = false
        return update(State.HANDSHAKE, peerNodeId = peerNodeId, activity = true)
    }

    @Synchronized
    fun beginTraining(peerNodeId: String): Snapshot {
        require(peerNodeId.isNotBlank())
        handshakeConfirmed = false
        return update(State.TRAINING, peerNodeId = peerNodeId, activity = true)
    }

    @Synchronized
    fun onTrainingEstimate(
        peerNodeId: String?,
        activeSubcarriers: Int,
        totalSubcarriers: Int,
        estimatedSnrDb: Double,
        medianGain: Double
    ): Snapshot {
        require(activeSubcarriers >= 0 && totalSubcarriers >= activeSubcarriers)
        val peer = peerNodeId ?: current.peerNodeId
        val weak = totalSubcarriers <= 0 ||
            activeSubcarriers < minOf(MIN_ACTIVE_SUBCARRIERS, totalSubcarriers) ||
            !estimatedSnrDb.isFinite() || estimatedSnrDb < MIN_SHOWTIME_SNR_DB
        val next = when {
            weak && current.state in setOf(State.TRAINING, State.SHOWTIME, State.KEEPALIVE, State.RETRAINING) -> State.RETRAINING
            handshakeConfirmed && !weak -> State.SHOWTIME
            current.state == State.DISCONNECTED -> State.SCANNING
            else -> current.state
        }
        current = current.copy(
            state = next,
            peerNodeId = peer,
            changedAtMs = if (next != current.state) clock() else current.changedAtMs,
            lastActivityAtMs = clock(),
            activeSubcarriers = activeSubcarriers,
            totalSubcarriers = totalSubcarriers,
            estimatedSnrDb = estimatedSnrDb,
            medianGain = medianGain
        )
        return current
    }

    @Synchronized
    fun enterShowtime(peerNodeId: String): Snapshot {
        require(peerNodeId.isNotBlank())
        handshakeConfirmed = true
        val ready = trainingIsUsable(current)
        return update(
            if (ready) State.SHOWTIME else State.TRAINING,
            peerNodeId = peerNodeId,
            activity = true
        )
    }

    @Synchronized
    fun keepaliveSent(): Snapshot = update(
        if (handshakeConfirmed && trainingIsUsable(current)) State.KEEPALIVE else current.state,
        activity = true,
        keepalive = true
    )

    @Synchronized
    fun keepaliveReceived(): Snapshot = update(
        if (handshakeConfirmed && trainingIsUsable(current)) State.KEEPALIVE else current.state,
        activity = true,
        keepalive = true
    )

    @Synchronized
    fun keepaliveAcknowledged(): Snapshot = update(
        if (handshakeConfirmed && trainingIsUsable(current)) State.SHOWTIME else current.state,
        activity = true,
        keepalive = true
    )

    @Synchronized
    fun beginRetraining(): Snapshot {
        handshakeConfirmed = false
        return update(State.RETRAINING, activity = true)
    }

    @Synchronized
    fun connectionLost(): Snapshot {
        handshakeConfirmed = false
        current = current.copy(
            state = State.RECONNECTING,
            changedAtMs = clock(),
            reconnectAttempts = current.reconnectAttempts + 1
        )
        return current
    }

    @Synchronized
    fun stop(): Snapshot {
        handshakeConfirmed = false
        current = current.copy(
            state = State.DISCONNECTED,
            peerNodeId = null,
            changedAtMs = clock(),
            lastActivityAtMs = 0L,
            lastKeepaliveAtMs = 0L
        )
        return current
    }

    fun snapshot(): Snapshot = current

    private fun trainingIsUsable(snapshot: Snapshot): Boolean =
        snapshot.totalSubcarriers > 0 &&
            snapshot.activeSubcarriers >= minOf(MIN_ACTIVE_SUBCARRIERS, snapshot.totalSubcarriers) &&
            snapshot.estimatedSnrDb.isFinite() &&
            snapshot.estimatedSnrDb >= MIN_SHOWTIME_SNR_DB

    private fun update(
        state: State,
        peerNodeId: String? = current.peerNodeId,
        activity: Boolean = false,
        keepalive: Boolean = false
    ): Snapshot {
        val now = clock()
        current = current.copy(
            state = state,
            peerNodeId = peerNodeId,
            changedAtMs = if (state != current.state) now else current.changedAtMs,
            lastActivityAtMs = if (activity) now else current.lastActivityAtMs,
            lastKeepaliveAtMs = if (keepalive) now else current.lastKeepaliveAtMs,
            reconnectAttempts = if (state == State.SHOWTIME) 0 else current.reconnectAttempts
        )
        return current
    }

    companion object {
        const val MIN_SHOWTIME_SNR_DB = 6.0
        const val MIN_ACTIVE_SUBCARRIERS = 16
    }
}
