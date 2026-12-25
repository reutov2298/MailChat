package ru.mailchat.ut.adapters.audio

import android.Manifest
import android.content.Context
import android.os.Process
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.TimeoutCancellationException
import ru.mailchat.ut.api.AdapterAcknowledgementLevel
import ru.mailchat.ut.api.AdapterAvailability
import ru.mailchat.ut.api.AdapterContext
import ru.mailchat.ut.api.AdapterDescriptor
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.AdapterEvent
import ru.mailchat.ut.api.AdapterSendResult
import ru.mailchat.ut.api.AdapterStatus
import ru.mailchat.ut.api.DeliveryPolicy
import ru.mailchat.ut.api.OutboundTransfer
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.TransferPriority
import ru.mailchat.ut.api.DiscoveryRequest
import ru.mailchat.ut.api.DiscoveryResult
import ru.mailchat.ut.api.TransportCapabilities
import ru.mailchat.ut.api.TransportError
import ru.mailchat.ut.api.TransportErrorCode
import ru.mailchat.ut.api.TransportFamily
import ru.mailchat.ut.api.UtFrame
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Half-duplex DMT/OFDM audio transport. UT frames remain opaque; only the
 * physical-layer envelope, FEC and CRC are handled here. The MC payload
 * encryption/authentication remains above this adapter.
 */
class DmtOfdmAudioAdapter(
    private val localNodeId: String,
    private val settingsProvider: () -> AudioAdapterSettings,
    private val discoveryBeaconProvider: (() -> ByteArray)? = null,
    private val localIdentityProvider: (() -> AcousticLocalIdentity)? = null,
    private val audioIo: AcousticAudioIo = AndroidAcousticAudioIo,
    private val stopAfterSurveyHandoffForTest: Boolean = false
) : ru.mailchat.ut.api.UtTransportAdapter {
    override val descriptor = AdapterDescriptor(
        adapterId = ADAPTER_ID,
        adapterVersion = 1,
        family = TransportFamily.ACOUSTIC,
        capabilities = TransportCapabilities(
            canSend = true,
            canReceive = true,
            supportsDiscovery = true,
            supportsPersistentSession = true,
            requiresInternet = false,
            requiresAccount = false,
            maxFrameBytes = MAX_FRAME_BYTES,
            maxTransferBytes = MAX_TRANSFER_BYTES,
            requiredPermissions = listOf(Manifest.permission.RECORD_AUDIO),
            acknowledgementLevel = AdapterAcknowledgementLevel.PEER_UT_RECEIVED
        )
    )

    private val events = MutableSharedFlow<AdapterEvent>(extraBufferCapacity = 128)
    private val snapshots = MutableSharedFlow<AcousticSignalSnapshot>(extraBufferCapacity = 1)
    private val transmitMutex = Mutex()
    // Serializes the complete half-duplex turn; transmitMutex protects only physical audio switching.
    private val tddTurnMutex = Mutex()
    private val tddGrant = Channel<Long>(Channel.CONFLATED)
    private val tddResponseCompleted = Channel<Unit>(Channel.CONFLATED)
    // Admission is reserved before taking tddTurnMutex so a mandatory POLL response
    // cannot be overtaken by a new user send.
    private val tddAdmissionGate = AcousticTddAdmissionGate()
    @Volatile private var tddPeerNodeId: String? = null
    @Volatile private var lastReceivedTddPollSequence = 0L
    @Volatile private var lastPeerPacketReceivedAtMs = 0L
    @Volatile private var lastPeerRogerBeepReceivedAtMs = 0L // optional digital marker diagnostics only
    @Volatile private var lastPeerRogerAudioDetectedAtMs = 0L
    @Volatile private var lastPeerEndToneReceivedAtMs = 0L
    @Volatile private var lastPeerPacketRequiresRogerBeep = false
    @Volatile private var tddPollJob: Job? = null
    @Volatile private var tddResponseBoundaryJob: Job? = null
    @Volatile private var tddResponseBoundarySequence: Long? = null
    private val tddPollTracker = AcousticTddPollTracker()
    private val lifecycleMutex = Mutex()
    private var appContext: Context? = null
    private var scope: CoroutineScope? = null
    private var receiverJob: Job? = null
    private var packetDispatcher: AcousticPacketDispatchQueue<ReceivedAudioPacket>? = null
    private var discoveryJob: Job? = null
    private val discoveredPeers = ConcurrentHashMap<String, Long>()
    private val protocolV2 = AcousticProtocolV2StateMachine()
    private val rendezvousControlMutex = Mutex()
    @Volatile private var rendezvousAttemptJob: Job? = null
    @Volatile private var rendezvousExpiryJob: Job? = null
    @Volatile private var rendezvousAcceptResponses = 0
    @Volatile private var rendezvousAcceptSessionId: String? = null
    @Volatile private var rendezvousAcceptSignal: CompletableDeferred<Unit>? = null
    @Volatile private var rendezvousConfirmAckSessionId: String? = null
    @Volatile private var rendezvousConfirmAckSignal: CompletableDeferred<Unit>? = null
    // Inbound identity handling must not block the packet-dispatch worker while it waits for peer Roger.
    private val identityInboundMutex = Mutex()
    private val identityControlMutex = Mutex()
    @Volatile private var identityExchangeJob: Job? = null
    @Volatile private var identityStageTimeoutJob: Job? = null
    @Volatile private var identitySessionDeadlineJob: Job? = null
    private val identityStageWatchdogPolicy = AcousticIdentityStageWatchdogPolicy()
    @Volatile private var identityContext: IdentityExchangeContext? = null
    @Volatile private var identityInitiatorNonce: String? = null
    @Volatile private var identityKeyAckReceived = false
    @Volatile private var identityConfirmAckReceived = false
    @Volatile private var identityChannelAckReceived = false
    @Volatile private var identityChannelFinalAckReceived = false
    @Volatile private var identityReadyAckReceived = false
    @Volatile private var identityFinalAckSent = false
    @Volatile private var identityProgressRank = 0
    @Volatile private var activeDmtProfile = DmtOfdmCodec.DEFAULT_PROFILE
    @Volatile private var candidateDmtProfile: DmtOfdmCodec.SubcarrierProfile? = null
    @Volatile private var trainingExchangeJob: Job? = null
    @Volatile private var trainingInboundFrames: Channel<TrainingInboundFrame>? = null
    @Volatile private var trainingTimeoutJob: Job? = null
    @Volatile private var retrainingRequestJob: Job? = null
    @Volatile private var retrainingRequestAccepted = false
    @Volatile private var activeRetrainingRequestProof: String? = null
    @Volatile private var pendingPeerRetrainingRequestProof: String? = null
    @Volatile private var lastCompletedPeerRetrainingRequestProof: String? = null
    @Volatile private var trainingProbe1Metrics: AcousticTrainingCodec.Metrics? = null
    @Volatile private var trainingProbe2Metrics: AcousticTrainingCodec.Metrics? = null
    @Volatile private var channelTrainingFinalized = false
    private val autoGainController = AcousticAutoGainController()
    @Volatile private var lastReceiveLevelDbfs: Double? = null
    @Volatile private var recording: AcousticAudioInput? = null
    @Volatile private var activeTrack: AcousticAudioOutput? = null
    @Volatile private var activeSendJob: Job? = null
    @Volatile private var activeFrameId: String? = null
    @Volatile private var monitoringEnabled = false
    @Volatile private var monitorSnapshotCount = 0L
    @Volatile private var receiverStopping = false
    @Volatile private var receiverRequested = false
    @Volatile private var receiverStartupInProgress = false
    @Volatile private var receiverRecoveryScheduled = false

    // UT-owned keepalive lifecycle. MainActivity is not involved in protocol liveness.
    @Volatile private var keepaliveSubmitter: (suspend (OutboundTransfer) -> TransferId)? = null
    @Volatile private var keepaliveSupervisorJob: Job? = null
    private val keepaliveStateLock = Any()
    private var keepaliveSessionId: String? = null
    private var keepalivePeerNodeId: String? = null
    private var keepalivePeerEmail: String? = null
    private var keepalivePeerPublicKey: String? = null
    private var keepaliveSequence = 0L
    private val keepaliveOutstandingTransfers = mutableMapOf<Long, String>()
    private val keepaliveAckedRequestTransferIds = mutableSetOf<String>()
    private var keepaliveLastAckAtMs = 0L
    private var keepaliveLastInboundSequence = 0L
    private var keepaliveLastInboundTransferId: String? = null

    private data class ReceivedAudioPacket(
        val bytes: ByteArray,
        val channelEstimate: DmtOfdmCodec.ChannelEstimate?,
        val frameStartedAtMs: Long
    )

    private data class ChannelSurveyInbound(
        val message: AcousticChannelSurveyCodec.Message,
        val decodedFirstBin: Int?,
        val estimate: DmtOfdmCodec.ChannelEstimate?,
        val frameRmsDbfs: Double?,
        val receiveGain: Double
    )

    private val channelSurveyInbound = Channel<ChannelSurveyInbound>(Channel.BUFFERED)
    @Volatile private var channelSurveyActive = false
    private val channelSurveyStartLock = Any()
    @Volatile private var channelSurveyStatus = "idle"
    @Volatile private var channelSurveyCurrentTestId = ""
    @Volatile private var channelSurveyLocalToken = ""
    @Volatile private var channelSurveyPeerToken = ""
    @Volatile private var channelSurveyPeerDoneWindows = -1
    @Volatile private var channelSurveyJob: Job? = null

    private data class IdentityExchangeContext(
        val peerEmail: String,
        val peerEd25519PublicKey: String,
        val peerX25519PublicKey: String,
        val initiatorNonce: String,
        val responderNonce: String,
        val transcript: ByteArray,
        val sessionKey: ByteArray
    )

    private data class TrainingInboundFrame(
        val message: AcousticTrainingCodec.Message,
        val channelEstimate: DmtOfdmCodec.ChannelEstimate?
    )

    init {
        require(localNodeId.matches(Regex("ed25519:[0-9a-f]{64}"))) {
            "Acoustic v2 requires the local Ed25519 Node ID"
        }
    }

    override fun acceptedRecipientNodeIds(): Set<String> = setOf(localNodeId)

    fun signalSnapshots(): Flow<AcousticSignalSnapshot> = snapshots

    /** Starts the mandatory pre-training survey for the already-rendezvoused peer/session. */
    private suspend fun startChannelSurvey(
        peerNodeId: String,
        sessionId: String,
        role: AcousticRendezvousPolicy.Role?
    ) {
        val current = protocolV2.snapshot()
        if (current.state != AcousticProtocolV2StateMachine.State.CHANNEL_SURVEY ||
            current.peerNodeId != peerNodeId || current.sessionId != sessionId
        ) return
        when {
            !settingsProvider().enabled -> {
                failChannelSurvey(peerNodeId, sessionId, "adapter_disabled")
                return
            }
            !hasRecordPermission() -> {
                failChannelSurvey(peerNodeId, sessionId, "record_permission_missing")
                return
            }
            !receiverRequested -> {
                failChannelSurvey(peerNodeId, sessionId, "receiver_not_requested")
                return
            }
        }
        val activeScope = scope ?: run {
            failChannelSurvey(peerNodeId, sessionId, "adapter_scope_unavailable")
            return
        }
        val activeRole = role ?: run {
            failChannelSurvey(peerNodeId, sessionId, "rendezvous_role_missing")
            return
        }
        val startAcquired = synchronized(channelSurveyStartLock) {
            if (channelSurveyActive) false else {
                channelSurveyActive = true
                true
            }
        }
        if (!startAcquired) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_duplicate_start_ignored", mapOf(
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId
            )))
            return
        }
        while (channelSurveyInbound.tryReceive().isSuccess) { }
        val token = Random.nextBytes(ByteArray(AcousticChannelSurveyCodec.TOKEN_LENGTH / 2))
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        channelSurveyLocalToken = token
        channelSurveyPeerToken = ""
        channelSurveyPeerDoneWindows = -1
        channelSurveyCurrentTestId = ""
        channelSurveyStatus = "waiting_peer"
        channelSurveyJob = activeScope.launch {
            try {
                // Preserve UT19 exclusive ownership: drain any beacon/ordinary TX
                // before the first survey frame is allowed onto the half-duplex channel.
                val discoveryToStop = discoveryJob
                discoveryJob = null
                discoveryToStop?.cancelAndJoin()
                tddTurnMutex.withLock { }
                // RENDEZVOUS CONFIRM TX resumes AudioRecord asynchronously. Wait only
                // after discovery/TX ownership has drained, so the short TX→RX handoff
                // is not misclassified as a permanently unavailable microphone.
                if (!awaitReceiverReadyForChannelSurvey(peerNodeId, sessionId)) {
                    throw IllegalStateException("receiver_not_ready_after_tx_drain")
                }
                events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_receiver_ready", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId,
                    "stage" to "after_tx_drain",
                    "recordingState" to (recording?.isRecording?.toString() ?: "none"),
                    "receiverJobActive" to (receiverJob?.isActive == true).toString()
                )))
                // CONNECT_CONFIRM_ACK may be decoded before its sender has finished
                // the physical turn. END (4100 Hz) or either Roger frequency
                // (1123/865 Hz) is sufficient; the digital marker is optional.
                events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_peer_turn_boundary_wait_started", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId,
                    "state" to protocolV2.snapshot().state.name
                )))
                awaitPeerTurnBoundary()
                events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_peer_turn_boundary_completed", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId,
                    "state" to protocolV2.snapshot().state.name
                )))
                events.emit(AdapterEvent.Diagnostic("acoustic_beacon_stopped", mapOf(
                    "reason" to "automatic_channel_survey_started",
                    "state" to protocolV2.snapshot().state.name,
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId
                )))
                events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_started", mapOf(
                    "localToken" to token,
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId,
                    "role" to activeRole.name,
                    "sampleRate" to SAMPLE_RATE.toString(),
                    "firstBins" to AcousticChannelSurveyCodec.FIRST_BINS.joinToString(","),
                    "cryptography" to "none",
                    "trigger" to "rendezvous_completed"
                )))
                if (stopAfterSurveyHandoffForTest) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_test_gate_stopped", mapOf(
                        "peerNodeId" to peerNodeId,
                        "sessionId" to sessionId
                    )))
                    return@launch
                }
                runChannelSurvey(token, peerNodeId, sessionId, activeRole)
            } catch (cancelled: CancellationException) {
                channelSurveyStatus = "cancelled"
                throw cancelled
            } catch (error: Exception) {
                channelSurveyStatus = "failed: " + (error.message ?: error.javaClass.simpleName)
                events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_failed", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId,
                    "reason" to error.javaClass.simpleName,
                    "message" to (error.message ?: "")
                )))
            } finally {
                val finalStatus = channelSurveyStatus
                if (finalStatus == "completed") {
                    // Channel-survey frames use their own READY/START/PROBE/DONE
                    // exchange and deliberately bypass the ordinary packet/Roger
                    // marker path. Do not carry a pre-survey packet boundary into
                    // the first training PROBE: it may otherwise wait forever for
                    // a Roger marker that belongs to a frame before the survey.
                    resetPeerTurnBoundaryAfterChannelSurvey(peerNodeId, sessionId)
                }
                synchronized(channelSurveyStartLock) { channelSurveyActive = false }
                channelSurveyJob = null
                channelSurveyCurrentTestId = ""
                channelSurveyLocalToken = ""
                channelSurveyPeerToken = ""
                channelSurveyPeerDoneWindows = -1
                val state = protocolV2.snapshot()
                if (finalStatus == "completed" &&
                    state.state == AcousticProtocolV2StateMachine.State.CHANNEL_SURVEY &&
                    state.peerNodeId == peerNodeId && state.sessionId == sessionId
                ) {
                    val next = protocolV2.channelSurveyCompleted(peerNodeId, sessionId)
                    events.emit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
                        "state" to next.state.name,
                        "peerNodeId" to peerNodeId,
                        "sessionId" to sessionId,
                        "reason" to "channel_survey_completed"
                    )))
                    startChannelTraining(peerNodeId, sessionId, next.role)
                } else if (finalStatus.startsWith("failed:")) {
                    failChannelSurvey(peerNodeId, sessionId, finalStatus.removePrefix("failed:").trim())
                } else if (settingsProvider().enabled &&
                    protocolV2.snapshot().state == AcousticProtocolV2StateMachine.State.DISCOVERY
                ) {
                    scope?.let(::startDiscoveryLoop)
                }
            }
        }
    }

    fun isChannelSurveyActive(): Boolean = channelSurveyActive
    fun channelSurveyStatus(): String = channelSurveyStatus

    suspend fun stopChannelSurvey(reason: String = "user_cancelled") {
        val localToken = channelSurveyLocalToken
        val peerToken = channelSurveyPeerToken
        if (channelSurveyActive && localToken.isNotBlank()) {
            runCatching {
                transmitSurveyMessage(
                    AcousticChannelSurveyCodec.Message(
                        AcousticChannelSurveyCodec.Type.CANCEL,
                        localToken,
                        peerToken.ifBlank { "000000000000" }
                    ),
                    DmtOfdmCodec.DEFAULT_FIRST_BIN
                )
            }
        }
        synchronized(channelSurveyStartLock) { channelSurveyActive = false }
        channelSurveyStatus = "cancelled"
        val job = channelSurveyJob
        channelSurveyJob = null
        job?.cancelAndJoin()
        events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_stopped", mapOf("reason" to reason)))
    }

    private suspend fun runChannelSurvey(
        localToken: String,
        peerNodeId: String,
        sessionId: String,
        role: AcousticRendezvousPolicy.Role
    ) {
        var peerToken: String? = null
        var testId = ""
        try {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_waiting_peer", mapOf(
                "localToken" to localToken,
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId,
                "rendezvousRole" to role.name
            )))
            // Reuse the role already agreed by rendezvous. Only the INITIATOR
            // sends READY; the RESPONDER listens and replies READY_ACK. This
            // prevents simultaneous READY bursts on the half-duplex channel.
            val coordinator = role == AcousticRendezvousPolicy.Role.INITIATOR
            val rendezvousDeadline = System.currentTimeMillis() + 45_000L
            if (coordinator) {
                while (channelSurveyActive && peerToken == null &&
                    System.currentTimeMillis() < rendezvousDeadline
                ) {
                    transmitSurveyMessage(
                        AcousticChannelSurveyCodec.Message(
                            AcousticChannelSurveyCodec.Type.READY, localToken, "000000000000"
                        ),
                        DmtOfdmCodec.DEFAULT_FIRST_BIN
                    )
                    val inbound = withTimeoutOrNull(CHANNEL_SURVEY_READY_RESPONSE_TIMEOUT_MS) {
                        channelSurveyInbound.receive()
                    }
                    if (inbound != null) {
                        val message = inbound.message
                        if (message.type == AcousticChannelSurveyCodec.Type.CANCEL &&
                            message.recipientToken == "000000000000"
                        ) throw IllegalStateException("Тест отменён вторым телефоном")
                        if (message.type == AcousticChannelSurveyCodec.Type.READY_ACK &&
                            message.recipientToken == localToken &&
                            message.senderToken != localToken
                        ) {
                            peerToken = message.senderToken
                        }
                    }
                }
            } else {
                while (channelSurveyActive && peerToken == null &&
                    System.currentTimeMillis() < rendezvousDeadline
                ) {
                    val inbound = withTimeoutOrNull(CHANNEL_SURVEY_READY_RESPONSE_TIMEOUT_MS) {
                        channelSurveyInbound.receive()
                    } ?: continue
                    val message = inbound.message
                    if (message.type == AcousticChannelSurveyCodec.Type.CANCEL &&
                        message.recipientToken == "000000000000"
                    ) throw IllegalStateException("Тест отменён вторым телефоном")
                    if (message.type == AcousticChannelSurveyCodec.Type.READY &&
                        message.senderToken != localToken &&
                        message.recipientToken == "000000000000"
                    ) {
                        peerToken = message.senderToken
                        transmitSurveyMessage(
                            AcousticChannelSurveyCodec.Message(
                                AcousticChannelSurveyCodec.Type.READY_ACK, localToken, message.senderToken
                            ),
                            DmtOfdmCodec.DEFAULT_FIRST_BIN
                        )
                    }
                }
            }
            val remoteToken = peerToken
            if (!channelSurveyActive) return
            if (remoteToken == null) {
                throw IllegalStateException("Второй телефон не подтвердил READY за 45 секунд")
            }
            channelSurveyPeerToken = remoteToken
            testId = listOf(localToken, remoteToken).sorted().joinToString("-")
            channelSurveyCurrentTestId = testId
            channelSurveyStatus = if (coordinator) "coordinator_measuring" else "responder_measuring"
            events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_peer_ready", mapOf(
                "testId" to testId,
                "role" to if (coordinator) "coordinator" else "responder",
                "rendezvousRole" to role.name,
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId,
                "peerToken" to remoteToken
            )))
            if (coordinator) {
                var started = false
                repeat(4) {
                    if (started || !channelSurveyActive) return@repeat
                    transmitSurveyMessage(
                        AcousticChannelSurveyCodec.Message(
                            AcousticChannelSurveyCodec.Type.START, localToken, remoteToken
                        ),
                        DmtOfdmCodec.DEFAULT_FIRST_BIN
                    )
                    val ack = awaitSurveyMessage(testId, CHANNEL_SURVEY_READY_RESPONSE_TIMEOUT_MS) {
                        it.type == AcousticChannelSurveyCodec.Type.START_ACK
                    }
                    started = ack != null
                }
                if (!started) throw IllegalStateException("START не подтверждён вторым телефоном")
                events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_phase_started", mapOf(
                    "testId" to testId, "direction" to "coordinator_to_responder"
                )))
                val forwardAcked = sendSurveyProbes(testId, localToken, remoteToken, "responder_to_coordinator")
                transmitSurveyMessage(
                    AcousticChannelSurveyCodec.Message(
                        AcousticChannelSurveyCodec.Type.SWITCH_DIRECTION, localToken, remoteToken
                    ), DmtOfdmCodec.DEFAULT_FIRST_BIN
                )
                events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_phase_started", mapOf(
                    "testId" to testId, "direction" to "responder_to_coordinator"
                )))
                val reverseReceived = receiveSurveyProbesUntil(
                    testId = testId,
                    localToken = localToken,
                    remoteToken = remoteToken,
                    direction = "responder_to_coordinator",
                    terminalType = AcousticChannelSurveyCodec.Type.DONE,
                    timeoutMs = 45_000L
                )
                val complete = forwardAcked.size == AcousticChannelSurveyCodec.FIRST_BINS.size &&
                    reverseReceived.size == AcousticChannelSurveyCodec.FIRST_BINS.size &&
                    channelSurveyPeerDoneWindows == AcousticChannelSurveyCodec.FIRST_BINS.size
                if (complete) {
                    transmitSurveyMessage(
                        AcousticChannelSurveyCodec.Message(
                            AcousticChannelSurveyCodec.Type.DONE_ACK, localToken, remoteToken, 1
                        ), DmtOfdmCodec.DEFAULT_FIRST_BIN
                    )
                } else {
                    transmitSurveyMessage(
                        AcousticChannelSurveyCodec.Message(
                            AcousticChannelSurveyCodec.Type.CANCEL, localToken, remoteToken
                        ), DmtOfdmCodec.DEFAULT_FIRST_BIN
                    )
                    throw IllegalStateException(
                        "Неполный тест: подтверждено окон ${forwardAcked.size}/5 и принято окон ${reverseReceived.size}/5"
                    )
                }
            } else {
                var startReceived = false
                val startDeadline = System.currentTimeMillis() + 30_000L
                while (channelSurveyActive && !startReceived &&
                    System.currentTimeMillis() < startDeadline
                ) {
                    val inbound = withTimeoutOrNull(CHANNEL_SURVEY_READY_RESPONSE_TIMEOUT_MS) {
                        channelSurveyInbound.receive()
                    } ?: continue
                    val message = inbound.message
                    if (message.type == AcousticChannelSurveyCodec.Type.CANCEL &&
                        message.recipientToken == localToken
                    ) throw IllegalStateException("Тест отменён координатором")
                    if (message.type == AcousticChannelSurveyCodec.Type.READY &&
                        message.senderToken == remoteToken &&
                        message.recipientToken == "000000000000"
                    ) {
                        // Coordinator retries READY if READY_ACK was lost.
                        // Re-ACK duplicates while waiting for START.
                        transmitSurveyMessage(
                            AcousticChannelSurveyCodec.Message(
                                AcousticChannelSurveyCodec.Type.READY_ACK, localToken, remoteToken
                            ), DmtOfdmCodec.DEFAULT_FIRST_BIN
                        )
                    } else if (message.type == AcousticChannelSurveyCodec.Type.START &&
                        message.senderToken == remoteToken &&
                        message.recipientToken == localToken
                    ) {
                        startReceived = true
                    }
                }
                if (!startReceived) throw IllegalStateException("Не получен START от второго телефона")
                transmitSurveyMessage(
                    AcousticChannelSurveyCodec.Message(
                        AcousticChannelSurveyCodec.Type.START_ACK, localToken, remoteToken
                    ), DmtOfdmCodec.DEFAULT_FIRST_BIN
                )
                val forwardReceived = receiveSurveyProbesUntil(
                    testId = testId,
                    localToken = localToken,
                    remoteToken = remoteToken,
                    direction = "coordinator_to_responder",
                    terminalType = AcousticChannelSurveyCodec.Type.SWITCH_DIRECTION,
                    timeoutMs = 45_000L
                )
                val reverseAcked = sendSurveyProbes(testId, localToken, remoteToken, "coordinator_to_responder")
                var finalStatus: AcousticChannelSurveyCodec.Message? = null
                repeat(3) {
                    if (finalStatus != null || !channelSurveyActive) return@repeat
                    transmitSurveyMessage(
                        AcousticChannelSurveyCodec.Message(
                            AcousticChannelSurveyCodec.Type.DONE, localToken, remoteToken, reverseAcked.size
                        ), DmtOfdmCodec.DEFAULT_FIRST_BIN
                    )
                    finalStatus = awaitSurveyMessage(testId, 3_000L) {
                        it.type == AcousticChannelSurveyCodec.Type.DONE_ACK ||
                            it.type == AcousticChannelSurveyCodec.Type.CANCEL
                    }?.message
                }
                val complete = forwardReceived.size == AcousticChannelSurveyCodec.FIRST_BINS.size &&
                    reverseAcked.size == AcousticChannelSurveyCodec.FIRST_BINS.size &&
                    finalStatus?.type == AcousticChannelSurveyCodec.Type.DONE_ACK &&
                    finalStatus?.windowIndex == 1
                if (!complete) {
                    throw IllegalStateException(
                        "Неполный тест: принято окон ${forwardReceived.size}/5, подтверждено окон ${reverseAcked.size}/5; финальное подтверждение отсутствует"
                    )
                }
            }
            channelSurveyStatus = "completed"
            events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_completed", mapOf(
                "testId" to testId,
                "role" to if (coordinator) "coordinator" else "responder",
                "windows" to AcousticChannelSurveyCodec.FIRST_BINS.size.toString()
            )))
        } catch (cancelled: CancellationException) {
            channelSurveyStatus = "cancelled"
            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_cancelled", mapOf(
                "testId" to testId, "reason" to (cancelled.message ?: "cancelled")
            )))
            throw cancelled
        } catch (error: Exception) {
            channelSurveyStatus = "failed: " + (error.message ?: error.javaClass.simpleName)
            events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_failed", mapOf(
                "testId" to testId,
                "reason" to error.javaClass.simpleName,
                "message" to (error.message ?: "")
            )))
        }
    }

    private suspend fun sendSurveyProbes(
        testId: String,
        localToken: String,
        remoteToken: String,
        receivedAckDirection: String
    ): Set<Int> {
        val acknowledged = linkedSetOf<Int>()
        AcousticChannelSurveyCodec.FIRST_BINS.forEachIndexed { index, firstBin ->
            if (!channelSurveyActive) return@forEachIndexed
            var ack: ChannelSurveyInbound? = null
            repeat(3) { attempt ->
                if (ack != null || !channelSurveyActive) return@repeat
                if (attempt > 0) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_retry", mapOf(
                        "testId" to testId, "window" to index.toString(),
                        "firstBin" to firstBin.toString(), "attempt" to (attempt + 1).toString()
                    )))
                }
                transmitSurveyMessage(
                    AcousticChannelSurveyCodec.Message(
                        AcousticChannelSurveyCodec.Type.PROBE, localToken, remoteToken, index, firstBin
                    ), firstBin
                )
                ack = awaitSurveyMessage(testId, 2_500L) {
                    it.type == AcousticChannelSurveyCodec.Type.PROBE_ACK &&
                        it.windowIndex == index && it.firstBin == firstBin &&
                        it.senderToken == remoteToken && it.recipientToken == localToken
                }
            }
            if (ack == null) {
                logChannelSurveyWindowFailure(
                    testId, receivedAckDirection, index, firstBin, "probe_ack_timeout_after_3_attempts"
                )
            } else {
                acknowledged += index
                logChannelSurveyMeasurement(testId, receivedAckDirection, ack!!)
            }
        }
        return acknowledged
    }

    private suspend fun receiveSurveyProbesUntil(
        testId: String,
        localToken: String,
        remoteToken: String,
        direction: String,
        terminalType: AcousticChannelSurveyCodec.Type,
        timeoutMs: Long
    ): Set<Int> {
        val receivedWindows = mutableSetOf<Int>()
        val deadline = System.currentTimeMillis() + timeoutMs
        var terminalReceived = false
        while (channelSurveyActive && !terminalReceived && System.currentTimeMillis() < deadline) {
            val inbound = withTimeoutOrNull(6_000L) { channelSurveyInbound.receive() } ?: continue
            val message = inbound.message
            if (message.testId != testId ||
                message.senderToken != remoteToken || message.recipientToken != localToken
            ) continue
            when (message.type) {
                AcousticChannelSurveyCodec.Type.START -> {
                    if (terminalType == AcousticChannelSurveyCodec.Type.SWITCH_DIRECTION) {
                        transmitSurveyMessage(
                            AcousticChannelSurveyCodec.Message(
                                AcousticChannelSurveyCodec.Type.START_ACK, localToken, remoteToken
                            ),
                            DmtOfdmCodec.DEFAULT_FIRST_BIN
                        )
                    }
                }
                AcousticChannelSurveyCodec.Type.PROBE -> {
                    val index = message.windowIndex
                    if (index in AcousticChannelSurveyCodec.FIRST_BINS.indices &&
                        message.firstBin == AcousticChannelSurveyCodec.FIRST_BINS[index]
                    ) {
                        if (receivedWindows.add(index)) {
                            logChannelSurveyMeasurement(testId, direction, inbound)
                        } else {
                            events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_duplicate_probe", mapOf(
                                "testId" to testId, "direction" to direction,
                                "window" to index.toString(), "firstBin" to message.firstBin.toString()
                            )))
                        }
                        // Re-ACK duplicates: the previous ACK may have been lost.
                        transmitSurveyMessage(
                            AcousticChannelSurveyCodec.Message(
                                AcousticChannelSurveyCodec.Type.PROBE_ACK,
                                localToken,
                                remoteToken,
                                index,
                                AcousticChannelSurveyCodec.FIRST_BINS[index]
                            ),
                            AcousticChannelSurveyCodec.FIRST_BINS[index]
                        )
                    }
                }
                terminalType -> {
                    if (terminalType == AcousticChannelSurveyCodec.Type.DONE) {
                        channelSurveyPeerDoneWindows = message.windowIndex
                    }
                    terminalReceived = true
                }
                AcousticChannelSurveyCodec.Type.CANCEL ->
                    throw IllegalStateException("Тест отменён вторым телефоном")
                else -> Unit
            }
        }
        AcousticChannelSurveyCodec.FIRST_BINS.forEachIndexed { index, firstBin ->
            if (index !in receivedWindows) {
                logChannelSurveyWindowFailure(testId, direction, index, firstBin, "probe_not_received")
            }
        }
        if (!terminalReceived && channelSurveyActive) {
            throw IllegalStateException("Не получен завершающий кадр ${terminalType.name}")
        }
        return receivedWindows
    }

    private suspend fun logChannelSurveyWindowFailure(
        testId: String,
        direction: String,
        index: Int,
        firstBin: Int,
        reason: String
    ) {
        events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_window_failed", mapOf(
            "testId" to testId,
            "direction" to direction,
            "window" to index.toString(),
            "firstBin" to firstBin.toString(),
            "firstFrequencyHz" to DmtOfdmCodec.frequencyHzForSubcarrier(0, firstBin).toString(),
            "lastFrequencyHz" to DmtOfdmCodec.frequencyHzForSubcarrier(31, firstBin).toString(),
            "reason" to reason
        )))
    }

    private suspend fun awaitSurveyMessage(
        testId: String,
        timeoutMs: Long,
        predicate: (AcousticChannelSurveyCodec.Message) -> Boolean
    ): ChannelSurveyInbound? = withTimeoutOrNull(timeoutMs) {
        while (channelSurveyActive) {
            val inbound = channelSurveyInbound.receive()
            if (inbound.message.testId != testId) continue
            if (inbound.message.type == AcousticChannelSurveyCodec.Type.CANCEL) {
                throw IllegalStateException("Тест отменён вторым телефоном")
            }
            if (predicate(inbound.message)) return@withTimeoutOrNull inbound
        }
        null
    }

    private suspend fun logChannelSurveyMeasurement(
        testId: String,
        direction: String,
        inbound: ChannelSurveyInbound
    ) {
        val message = inbound.message
        val estimate = inbound.estimate
        val firstHz = DmtOfdmCodec.frequencyHzForSubcarrier(0, message.firstBin)
        val lastHz = DmtOfdmCodec.frequencyHzForSubcarrier(DmtOfdmCodec.SUBCARRIER_COUNT - 1, message.firstBin)
        events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_measurement", mapOf(
            "testId" to testId,
            "direction" to direction,
            "window" to message.windowIndex.toString(),
            "firstBin" to message.firstBin.toString(),
            "firstFrequencyHz" to "%.1f".format(java.util.Locale.US, firstHz),
            "lastFrequencyHz" to "%.1f".format(java.util.Locale.US, lastHz),
            "decodedFirstBin" to (inbound.decodedFirstBin?.toString() ?: "unknown"),
            "activeSubcarriers" to (estimate?.activeSubcarriers?.toString() ?: "unknown"),
            "totalSubcarriers" to (estimate?.totalSubcarriers?.toString() ?: DmtOfdmCodec.SUBCARRIER_COUNT.toString()),
            "estimatedSnrDb" to (estimate?.estimatedSnrDb?.let { "%.2f".format(java.util.Locale.US, it) } ?: "unknown"),
            "medianGain" to (estimate?.medianGain?.let { "%.6f".format(java.util.Locale.US, it) } ?: "unknown"),
            "subcarrierGains" to (estimate?.gains?.joinToString(",") { "%.6f".format(java.util.Locale.US, it) } ?: "unknown"),
            "frameRmsDbfs" to (inbound.frameRmsDbfs?.let { "%.2f".format(java.util.Locale.US, it) } ?: "unknown"),
            "receiveGain" to "%.5f".format(java.util.Locale.US, inbound.receiveGain)
        )))
    }

    private suspend fun transmitSurveyMessage(
        message: AcousticChannelSurveyCodec.Message,
        firstBin: Int
    ) {
        val sendJob = currentCoroutineContext()[Job]
        tddTurnMutex.withLock {
            transmitMutex.withLock {
                activeSendJob = sendJob
                activeFrameId = "CHANNEL-SURVEY-${message.type.name}-${message.windowIndex}"
                val frameId = activeFrameId ?: "CHANNEL-SURVEY"
                val resumeReceiver = pauseReceiverForTransmission()
                try {
                    val settings = settingsProvider().normalized()
                    val autoGain = if (settings.automaticTuning) autoGainController.transmitGain else 1.0
                    val amplitude = (settings.transmitVolumePercent / 100.0 * autoGain).coerceIn(0.05, 1.0)
                    val payload = AcousticChannelSurveyCodec.encode(message)
                    val samples = DmtOfdmCodec.modulate(payload, amplitude, DmtOfdmCodec.DEFAULT_PROFILE, firstBin)
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_tx", mapOf(
                        "testId" to message.testId,
                        "type" to message.type.name,
                        "direction" to if (message.senderToken < message.recipientToken) "coordinator_to_responder" else "responder_to_coordinator",
                        "window" to message.windowIndex.toString(),
                        "firstBin" to firstBin.toString(),
                        "firstFrequencyHz" to DmtOfdmCodec.frequencyHzForSubcarrier(0, firstBin).toString(),
                        "lastFrequencyHz" to DmtOfdmCodec.frequencyHzForSubcarrier(31, firstBin).toString(),
                        "transmitAmplitude" to "%.5f".format(java.util.Locale.US, amplitude)
                    )))
                    withTimeout(8_000L) {
                        playPcm(samples, payload.size, "CHANNEL_SURVEY_DMT")
                    }
                } finally {
                    activeSendJob = null
                    activeFrameId = null
                    activeTrack = null
                    if (resumeReceiver) {
                        withContext(NonCancellable + Dispatchers.IO) {
                            resumeReceiverAfterTransmission(frameId)
                        }
                    }
                }
            }
        }
    }
    fun setSignalMonitoringEnabled(enabled: Boolean) {
        val changed = monitoringEnabled != enabled
        monitoringEnabled = enabled
        if (changed) events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_signal_monitoring_changed", mapOf(
            "enabled" to enabled.toString(),
            "receiverRunning" to isReceiverRunning().toString()
        )))
    }
    fun isReceiverRunning(): Boolean = recording?.isRecording == true

    /**
     * Wait for the actual AudioRecord RX state after the final rendezvous/beacon TX
     * has drained. Restart is serialized by lifecycleMutex; readiness is observed
     * outside the mutex so receiveLoop can publish its AudioRecord instance.
     */
    private suspend fun awaitReceiverReadyForChannelSurvey(
        peerNodeId: String,
        sessionId: String
    ): Boolean {
        events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_receiver_wait_started", mapOf(
            "peerNodeId" to peerNodeId,
            "sessionId" to sessionId,
            "receiverRequested" to receiverRequested.toString(),
            "receiverJobActive" to (receiverJob?.isActive == true).toString(),
            "recordingState" to (recording?.isRecording?.toString() ?: "none"),
            "timeoutMs" to "5000"
        )))
        if (!settingsProvider().enabled || !hasRecordPermission() || !receiverRequested) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_receiver_wait_failed", mapOf(
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId,
                "reason" to when {
                    !settingsProvider().enabled -> "adapter_disabled"
                    !hasRecordPermission() -> "record_permission_missing"
                    else -> "receiver_not_requested"
                }
            )))
            return false
        }
        lifecycleMutex.withLock {
            if (AcousticReceiverReadinessPolicy.shouldRestart(
                    receiverRequested,
                    receiverJob?.isActive == true,
                    isReceiverRunning()
                )
            ) {
                events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_receiver_restart_requested", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId,
                    "previousJobActive" to (receiverJob?.isActive == true).toString(),
                    "previousRecordingState" to (recording?.isRecording?.toString() ?: "none")
                )))
                startReceiverLoopLocked()
            }
        }
        val ready = withTimeoutOrNull(5_000L) {
            while (true) {
                if (!settingsProvider().enabled || !hasRecordPermission() || !receiverRequested) {
                    return@withTimeoutOrNull false
                }
                if (AcousticReceiverReadinessPolicy.isReady(
                        receiverRequested,
                        receiverJob?.isActive == true,
                        isReceiverRunning()
                    )
                ) return@withTimeoutOrNull true
                delay(25L)
            }
            false
        } ?: false
        events.emit(AdapterEvent.Diagnostic(
            if (ready) "audio_dmt_channel_survey_receiver_wait_completed" else "audio_dmt_channel_survey_receiver_wait_failed",
            mapOf(
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId,
                "ready" to ready.toString(),
                "receiverRequested" to receiverRequested.toString(),
                "receiverJobActive" to (receiverJob?.isActive == true).toString(),
                "recordingState" to (recording?.isRecording?.toString() ?: "none"),
                "reason" to if (ready) "none" else "audio_record_start_timeout"
            )
        ))
        return ready
    }

    internal fun protocolSnapshot(): AcousticProtocolV2StateMachine.Snapshot = protocolV2.snapshot()
    fun activeProtocolSessionId(): String? {
        val snapshot = protocolV2.snapshot()
        return snapshot.sessionId.takeIf { snapshot.state == AcousticProtocolV2StateMachine.State.CONNECTED }
    }

    fun restartDiscoveryAfterConnectionLoss(reason: String = "keepalive_timeout") {
        markConnectionLost(reason)
    }
    fun lastReceiveLevelDbfsX10(): Int =
        ((lastReceiveLevelDbfs ?: -120.0) * 10.0).toInt().coerceIn(-1200, 0)
    fun autoGainSnapshot(): Pair<Double, Double> =
        autoGainController.receiveGain to autoGainController.transmitGain
    fun markConnectionRetraining() {
        val current = protocolV2.snapshot()
        val peerNodeId = current.peerNodeId ?: return
        val sessionId = current.sessionId ?: return
        if (current.state != AcousticProtocolV2StateMachine.State.CONNECTED ||
            !channelTrainingFinalized || retrainingRequestJob?.isActive == true
        ) return

        AcousticV2SessionRegistry.clear(localNodeId)
        val retraining = runCatching { protocolV2.channelDegraded() }.getOrNull() ?: return
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_connection_state", mapOf(
            "state" to retraining.state.name,
            "peerNodeId" to peerNodeId,
            "reason" to "channel_quality_retrain_request"
        )))
        val local = localAcousticIdentity()
        val active = identityContext
        if (local == null || active == null) {
            restartDiscoveryAfterConnectionLoss("retraining_identity_context_missing")
            return
        }
        val proof = runCatching {
            AcousticSessionKeyDerivation.encrypt(
                active.sessionKey, "RETRAIN_REQUEST", active.transcript,
                "MC-UT-RETRAIN-REQUEST-v2".toByteArray(Charsets.US_ASCII)
            )
        }.getOrElse {
            restartDiscoveryAfterConnectionLoss("retraining_proof_creation_failed")
            return
        }
        val request = identityMessage(
            local, AcousticIdentityExchangeCodec.Type.RETRAIN_REQUEST,
            peerNodeId, sessionId, proof = proof
        )
        activeRetrainingRequestProof = proof
        retrainingRequestAccepted = false
        val activeScope = scope ?: run {
            restartDiscoveryAfterConnectionLoss("retraining_scope_missing")
            return
        }
        retrainingRequestJob = activeScope.launch {
            repeat(RETRAIN_REQUEST_MAX_ATTEMPTS) { attempt ->
                if (retrainingRequestAccepted) return@launch
                val latest = protocolV2.snapshot()
                if (latest.state !in setOf(
                        AcousticProtocolV2StateMachine.State.CONNECTED,
                        AcousticProtocolV2StateMachine.State.RETRAINING
                    ) || latest.peerNodeId != peerNodeId || latest.sessionId != sessionId
                ) return@launch
                try {
                    sendIdentityMessage(request)
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_retrain_request_sent", mapOf(
                        "peerNodeId" to peerNodeId,
                        "sessionId" to sessionId,
                        "attempt" to (attempt + 1).toString()
                    )))
                } catch (timeout: TimeoutCancellationException) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_retrain_request_send_failed", mapOf(
                        "attempt" to (attempt + 1).toString(),
                        "reason" to "transmit_timeout"
                    )))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_retrain_request_send_failed", mapOf(
                        "attempt" to (attempt + 1).toString(),
                        "reason" to error.javaClass.simpleName
                    )))
                }
                if (attempt < RETRAIN_REQUEST_MAX_ATTEMPTS - 1) delay(RETRAIN_REQUEST_RETRY_MS)
            }
            val finalState = protocolV2.snapshot()
            if (!retrainingRequestAccepted &&
                finalState.state == AcousticProtocolV2StateMachine.State.RETRAINING &&
                finalState.sessionId == sessionId
            ) {
                events.emit(AdapterEvent.Diagnostic("audio_dmt_retrain_request_timeout", mapOf(
                    "peerNodeId" to peerNodeId, "sessionId" to sessionId
                )))
                restartDiscoveryAfterConnectionLoss("retrain_request_timeout")
            }
        }
    }

    private fun beginChannelRetraining(peerNodeId: String, sessionId: String, reason: String) {
        val current = protocolV2.snapshot()
        if (current.state !in setOf(
                AcousticProtocolV2StateMachine.State.CONNECTED,
                AcousticProtocolV2StateMachine.State.RETRAINING
            ) || !channelTrainingFinalized ||
            current.peerNodeId != peerNodeId || current.sessionId != sessionId
        ) return
        val retraining = if (current.state == AcousticProtocolV2StateMachine.State.CONNECTED) {
            runCatching { protocolV2.channelDegraded() }.getOrNull() ?: return
        } else current
        AcousticV2SessionRegistry.clear(localNodeId)
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_channel_retraining_started", mapOf(
            "peerNodeId" to peerNodeId,
            "sessionId" to sessionId,
            "reason" to reason,
            "role" to (retraining.role?.name ?: "unknown"),
            "identityReused" to "true"
        )))
        startChannelTraining(peerNodeId, sessionId, retraining.role)
    }

    fun markConnectionLost(reason: String = "keepalive_timeout") {
        resetKeepaliveSessionState()
        AcousticV2SessionRegistry.clear(localNodeId)
        tddPollJob?.cancel()
        tddPollJob = null
        tddPeerNodeId = null
        lastReceivedTddPollSequence = 0L
        tddPollTracker.reset()
        stopDiscoveryBeacon("connection_lost")
        while (tddGrant.tryReceive().isSuccess) { }
        while (tddResponseCompleted.tryReceive().isSuccess) { }
        activeDmtProfile = DmtOfdmCodec.DEFAULT_PROFILE
        candidateDmtProfile = null
        rendezvousAttemptJob?.cancel()
        rendezvousAttemptJob = null
        rendezvousExpiryJob?.cancel()
        rendezvousExpiryJob = null
        rendezvousAcceptResponses = 0
        resetTrainingState()
        resetIdentityExchangeState()
        runCatching {
            if (protocolV2.snapshot().state != AcousticProtocolV2StateMachine.State.DISCONNECTED) protocolV2.connectionLost()
        }
        val snapshot = protocolV2.snapshot()
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_connection_state", mapOf(
            "state" to snapshot.state.name,
            "peerNodeId" to (snapshot.peerNodeId ?: ""),
            "reason" to reason
        )))
        events.tryEmit(AdapterEvent.Diagnostic("acoustic_connection_failed", mapOf(
            "reason" to reason, "stage" to "active_session"
        )))
        events.tryEmit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
            "state" to AcousticProtocolV2StateMachine.State.RECOVERY.name,
            "reason" to reason
        )))
        scope?.launch {
            delay(Random.nextLong(150L, 451L))
            restartDiscoveryAfterRecovery(reason)
        }
    }

    override suspend fun initialize(context: AdapterContext) {
        appContext = context.applicationContext.applicationContext
        if (scope == null) {
            val adapterScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            scope = adapterScope
            packetDispatcher = AcousticPacketDispatchQueue(
                scope = adapterScope,
                onFailure = { error ->
                    events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_packet_rejected", mapOf(
                        "reason" to error.javaClass.simpleName,
                        "message" to (error.message ?: "").take(300)
                    )))
                },
                handler = { packet -> handlePacket(packet.bytes, packet.channelEstimate, packet.frameStartedAtMs) }
            )
            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_packet_dispatcher_started"))
        }
    }

    override suspend fun getStatus(): AdapterStatus {
        val now = System.currentTimeMillis()
        if (!settingsProvider().enabled) return AdapterStatus(
            AdapterAvailability.UNAVAILABLE, now,
            TransportError(TransportErrorCode.UNSUPPORTED, "DMT audio adapter is disabled")
        )
        if (!hasRecordPermission()) return AdapterStatus(
            AdapterAvailability.PERMISSION_REQUIRED, now,
            TransportError(TransportErrorCode.PERMISSION_REQUIRED, "Microphone permission is required")
        )
        return AdapterStatus(AdapterAvailability.AVAILABLE, now)
    }

    override suspend fun discover(request: DiscoveryRequest): DiscoveryResult {
        if (!settingsProvider().enabled) return DiscoveryResult.NoEndpoints
        val now = System.currentTimeMillis()
        discoveredPeers.entries.removeIf { it.value <= now }
        val target = request.targetNodeId?.takeIf { it.isNotBlank() }
        if (target != null) return DiscoveryResult.Found(listOf(AdapterEndpoint(ADAPTER_ID, target, target)))
        val peers = discoveredPeers.keys.map { AdapterEndpoint(ADAPTER_ID, it, it, discoveredPeers[it]) }
        return if (peers.isEmpty()) DiscoveryResult.NoEndpoints else DiscoveryResult.Found(peers)
    }

    override suspend fun startReceiving() = lifecycleMutex.withLock {
        receiverRequested = true
        startReceiverLoopLocked()
        scope?.let(::startKeepaliveSupervisor)
        Unit
    }

    /**
     * AudioRecord startup is asynchronous. Discovery is not allowed to transmit
     * until the receive job is active and AudioRecord reports RECORDSTATE_RECORDING.
     * Two bounded attempts are made; a failed receiver never leaves a beacon running.
     */
    private suspend fun startReceiverLoopLocked() {
        receiverStopping = false
        if (!settingsProvider().enabled || !hasRecordPermission()) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_receiver_start_skipped", mapOf(
                "reason" to if (!settingsProvider().enabled) "disabled" else "record_permission_missing",
                "receiverRequested" to receiverRequested.toString()
            )))
            return
        }
        val activeScope = checkNotNull(scope) { "DmtOfdmAudioAdapter is not initialized" }
        val existingJob = receiverJob
        if (existingJob?.isActive == true) {
            val ready = withTimeoutOrNull(RX_READY_TIMEOUT_MS) {
                while (existingJob.isActive && !AcousticReceiverReadinessPolicy.isReady(
                        receiverRequested, existingJob.isActive, isReceiverRunning()
                    )
                ) delay(25L)
                AcousticReceiverReadinessPolicy.isReady(
                    receiverRequested, existingJob.isActive, isReceiverRunning()
                )
            } ?: false
            if (ready) {
                startDiscoveryLoop(activeScope)
                return
            }
            events.emit(AdapterEvent.Diagnostic("audio_dmt_receiver_job_stale", mapOf(
                "jobActive" to existingJob.isActive.toString(),
                "recordingState" to (recording?.isRecording?.toString() ?: "none"),
                "reason" to "recording_not_started_within_timeout"
            )))
            stopDiscoveryBeacon("receiver_not_ready")
            stopReceiverLoopLocked("stale_receiver_job")
        }

        var ready = false
        receiverStartupInProgress = true
        try {
            for (attempt in 1..RX_START_MAX_ATTEMPTS) {
                receiverStopping = false
                if (!settingsProvider().enabled || !hasRecordPermission() || !receiverRequested) {
                    break
                }
                events.emit(AdapterEvent.Diagnostic("audio_dmt_receiver_start_requested", mapOf(
                    "reason" to "lifecycle_or_recovery",
                    "attempt" to attempt.toString(),
                    "maxAttempts" to RX_START_MAX_ATTEMPTS.toString(),
                    "receiverRequested" to receiverRequested.toString()
                )))
                var state = protocolV2.snapshot()
                if (state.state == AcousticProtocolV2StateMachine.State.DISCONNECTED ||
                    state.state == AcousticProtocolV2StateMachine.State.RECOVERY
                ) {
                    activeDmtProfile = DmtOfdmCodec.DEFAULT_PROFILE
                    candidateDmtProfile = null
                    state = protocolV2.startDiscovery()
                    events.emit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
                        "state" to state.state.name,
                        "reason" to "receiver_started"
                    )))
                }
                events.emit(AdapterEvent.Diagnostic("audio_dmt_connection_state", mapOf("state" to state.state.name)))
                launchReceiverLoop(activeScope)
                ready = withTimeoutOrNull(RX_READY_TIMEOUT_MS) {
                    while (receiverJob?.isActive == true && !AcousticReceiverReadinessPolicy.isReady(
                            receiverRequested, receiverJob?.isActive == true, isReceiverRunning()
                        )
                    ) delay(25L)
                    AcousticReceiverReadinessPolicy.isReady(
                        receiverRequested, receiverJob?.isActive == true, isReceiverRunning()
                    )
                } ?: false
                events.emit(AdapterEvent.Diagnostic(
                    if (ready) "audio_dmt_receiver_ready" else "audio_dmt_receiver_start_attempt_failed",
                    mapOf(
                        "attempt" to attempt.toString(),
                        "maxAttempts" to RX_START_MAX_ATTEMPTS.toString(),
                        "receiverJobActive" to (receiverJob?.isActive == true).toString(),
                        "recordingState" to (recording?.isRecording?.toString() ?: "none"),
                        "reason" to if (ready) "none" else "audio_record_not_recording"
                    )
                ))
                if (ready) break
                stopDiscoveryBeacon("receiver_start_failed")
                stopReceiverLoopLocked("receiver_start_attempt_failed")
                if (attempt < RX_START_MAX_ATTEMPTS) delay(RX_START_RETRY_DELAY_MS)
            }
        } finally {
            receiverStartupInProgress = false
        }
        if (!ready) {
            stopDiscoveryBeacon("receiver_start_exhausted")
            events.emit(AdapterEvent.Diagnostic("audio_dmt_receiver_start_exhausted", mapOf(
                "attempts" to RX_START_MAX_ATTEMPTS.toString(),
                "receiverRequested" to receiverRequested.toString()
            )))
            throw IllegalStateException("AudioRecord did not reach RECORDSTATE_RECORDING after bounded retries")
        }
        if (!AcousticReceiverReadinessPolicy.isReady(
                receiverRequested, receiverJob?.isActive == true, isReceiverRunning()
            )
        ) {
            scheduleReceiverRecovery()
            throw IllegalStateException("AudioRecord stopped before discovery could start")
        }
        // This is the only initial path that starts discovery; RX is confirmed ready.
        startDiscoveryLoop(activeScope)
    }

    override suspend fun stopReceiving() = lifecycleMutex.withLock {
        receiverRequested = false
        keepaliveSupervisorJob?.cancelAndJoin()
        keepaliveSupervisorJob = null
        resetKeepaliveSessionState()
        stopDiscoveryBeacon("receiver_stopped")
        stopReceiverLoopLocked("explicit_stop")
        AcousticV2SessionRegistry.clear(localNodeId)
        val disconnected = protocolV2.disconnect()
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_connection_state", mapOf(
            "state" to disconnected.state.name,
            "reason" to "receiver_stopped"
        )))
        Unit
    }

    private suspend fun stopReceiverLoopLocked(reason: String) {
        receiverStopping = true
        val job = receiverJob
        val input = recording
        events.emit(AdapterEvent.Diagnostic("audio_dmt_receiver_stop_requested", mapOf(
            "reason" to reason,
            "receiverRequested" to receiverRequested.toString(),
            "jobActive" to (job?.isActive == true).toString(),
            "recordingState" to (input?.isRecording?.toString() ?: "none")
        )))
        runCatching { input?.stop() }
        job?.cancelAndJoin()
        if (receiverJob === job) receiverJob = null
        if (recording === input) recording = null
        runCatching { input?.release() }
    }

    private suspend fun pauseReceiverForTransmission(): Boolean = lifecycleMutex.withLock {
        val shouldResume = receiverRequested
        if (shouldResume) stopReceiverLoopLocked("transmission_pause")
        shouldResume
    }

    private suspend fun resumeReceiverAfterTransmission(frameId: String) {
        delay(250L)
        lifecycleMutex.withLock {
            if (receiverRequested && settingsProvider().enabled) {
                val wasActive = receiverJob?.isActive == true
                startReceiverLoopLocked()
                events.emit(AdapterEvent.Diagnostic("audio_dmt_receiver_resumed_after_tx", mapOf(
                    "frameId" to frameId,
                    "receiverRequested" to receiverRequested.toString(),
                    "previousJobActive" to wasActive.toString(),
                    "receiverJobActive" to (receiverJob?.isActive == true).toString(),
                    "recordingState" to (recording?.isRecording?.toString() ?: "none")
                )))
            } else {
                events.emit(AdapterEvent.Diagnostic("audio_dmt_receiver_resume_skipped", mapOf(
                    "frameId" to frameId,
                    "receiverRequested" to receiverRequested.toString(),
                    "enabled" to settingsProvider().enabled.toString()
                )))
            }
        }
    }

    private suspend fun ensureReceiverForIdentity(peerNodeId: String, sessionId: String) {
        lifecycleMutex.withLock {
            if (!receiverRequested || !settingsProvider().enabled) {
                events.emit(AdapterEvent.Diagnostic("audio_dmt_identity_rx_not_armed", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId,
                    "receiverRequested" to receiverRequested.toString(),
                    "enabled" to settingsProvider().enabled.toString()
                )))
                return@withLock
            }
            val wasActive = receiverJob?.isActive == true
            val wasRecording = recording?.isRecording == true
            if (!wasActive || !wasRecording) startReceiverLoopLocked()
            events.emit(AdapterEvent.Diagnostic("audio_dmt_identity_rx_armed", mapOf(
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId,
                "previousJobActive" to wasActive.toString(),
                "previousRecording" to wasRecording.toString(),
                "receiverJobActive" to (receiverJob?.isActive == true).toString(),
                "recordingState" to (recording?.isRecording?.toString() ?: "none")
            )))
        }
    }

    override suspend fun send(endpoint: AdapterEndpoint, frame: UtFrame): AdapterSendResult {
        if (!settingsProvider().enabled) return rejected(TransportErrorCode.UNSUPPORTED, "DMT audio adapter is disabled")
        if (!hasRecordPermission()) return rejected(TransportErrorCode.PERMISSION_REQUIRED, "Microphone permission is required")
        if (endpoint.adapterId != ADAPTER_ID || endpoint.endpointId != frame.recipientNodeId ||
            endpoint.opaqueAddress != frame.recipientNodeId || frame.senderNodeId != localNodeId
        ) return rejected(TransportErrorCode.SECURITY_REJECTED, "Audio endpoint/frame identity mismatch")
        if (frame.payload.size > MAX_FRAME_BYTES) return rejected(TransportErrorCode.TOO_LARGE, "DMT UT frame exceeds adapter limit")
        val protocolSession = protocolV2.snapshot()
        val activeSession = AcousticV2SessionRegistry.activeSession(localNodeId, frame.recipientNodeId)
        if (protocolSession.state != AcousticProtocolV2StateMachine.State.CONNECTED ||
            protocolSession.peerNodeId != frame.recipientNodeId ||
            activeSession?.sessionId != protocolSession.sessionId
        ) {
            return rejected(
                TransportErrorCode.TEMPORARY,
                "Acoustic v2 channel has not completed local validation"
            )
        }
        return try {
            transmitPacket(encodeDataPacket(frame), frame.frameId)
            events.emit(AdapterEvent.Diagnostic("audio_dmt_frame_transmitted", mapOf(
                "frameId" to frame.frameId, "bytes" to frame.payload.size.toString()
            )))
            AdapterSendResult.Accepted(frame.frameId)
        } catch (timeout: TimeoutCancellationException) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_transmit_timeout", mapOf("frameId" to frame.frameId)))
            AdapterSendResult.Rejected(TransportError(TransportErrorCode.TEMPORARY, "DMT audio transmission timed out"))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_transmit_failed", mapOf(
                "reason" to error.javaClass.simpleName,
                "message" to (error.message ?: "").take(500),
                "stack" to error.stackTraceToString().take(2500)
            )))
            AdapterSendResult.Rejected(TransportError(TransportErrorCode.TEMPORARY, "DMT audio transmission failed"))
        }
    }

    suspend fun cancelActiveTransmission(reason: String): Boolean {
        val job = activeSendJob ?: return false
        stopTrack()
        job.cancel(CancellationException("DMT transmission cancelled: $reason"))
        events.emit(AdapterEvent.Diagnostic("audio_dmt_transmit_cancelled", mapOf("reason" to reason)))
        return true
    }

    override suspend fun cancel(frameId: String): Boolean {
        if (frameId.isBlank() || activeFrameId != frameId) return false
        val job = activeSendJob ?: return false
        stopTrack()
        job.cancel(CancellationException("DMT transmission cancelled by UT"))
        events.emit(AdapterEvent.Diagnostic("audio_dmt_transmit_cancelled", mapOf("frameId" to frameId)))
        return true
    }

    override suspend fun onIncomingPersisted(endpoint: AdapterEndpoint, frame: UtFrame): Boolean {
        bindTddPeer(frame.senderNodeId, source = "authenticated_inbound_frame")
        if (!AcousticKeepaliveCodec.isMessage(frame.payload)) return false
        val message = AcousticKeepaliveCodec.decode(frame.payload, frame.senderNodeId, frame.recipientNodeId)
            ?: return true
        if (message.recipientNodeId != localNodeId || message.senderNodeId != frame.senderNodeId ||
            message.transferId != frame.transferId.value
        ) return true

        val protocol = protocolV2.snapshot()
        val activeSession = AcousticV2SessionRegistry.activeSession(localNodeId, frame.senderNodeId)
        if (protocol.state != AcousticProtocolV2StateMachine.State.CONNECTED ||
            protocol.peerNodeId != frame.senderNodeId || protocol.sessionId != message.sessionId ||
            activeSession?.sessionId != message.sessionId
        ) {
            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_keepalive_rejected", mapOf(
                "reason" to "session_not_active",
                "sessionId" to message.sessionId,
                "peerNodeId" to frame.senderNodeId
            )))
            return true
        }

        val localIdentity = localIdentityProvider?.invoke()
        val trustedPeer = localIdentity?.trustedPeerIdentityForNodeId(frame.senderNodeId)
        if (localIdentity == null || trustedPeer == null ||
            message.senderPublicKey != trustedPeer.second ||
            !localIdentity.verify(trustedPeer.second, AcousticKeepaliveCodec.canonicalBytes(message), message.signature)
        ) {
            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_keepalive_rejected", mapOf(
                "reason" to "signature_or_pinned_identity_invalid",
                "sessionId" to message.sessionId,
                "peerNodeId" to frame.senderNodeId
            )))
            return true
        }

        var accepted = false
        var sendAck = false
        var confirmedTransferId: String? = null
        var rejection = ""
        synchronized(keepaliveStateLock) {
            if (keepaliveSessionId != message.sessionId) {
                resetKeepaliveSessionStateLocked()
                keepaliveSessionId = message.sessionId
                keepalivePeerNodeId = frame.senderNodeId
                keepalivePeerEmail = trustedPeer.first
                keepalivePeerPublicKey = trustedPeer.second
                keepaliveLastAckAtMs = System.currentTimeMillis()
            }
            when (message.type) {
                AcousticKeepaliveMessage.Type.KEEPALIVE -> {
                    when (AcousticKeepaliveSequencePolicy.classifyInbound(
                        keepaliveLastInboundSequence,
                        keepaliveLastInboundTransferId,
                        message.sequence,
                        message.transferId
                    )) {
                        AcousticKeepaliveSequencePolicy.InboundRequest.NEW -> {
                            keepaliveLastInboundSequence = message.sequence
                            keepaliveLastInboundTransferId = message.transferId
                            accepted = true
                            sendAck = true
                        }
                        AcousticKeepaliveSequencePolicy.InboundRequest.DUPLICATE -> {
                            // Only the exact same signed request/Transfer ID is re-ACKed.
                            sendAck = true
                            rejection = "duplicate_request_reacked"
                        }
                        AcousticKeepaliveSequencePolicy.InboundRequest.STALE -> rejection = "replayed_request"
                    }
                }
                AcousticKeepaliveMessage.Type.KEEPALIVE_ACK -> {
                    if (AcousticKeepaliveSequencePolicy.matchesOutstandingAck(
                            keepaliveOutstandingTransfers, message.sequence, message.acknowledgedTransferId
                        )
                    ) {
                        confirmedTransferId = message.acknowledgedTransferId
                        keepaliveOutstandingTransfers.remove(message.sequence)
                        keepaliveLastAckAtMs = System.currentTimeMillis()
                        accepted = true
                    } else {
                        rejection = "ack_does_not_match_outstanding_request"
                    }
                }
            }
        }

        if (accepted && settingsProvider().automaticTuning && message.receiveLevelDbfsX10 > -1200) {
            val remoteLevel = message.receiveLevelDbfsX10 / 10.0
            val txGain = autoGainController.observeRemoteReceiveLevel(remoteLevel)
            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_auto_gain_tx_adjusted", mapOf(
                "peerReceivedDbfs" to "%.1f".format(java.util.Locale.US, remoteLevel),
                "txGain" to "%.3f".format(java.util.Locale.US, txGain)
            )))
        }
        if (sendAck) {
            try {
                sendKeepaliveControl(
                    type = AcousticKeepaliveMessage.Type.KEEPALIVE_ACK,
                    sessionId = message.sessionId,
                    recipientNodeId = frame.senderNodeId,
                    sequence = message.sequence,
                    acknowledgedTransferId = message.transferId
                )
                synchronized(keepaliveStateLock) {
                    keepaliveAckedRequestTransferIds += message.transferId
                }
                events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_keepalive_ack_sent", mapOf(
                    "sessionId" to message.sessionId,
                    "peerNodeId" to frame.senderNodeId,
                    "sequence" to message.sequence.toString()
                )))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_keepalive_ack_failed", mapOf(
                    "sessionId" to message.sessionId,
                    "peerNodeId" to frame.senderNodeId,
                    "reason" to error.javaClass.simpleName
                )))
            }
        }
        confirmedTransferId?.let { acknowledgedId ->
            val receiptFrameId = "$acknowledgedId-0000"
            if (!events.tryEmit(AdapterEvent.ReceiptObserved(
                    receiptFrameId,
                    AdapterAcknowledgementLevel.PEER_UT_RECEIVED
                ))
            ) {
                events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_keepalive_outbox_receipt_event_dropped", mapOf(
                    "sessionId" to message.sessionId,
                    "sequence" to message.sequence.toString(),
                    "transferId" to acknowledgedId
                )))
            }
        }
        if (accepted) {
            reportPeerProtocolState(
                AcousticProtocolV2StateMachine.State.CONNECTED,
                message.type.name,
                authenticated = true
            )
        } else {
            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_keepalive_ignored", mapOf(
                "sessionId" to message.sessionId,
                "peerNodeId" to frame.senderNodeId,
                "type" to message.type.name,
                "reason" to rejection.ifBlank { "not_correlated" },
                "sequence" to message.sequence.toString()
            )))
        }
        // The signed KEEPALIVE_ACK is the sole UT-level confirmation for this control transfer.
        return true
    }

    /** Installs the UT Outbox submission path before runtime start. */
    fun configureKeepaliveSubmitter(submitter: suspend (OutboundTransfer) -> TransferId) {
        keepaliveSubmitter = submitter
        scope?.let(::startKeepaliveSupervisor)
    }

    private fun resetKeepaliveSessionStateLocked() {
        keepaliveSessionId = null
        keepalivePeerNodeId = null
        keepalivePeerEmail = null
        keepalivePeerPublicKey = null
        keepaliveSequence = 0L
        keepaliveOutstandingTransfers.clear()
        keepaliveAckedRequestTransferIds.clear()
        keepaliveLastAckAtMs = 0L
        keepaliveLastInboundSequence = 0L
        keepaliveLastInboundTransferId = null
    }

    private fun resetKeepaliveSessionState() {
        synchronized(keepaliveStateLock) { resetKeepaliveSessionStateLocked() }
    }

    private fun startKeepaliveSupervisor(activeScope: CoroutineScope) {
        if (keepaliveSupervisorJob?.isActive == true) return
        keepaliveSupervisorJob = activeScope.launch {
            var observedSession = ""
            var nextSendAtMs = 0L
            while (isActive) {
                val protocol = protocolV2.snapshot()
                val sessionId = protocol.sessionId
                val peerNodeId = protocol.peerNodeId
                val eligible = protocol.state == AcousticProtocolV2StateMachine.State.CONNECTED &&
                    !sessionId.isNullOrBlank() && !peerNodeId.isNullOrBlank() &&
                    keepaliveSubmitter != null
                if (eligible) {
                    val activeSessionId = requireNotNull(sessionId)
                    val activePeerNodeId = requireNotNull(peerNodeId)
                    if (observedSession != activeSessionId) {
                        val local = localIdentityProvider?.invoke()
                        val peer = local?.trustedPeerIdentityForNodeId(activePeerNodeId)
                        if (local == null || peer == null) {
                            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_keepalive_start_deferred", mapOf(
                                "sessionId" to activeSessionId,
                                "peerNodeId" to activePeerNodeId,
                                "reason" to "trusted_identity_unavailable"
                            )))
                            delay(500L)
                            continue
                        }
                        synchronized(keepaliveStateLock) {
                            if (keepaliveSessionId != activeSessionId) {
                                resetKeepaliveSessionStateLocked()
                                keepaliveSessionId = activeSessionId
                                keepaliveLastAckAtMs = System.currentTimeMillis()
                            }
                            keepalivePeerNodeId = activePeerNodeId
                            keepalivePeerEmail = peer.first
                            keepalivePeerPublicKey = peer.second
                        }
                        observedSession = activeSessionId
                        nextSendAtMs = System.currentTimeMillis() +
                            if (localNodeId < activePeerNodeId) KEEPALIVE_INITIAL_STAGGER_LOW_MS
                            else KEEPALIVE_INITIAL_STAGGER_HIGH_MS
                        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_keepalive_started", mapOf(
                            "sessionId" to activeSessionId,
                            "peerNodeId" to activePeerNodeId,
                            "initialDelayMs" to (nextSendAtMs - System.currentTimeMillis()).coerceAtLeast(0L).toString()
                        )))
                    }
                    val now = System.currentTimeMillis()
                    val timedOut = synchronized(keepaliveStateLock) {
                        keepaliveSessionId == activeSessionId &&
                            keepaliveLastAckAtMs > 0L &&
                            now - keepaliveLastAckAtMs > KEEPALIVE_TIMEOUT_MS
                    }
                    if (timedOut) {
                        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_keepalive_timeout", mapOf(
                            "sessionId" to activeSessionId,
                            "peerNodeId" to activePeerNodeId,
                            "timeoutMs" to KEEPALIVE_TIMEOUT_MS.toString()
                        )))
                        markConnectionLost("keepalive_timeout")
                        observedSession = ""
                    } else if (now >= nextSendAtMs) {
                        val sequence = synchronized(keepaliveStateLock) {
                            if (keepaliveSessionId != activeSessionId || keepaliveSequence == Long.MAX_VALUE) null
                            else ++keepaliveSequence
                        }
                        if (sequence == null) {
                            markConnectionLost("keepalive_sequence_exhausted")
                            observedSession = ""
                        } else {
                            try {
                                sendKeepaliveControl(
                                    AcousticKeepaliveMessage.Type.KEEPALIVE,
                                    activeSessionId,
                                    activePeerNodeId,
                                    sequence
                                )
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_keepalive_send_failed", mapOf(
                                    "sessionId" to activeSessionId,
                                    "peerNodeId" to activePeerNodeId,
                                    "sequence" to sequence.toString(),
                                    "reason" to error.javaClass.simpleName
                                )))
                            }
                            nextSendAtMs = now + KEEPALIVE_INTERVAL_MS
                        }
                    }
                } else if (observedSession.isNotBlank()) {
                    synchronized(keepaliveStateLock) { resetKeepaliveSessionStateLocked() }
                    events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_keepalive_stopped", mapOf(
                        "sessionId" to observedSession,
                        "reason" to "session_not_connected"
                    )))
                    observedSession = ""
                    nextSendAtMs = 0L
                }
                delay(250L)
            }
        }
    }

    private suspend fun sendKeepaliveControl(
        type: AcousticKeepaliveMessage.Type,
        sessionId: String,
        recipientNodeId: String,
        sequence: Long,
        acknowledgedTransferId: String? = null
    ): TransferId {
        val local = localIdentityProvider?.invoke()
            ?: throw IllegalStateException("Acoustic identity provider unavailable")
        val submit = keepaliveSubmitter
            ?: throw IllegalStateException("UT keepalive submitter unavailable")
        val transferId = TransferId(java.util.UUID.randomUUID().toString())
        val unsigned = AcousticKeepaliveMessage(
            type = type,
            sessionId = sessionId,
            senderNodeId = localNodeId,
            recipientNodeId = recipientNodeId,
            transferId = transferId.value,
            acknowledgedTransferId = acknowledgedTransferId,
            sequence = sequence,
            receiveLevelDbfsX10 = lastReceiveLevelDbfsX10(),
            senderPublicKey = local.ed25519PublicKey
        )
        val signed = unsigned.copy(signature = local.sign(AcousticKeepaliveCodec.canonicalBytes(unsigned)))
        val transfer = OutboundTransfer(
            transferId = transferId,
            recipientNodeId = recipientNodeId,
            payload = AcousticKeepaliveCodec.encode(signed),
            expiresAtMs = System.currentTimeMillis() + 2 * KEEPALIVE_TIMEOUT_MS,
            priority = TransferPriority.URGENT,
            policy = DeliveryPolicy.SINGLE,
            preferredAdapterId = ADAPTER_ID
        )
        if (type == AcousticKeepaliveMessage.Type.KEEPALIVE) {
            synchronized(keepaliveStateLock) {
                check(keepaliveSessionId == sessionId) { "Acoustic keepalive session changed before submission" }
                check(keepaliveOutstandingTransfers.size < MAX_KEEPALIVE_OUTSTANDING) {
                    "Too many outstanding Acoustic keepalive requests"
                }
                keepaliveOutstandingTransfers[sequence] = transferId.value
            }
        } else {
            require(!acknowledgedTransferId.isNullOrBlank()) {
                "KEEPALIVE_ACK must identify the exact request transfer it confirms"
            }
        }
        try {
            val submittedId = submit(transfer)
            check(submittedId == transferId) { "UT returned a different keepalive Transfer ID" }
        } catch (error: Exception) {
            if (type == AcousticKeepaliveMessage.Type.KEEPALIVE) {
                synchronized(keepaliveStateLock) {
                    if (keepaliveOutstandingTransfers[sequence] == transferId.value) {
                        keepaliveOutstandingTransfers.remove(sequence)
                    }
                }
            }
            throw error
        }
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_keepalive_transfer_submitted", mapOf(
            "sessionId" to sessionId,
            "type" to type.name,
            "sequence" to sequence.toString(),
            "transferId" to transferId.value,
            "recipientNodeId" to recipientNodeId,
            "acknowledgedTransferId" to (acknowledgedTransferId ?: "none")
        )))
        return transferId
    }

    override suspend fun shouldSendReceiptForConsumedTransfer(
        endpoint: AdapterEndpoint,
        frame: UtFrame
    ): Boolean {
        val message = AcousticKeepaliveCodec.decode(frame.payload, frame.senderNodeId, frame.recipientNodeId)
            ?: return false
        // KEEPALIVE is covered by the signed KEEPALIVE_ACK. A received KEEPALIVE_ACK
        // has no ACK-of-ACK, so its own Outbox still needs a durable peer receipt.
        val signedAckSubmitted = if (message.type == AcousticKeepaliveMessage.Type.KEEPALIVE) {
            synchronized(keepaliveStateLock) {
                keepaliveAckedRequestTransferIds.remove(message.transferId)
            }
        } else {
            false
        }
        return AcousticKeepaliveReceiptPolicy.shouldSendGenericReceipt(message.type, signedAckSubmitted)
    }

    override suspend fun sendReceipt(
        endpoint: AdapterEndpoint,
        frameId: String,
        level: AdapterAcknowledgementLevel
    ): Boolean {
        val invalidReason = when {
            !settingsProvider().enabled -> "adapter_disabled"
            !hasRecordPermission() -> "record_permission_missing"
            endpoint.adapterId != ADAPTER_ID -> "wrong_adapter"
            endpoint.endpointId.isBlank() || endpoint.opaqueAddress != endpoint.endpointId -> "invalid_endpoint"
            level != AdapterAcknowledgementLevel.PEER_UT_RECEIVED -> "unsupported_receipt_level"
            !frameId.matches(Regex("[A-Za-z0-9._:-]{1,256}")) -> "invalid_frame_id"
            else -> null
        }
        if (invalidReason != null) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_receipt_rejected", mapOf(
                "frameId" to frameId, "reason" to invalidReason
            )))
            return false
        }
        val protocolSession = protocolV2.snapshot()
        val activeSession = AcousticV2SessionRegistry.activeSession(localNodeId, endpoint.endpointId)
        val sessionRejection = when {
            protocolSession.state != AcousticProtocolV2StateMachine.State.CONNECTED -> "protocol_not_connected"
            protocolSession.peerNodeId != endpoint.endpointId -> "protocol_peer_mismatch"
            activeSession?.sessionId != protocolSession.sessionId -> "active_session_mismatch"
            else -> null
        }
        if (sessionRejection != null) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_receipt_rejected", mapOf(
                "frameId" to frameId,
                "reason" to sessionRejection,
                "protocolState" to protocolSession.state.name,
                "protocolPeer" to (protocolSession.peerNodeId ?: "none"),
                "endpointPeer" to endpoint.endpointId,
                "protocolSessionId" to (protocolSession.sessionId ?: "none"),
                "activeSessionId" to (activeSession?.sessionId ?: "none")
            )))
            return false
        }
        // Deterministic stagger prevents both half-duplex peers from transmitting
        // their Roger at the same instant after simultaneous inbound transfers.
        val turnDelayMs = if (localNodeId <= endpoint.endpointId) 400L else 1_200L
        delay(turnDelayMs)
        repeat(3) { attempt ->
            try {
                transmitPacket(encodeReceiptPacket(frameId, localNodeId, endpoint.endpointId, level), frameId)
                events.emit(AdapterEvent.Diagnostic("audio_dmt_roger_sent", mapOf(
                    "frameId" to frameId, "attempt" to (attempt + 1).toString(),
                    "turnDelayMs" to turnDelayMs.toString()
                )))
                return true
            } catch (timeout: TimeoutCancellationException) {
                events.emit(AdapterEvent.Diagnostic("audio_dmt_receipt_timeout", mapOf(
                    "frameId" to frameId, "attempt" to (attempt + 1).toString()
                )))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                events.emit(AdapterEvent.Diagnostic("audio_dmt_receipt_retry", mapOf(
                    "frameId" to frameId, "attempt" to (attempt + 1).toString(),
                    "reason" to error.javaClass.simpleName
                )))
            }
            if (attempt < 2) delay(250L * (attempt + 1))
        }
        return false
    }

    override fun observeEvents(): Flow<AdapterEvent> = events

    override suspend fun shutdown() {
        AcousticV2SessionRegistry.clear(localNodeId)
        tddPollJob?.cancelAndJoin()
        tddPollJob = null
        discoveryJob?.cancelAndJoin()
        discoveryJob = null
        rendezvousAttemptJob?.cancelAndJoin()
        rendezvousAttemptJob = null
        rendezvousExpiryJob?.cancelAndJoin()
        rendezvousExpiryJob = null
        resetTrainingState()
        activeDmtProfile = DmtOfdmCodec.DEFAULT_PROFILE
        candidateDmtProfile = null
        stopReceiving()
        packetDispatcher?.shutdown()
        packetDispatcher = null
        resetIdentityExchangeState()
        val disconnected = protocolV2.disconnect()
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_connection_state", mapOf("state" to disconnected.state.name)))
        scope?.cancel()
        scope = null
        appContext = null
    }

    private fun launchReceiverLoop(activeScope: CoroutineScope) {
        receiverJob = activeScope.launch {
            try {
                receiveLoop()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_receiver_failed", mapOf(
                    "reason" to error.javaClass.simpleName,
                    "message" to (error.message ?: "").take(200)
                )))
            } finally {
                if (!receiverStopping && receiverRequested && !receiverStartupInProgress) {
                    scheduleReceiverRecovery()
                }
            }
        }
    }

    /** Stops discovery immediately, then allows one bounded restart cycle. */
    private fun scheduleReceiverRecovery() {
        stopDiscoveryBeacon("receiver_loop_terminated")
        if (receiverRecoveryScheduled) return
        receiverRecoveryScheduled = true
        val recoveryScope = scope
        if (recoveryScope == null) {
            receiverRecoveryScheduled = false
            return
        }
        recoveryScope.launch {
            try {
                delay(RX_START_RETRY_DELAY_MS)
                lifecycleMutex.withLock {
                    if (receiverRequested && settingsProvider().enabled && !isReceiverRunning()) {
                        runCatching { startReceiverLoopLocked() }.onFailure { error ->
                            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_receiver_recovery_exhausted", mapOf(
                                "reason" to error.javaClass.simpleName,
                                "message" to (error.message ?: "").take(200)
                            )))
                        }
                    }
                }
            } finally {
                receiverRecoveryScheduled = false
            }
        }
    }

    private suspend fun receiveLoop() = withContext(Dispatchers.IO) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        val context = appContext ?: return@withContext
        if (!audioIo.hasRecordPermission(context)) {
            events.emit(AdapterEvent.AvailabilityChanged(getStatus()))
            return@withContext
        }
        val minimum = audioIo.minInputBufferSize(SAMPLE_RATE)
        if (minimum <= 0) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_input_unavailable", mapOf("minBufferBytes" to minimum.toString())))
            return@withContext
        }
        val bufferBytes = max(minimum, READ_BLOCK_SAMPLES * 8)
        val input = audioIo.createInput(context, SAMPLE_RATE, bufferBytes)
        recording = input
        val decoder = DmtOfdmStreamDecoder(
            autoGain = autoGainController,
            profileCandidatesProvider = {
                if (channelSurveyActive) {
                    listOf(DmtOfdmCodec.DEFAULT_PROFILE)
                } else {
                    listOfNotNull(
                        activeDmtProfile,
                        candidateDmtProfile,
                        DmtOfdmCodec.DEFAULT_PROFILE
                    ).distinct()
                }
            },
            frequencyFirstBinsProvider = {
                when {
                    channelSurveyActive -> AcousticChannelSurveyCodec.FIRST_BINS
                    protocolV2.snapshot().state == AcousticProtocolV2StateMachine.State.DISCOVERY ->
                        listOf(DmtOfdmCodec.DEFAULT_FIRST_BIN)
                    else -> listOf(DmtOfdmCodec.DEFAULT_FIRST_BIN)
                }
            },
            energyThresholdProvider = { if (channelSurveyActive) 60.0 else 180.0 }
        )
        try {
            if (!input.initialized) {
                events.emit(AdapterEvent.Diagnostic("audio_dmt_input_unavailable", mapOf("initialized" to input.initialized.toString())))
                return@withContext
            }
            if (input.sampleRate != SAMPLE_RATE) {
                events.emit(AdapterEvent.Diagnostic("audio_dmt_input_sample_rate_unsupported", mapOf(
                    "requested" to SAMPLE_RATE.toString(), "actual" to input.sampleRate.toString()
                )))
                return@withContext
            }
            input.startRecording()
            if (!input.isRecording) {
                events.emit(AdapterEvent.Diagnostic("audio_dmt_receiver_start_failed"))
                return@withContext
            }
            val receiveSessionStartedAtMs = System.currentTimeMillis()
            events.emit(AdapterEvent.Diagnostic("audio_dmt_receiver_started", mapOf(
                "sampleRate" to SAMPLE_RATE.toString(), "blockSamples" to READ_BLOCK_SAMPLES.toString(),
                "bufferBytes" to bufferBytes.toString(), "modem" to "DMT_OFDM",
                "fftSize" to DmtOfdmCodec.FFT_SIZE.toString(),
                "subcarriers" to DmtOfdmCodec.SUBCARRIER_COUNT.toString()
            )))
            events.emit(AdapterEvent.Diagnostic("audio_dmt_receiver_started", mapOf("sampleRate" to SAMPLE_RATE.toString())))
            val block = ShortArray(READ_BLOCK_SAMPLES)
            var monitorSamples = ShortArray(0)
            val controlWindow = ShortArray(SAMPLE_RATE * AcousticControlToneCodec.DURATION_MS / 1_000)
            var controlWindowFilled = 0
            var lastDetectedControlTone: AcousticControlTone? = null
            var lastControlToneAtMs = 0L
            val rogerWindow = ShortArray(SAMPLE_RATE * AcousticRogerBeepSignal.DETECTION_WINDOW_MS / 1_000)
            var rogerWindowFilled = 0
            var lastRogerComponentAtMs = 0L
            var lastMonitorAt = System.nanoTime()
            var observedCompletedFrames = 0L
            var observedBufferOverflows = 0L
            while (currentCoroutineContext().isActive && !receiverStopping) {
                val count = input.read(block, 0, block.size)
                if (count < 0) throw IllegalStateException("AudioRecord read failed: $count")
                if (count == 0) continue
                autoGainController.setEnabled(settingsProvider().automaticTuning)
                // Maintain a short rolling PCM window independently of the OFDM decoder.
                // Tones are advisory turn markers; they never grant TX permission by themselves.
                val samplesToKeep = minOf(count, controlWindow.size)
                if (samplesToKeep < controlWindow.size) {
                    System.arraycopy(controlWindow, samplesToKeep, controlWindow, 0, controlWindow.size - samplesToKeep)
                    System.arraycopy(block, 0, controlWindow, controlWindow.size - samplesToKeep, samplesToKeep)
                    controlWindowFilled = (controlWindowFilled + samplesToKeep).coerceAtMost(controlWindow.size)
                } else {
                    System.arraycopy(block, count - controlWindow.size, controlWindow, 0, controlWindow.size)
                    controlWindowFilled = controlWindow.size
                }
                if (controlWindowFilled == controlWindow.size) {
                    val detectedTone = AcousticControlToneCodec.detect(controlWindow, SAMPLE_RATE)
                    val nowMs = System.currentTimeMillis()
                    if (detectedTone != null && (detectedTone != lastDetectedControlTone ||
                            nowMs - lastControlToneAtMs >= 1_000L)) {
                        lastDetectedControlTone = detectedTone
                        lastControlToneAtMs = nowMs
                        if (detectedTone == AcousticControlTone.END) {
                            lastPeerEndToneReceivedAtMs = nowMs
                        }
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_control_tone_rx_detected", mapOf(
                            "command" to detectedTone.name,
                            "frequencyHz" to detectedTone.frequencyHz.toString(),
                            "durationMs" to AcousticControlToneCodec.DURATION_MS.toString(),
                            "peerNodeId" to (protocolV2.snapshot().peerNodeId ?: "unbound"),
                            "sessionId" to (protocolV2.snapshot().sessionId ?: "none"),
                            "txGrantChanged" to "false"
                        )))
                    } else if (detectedTone == null) {
                        lastDetectedControlTone = null
                    }
                }
                // The two Roger frequencies are independent fallback end markers.
                // A 120 ms rolling window fits inside both the 136 ms and 202 ms tones.
                val rogerSamplesToKeep = minOf(count, rogerWindow.size)
                if (rogerSamplesToKeep < rogerWindow.size) {
                    System.arraycopy(rogerWindow, rogerSamplesToKeep, rogerWindow, 0,
                        rogerWindow.size - rogerSamplesToKeep)
                    System.arraycopy(block, 0, rogerWindow, rogerWindow.size - rogerSamplesToKeep,
                        rogerSamplesToKeep)
                    rogerWindowFilled = (rogerWindowFilled + rogerSamplesToKeep).coerceAtMost(rogerWindow.size)
                } else {
                    System.arraycopy(block, count - rogerWindow.size, rogerWindow, 0, rogerWindow.size)
                    rogerWindowFilled = rogerWindow.size
                }
                if (rogerWindowFilled == rogerWindow.size) {
                    val detectedComponent = AcousticRogerBeepSignal.detectComponent(rogerWindow, SAMPLE_RATE)
                    val rogerNowMs = System.currentTimeMillis()
                    if (detectedComponent != null) {
                        // Refresh the boundary timestamp on every valid window, but
                        // emit at most one diagnostic per 500 ms. The rolling window
                        // can alternate between both tones during their transition.
                        lastPeerRogerAudioDetectedAtMs = rogerNowMs
                        if (rogerNowMs - lastRogerComponentAtMs >= 500L) {
                            lastRogerComponentAtMs = rogerNowMs
                            events.emit(AdapterEvent.Diagnostic("audio_dmt_roger_beep_audio_detected", mapOf(
                                "component" to detectedComponent.name,
                                "frequencyHz" to detectedComponent.frequencyHz.toString(),
                                "windowMs" to AcousticRogerBeepSignal.DETECTION_WINDOW_MS.toString(),
                                "peerNodeId" to (protocolV2.snapshot().peerNodeId ?: "unbound"),
                                "sessionId" to (protocolV2.snapshot().sessionId ?: "none")
                            )))
                        }
                    }
                }
                val decoded = decoder.push(block, count)
                if (decoder.bufferOverflowCount != observedBufferOverflows) {
                    observedBufferOverflows = decoder.bufferOverflowCount
                    val protocol = protocolV2.snapshot()
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_capture_buffer_overflow", mapOf(
                        "bufferOverflowCount" to decoder.bufferOverflowCount.toString(),
                        "bufferedSamples" to decoder.lastBufferOverflowSamples.toString(),
                        "bufferedDurationMs" to (decoder.lastBufferOverflowSamples * 1_000L / SAMPLE_RATE).toString(),
                        "maxBufferedMs" to "12500",
                        "peerNodeId" to (protocol.peerNodeId ?: "none"),
                        "sessionId" to (protocol.sessionId ?: "none"),
                        "protocolState" to protocol.state.name
                    )))
                }
                if (decoder.completedFrames != observedCompletedFrames) {
                    observedCompletedFrames = decoder.completedFrames
                    val estimate = decoder.lastChannelEstimate
                    if (channelSurveyActive && decoded == null) {
                        val failedFirstBin = decoder.lastDecodedFirstBin
                        val failedWindow = AcousticChannelSurveyCodec.FIRST_BINS.indexOf(failedFirstBin)
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_frame_not_decoded", mapOf(
                            "testId" to channelSurveyCurrentTestId,
                            "window" to failedWindow.toString(),
                            "firstBin" to (failedFirstBin?.toString() ?: "unknown"),
                            "firstFrequencyHz" to (failedFirstBin?.let { DmtOfdmCodec.frequencyHzForSubcarrier(0, it) }?.toString() ?: "unknown"),
                            "lastFrequencyHz" to (failedFirstBin?.let { DmtOfdmCodec.frequencyHzForSubcarrier(31, it) }?.toString() ?: "unknown"),
                            "failureReason" to (decoder.lastDecodeFailureReason ?: "unknown"),
                            "estimatedSnrDb" to (estimate?.estimatedSnrDb?.let { "%.2f".format(java.util.Locale.US, it) } ?: "unknown"),
                            "medianGain" to (estimate?.medianGain?.let { "%.6f".format(java.util.Locale.US, it) } ?: "unknown"),
                            "subcarrierGains" to (estimate?.gains?.joinToString(",") { "%.6f".format(java.util.Locale.US, it) } ?: "unknown"),
                            "receiveGain" to "%.5f".format(java.util.Locale.US, decoder.lastFrameReceiveGain),
                            "frameRmsDbfs" to (decoder.lastFrameRmsDbfs?.let { "%.2f".format(java.util.Locale.US, it) } ?: "unknown")
                        )))
                    }
                    val protocol = protocolV2.snapshot()
                    fun metric(value: Double?): String =
                        value?.let { "%.5f".format(java.util.Locale.US, it) } ?: "unknown"
                    val rxFrameId = "RX-${decoder.completedFrames}-${decoder.lastCompletedFrameStartedAtMs}"
                    val frameCompletedAtMs = System.currentTimeMillis()
                    val frameStartedAtMs = decoder.lastCompletedFrameStartedAtMs
                    val diagnosticSessionId = protocol.sessionId ?: "RXSESSION-$receiveSessionStartedAtMs"
                    val symbolHistory = decoder.lastSymbolMetrics
                    symbolHistory.forEach { symbol ->
                        val carrierRows = symbol.carriers.joinToString(";") { carrier ->
                            val status = when {
                                decoder.lastSubcarrierDecodeSucceeded -> carrier.status
                                carrier.carrierIndex in decoder.lastAttemptedSubcarrierIndices -> "candidate"
                                else -> "not_decoded"
                            }
                            val phase = carrier.phaseErrorRadians?.let {
                                "%.5f".format(java.util.Locale.US, it)
                            } ?: "na"
                            listOf(
                                carrier.carrierIndex + 1,
                                carrier.fftBin,
                                status,
                                "%.6f".format(java.util.Locale.US, carrier.receivedMagnitude),
                                "%.6f".format(java.util.Locale.US, carrier.channelGain),
                                "%.6f".format(java.util.Locale.US, carrier.normalizedGain),
                                phase
                            ).joinToString(":")
                        }
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_subcarrier_symbol_metrics", mapOf(
                            "frameId" to rxFrameId,
                            "frameIndex" to decoder.completedFrames.toString(),
                            "sessionId" to diagnosticSessionId,
                            "frameStartedAtMs" to frameStartedAtMs.toString(),
                            "frameCompletedAtMs" to frameCompletedAtMs.toString(),
                            "elapsedSessionMs" to (frameCompletedAtMs - receiveSessionStartedAtMs).toString(),
                            "direction" to "RX",
                            "firstBin" to (decoder.lastDecodedFirstBin?.toString() ?: "unknown"),
                            "symbolIndex" to symbol.symbolIndex.toString(),
                            "symbolOffsetSamples" to symbol.offsetSamples.toString(),
                            "totalSubcarriers" to symbol.carriers.size.toString(),
                            "usedSubcarriers" to symbol.carriers.count { it.status == "used" && decoder.lastSubcarrierDecodeSucceeded }.toString(),
                            "skippedSubcarriers" to symbol.carriers.count { it.status == "skipped" && decoder.lastSubcarrierDecodeSucceeded }.toString(),
                            "candidateSubcarriers" to if (decoder.lastSubcarrierDecodeSucceeded) "0" else decoder.lastAttemptedSubcarrierIndices.size.toString(),
                            "carrierMetrics" to carrierRows
                        )))
                    }
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_subcarrier_frame_summary", mapOf(
                        "frameId" to rxFrameId,
                        "frameIndex" to decoder.completedFrames.toString(),
                        "sessionId" to diagnosticSessionId,
                        "frameStartedAtMs" to frameStartedAtMs.toString(),
                        "frameCompletedAtMs" to frameCompletedAtMs.toString(),
                        "elapsedSessionMs" to (frameCompletedAtMs - receiveSessionStartedAtMs).toString(),
                        "direction" to "RX",
                        "result" to if (decoded != null) "success" else "failure",
                        "failureReason" to (decoder.lastDecodeFailureReason ?: "none"),
                        "firstBin" to (decoder.lastDecodedFirstBin?.toString() ?: "unknown"),
                        "symbolCount" to symbolHistory.size.toString(),
                        "totalSubcarriers" to DmtOfdmCodec.SUBCARRIER_COUNT.toString(),
                        "usedSubcarriers" to decoder.lastDiagnosticSubcarrierIndices.size.toString(),
                        "candidateSubcarriers" to decoder.lastAttemptedSubcarrierIndices.size.toString()
                    )))
                    val subcarrierStatus = (0 until DmtOfdmCodec.SUBCARRIER_COUNT).map { index ->
                        when {
                            decoder.lastSubcarrierDecodeSucceeded ->
                                if (index in decoder.lastDiagnosticSubcarrierIndices) "used" else "skipped"
                            index in decoder.lastAttemptedSubcarrierIndices -> "candidate"
                            else -> "not_decoded"
                        }
                    }
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_subcarrier_frame_metrics", mapOf(
                        "frameId" to rxFrameId,
                        "subcarrierNumbers" to (1..DmtOfdmCodec.SUBCARRIER_COUNT).joinToString(","),
                        "qualityMetric" to "normalized_channel_gain_to_median",
                        "quality" to (decoder.lastSubcarrierQuality.takeIf {
                            it.size == DmtOfdmCodec.SUBCARRIER_COUNT
                        }?.joinToString(",") { "%.6f".format(java.util.Locale.US, it) } ?: "unavailable"),
                        "channelGains" to (estimate?.gains?.joinToString(",") {
                            "%.6f".format(java.util.Locale.US, it)
                        } ?: "unavailable"),
                        "status" to subcarrierStatus.joinToString(","),
                        "attemptedSubcarriers" to decoder.lastAttemptedSubcarrierIndices.size.toString(),
                        "decodeResult" to if (decoded != null) "success" else "failure",
                        "firstBin" to (decoder.lastDecodedFirstBin?.toString() ?: "unknown"),
                        "peerNodeId" to (protocol.peerNodeId ?: "none"),
                        "sessionId" to (protocol.sessionId ?: "none"),
                        "protocolState" to protocol.state.name
                    )))
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_frame_decode_result", mapOf(
                        "frameId" to rxFrameId,
                        "result" to if (decoded != null) "success" else "failure",
                        "reason" to (decoder.lastDecodeFailureReason ?: "none"),
                        "captureSamples" to decoder.lastFrameSampleCount.toString(),
                        "captureDurationMs" to (decoder.lastFrameSampleCount * 1_000L / SAMPLE_RATE).toString(),
                        "profileCandidates" to decoder.lastDecodeProfileCount.toString(),
                        "selectedSubcarriers" to decoder.lastDiagnosticSubcarrierIndices.size.toString(),
                        "decodedPayloadBytes" to (decoder.lastDecodedPayloadBytes?.toString() ?: "none"),
                        "payloadLength" to (decoder.lastDecodePayloadLength?.toString() ?: "unknown"),
                        "availableSymbols" to decoder.lastDecodeAvailableSymbols.toString(),
                        "requiredSymbols" to (decoder.lastDecodeRequiredSymbols?.toString() ?: "unknown"),
                        "preambleOffsetSamples" to (decoder.lastPreambleOffsetSamples?.toString() ?: "unknown"),
                        "preambleCorrelation" to metric(decoder.lastPreambleCorrelation),
                        "estimatedCfoHz" to metric(decoder.lastEstimatedCfoHz),
                        "pilotPhaseDeltaRadians" to metric(decoder.lastPilotPhaseDeltaRadians),
                        "pilotPhaseSpreadRadians" to metric(decoder.lastPilotPhaseSpreadRadians),
                        "pilotGainDeltaDb" to metric(decoder.lastPilotGainDeltaDb),
                        "firstDataPhaseErrorRadians" to metric(decoder.lastFirstDataPhaseErrorRadians),
                        "lastDataPhaseErrorRadians" to metric(decoder.lastLastDataPhaseErrorRadians),
                        "maxDataPhaseErrorRadians" to metric(decoder.lastMaxDataPhaseErrorRadians),
                        "clippedSamples" to decoder.lastFrameClippedSamples.toString(),
                        "frameRmsDbfs" to (decoder.lastFrameRmsDbfs?.let {
                            "%.1f".format(java.util.Locale.US, it)
                        } ?: "unknown"),
                        "activeSubcarriers" to (estimate?.activeSubcarriers?.toString() ?: "unknown"),
                        "estimatedSnrDb" to (estimate?.estimatedSnrDb?.let {
                            "%.1f".format(java.util.Locale.US, it)
                        } ?: "unknown"),
                        "peerNodeId" to (protocol.peerNodeId ?: "none"),
                        "sessionId" to (protocol.sessionId ?: "none"),
                        "protocolState" to protocol.state.name
                    )))
                    if (decoded == null && estimate != null) {
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_frame_decode_failed", mapOf(
                            "reason" to (decoder.lastDecodeFailureReason ?: "unknown"),
                            "captureSamples" to decoder.lastFrameSampleCount.toString(),
                            "captureDurationMs" to (decoder.lastFrameSampleCount * 1_000L / SAMPLE_RATE).toString(),
                            "profileCandidates" to decoder.lastDecodeProfileCount.toString(),
                            "selectedSubcarriers" to activeDmtProfile.indices.size.toString(),
                            "decodedPayloadBytes" to "none",
                            "payloadLength" to (decoder.lastDecodePayloadLength?.toString() ?: "unknown"),
                            "availableSymbols" to decoder.lastDecodeAvailableSymbols.toString(),
                            "frameRmsDbfs" to (decoder.lastFrameRmsDbfs?.let {
                                "%.1f".format(java.util.Locale.US, it)
                            } ?: "unknown"),
                            "activeSubcarriers" to estimate.activeSubcarriers.toString(),
                            "estimatedSnrDb" to "%.1f".format(java.util.Locale.US, estimate.estimatedSnrDb),
                            "peerNodeId" to (protocol.peerNodeId ?: "none"),
                            "sessionId" to (protocol.sessionId ?: "none"),
                            "protocolState" to protocol.state.name
                        )))
                    }
                    if (estimate != null) {
                        decoder.lastFrameRmsDbfs?.let { level ->
                            lastReceiveLevelDbfs = level
                            events.emit(AdapterEvent.Diagnostic("audio_dmt_auto_gain_rx_measured", mapOf(
                                "rxLevelDbfs" to "%.1f".format(java.util.Locale.US, level),
                                "rxGain" to "%.3f".format(java.util.Locale.US, decoder.currentReceiveGain),
                                "txGain" to "%.3f".format(java.util.Locale.US, autoGainController.transmitGain)
                            )))
                        }
                        val channelUsable = AcousticChannelHealthPolicy.isUsable(
                            activeSubcarriers = estimate.activeSubcarriers,
                            totalSubcarriers = estimate.totalSubcarriers,
                            estimatedSnrDb = estimate.estimatedSnrDb,
                            medianGain = estimate.medianGain
                        )
                        val protocolState = protocolV2.snapshot()
                        if (!channelUsable &&
                            protocolState.state == AcousticProtocolV2StateMachine.State.CONNECTED &&
                            channelTrainingFinalized
                        ) {
                            markConnectionRetraining()
                        }
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_trained", mapOf(
                            "activeSubcarriers" to estimate.activeSubcarriers.toString(),
                            "totalSubcarriers" to estimate.totalSubcarriers.toString(),
                            "estimatedSnrDb" to "%.1f".format(java.util.Locale.US, estimate.estimatedSnrDb),
                            "medianGain" to "%.4f".format(java.util.Locale.US, estimate.medianGain),
                            "connectionState" to protocolV2.snapshot().state.name
                        )))
                    }
                }
                if (monitoringEnabled) {
                    monitorSamples = appendMonitorSamples(monitorSamples, block, count)
                    val now = System.nanoTime()
                    if (now - lastMonitorAt >= MONITOR_INTERVAL_NS) {
                        val snapshot = buildSnapshot(monitorSamples)
                        if (snapshots.tryEmit(snapshot)) {
                            monitorSnapshotCount++
                            if (monitorSnapshotCount % 30L == 0L) {
                                events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_monitor_snapshots_emitted", mapOf(
                                    "count" to monitorSnapshotCount.toString(),
                                    "levelDbfs" to "%.1f".format(java.util.Locale.US, snapshot.levelDb),
                                    "sampleRate" to snapshot.sampleRate.toString()
                                )))
                            }
                        } else {
                            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_monitor_snapshot_dropped", mapOf(
                                "count" to monitorSnapshotCount.toString()
                            )))
                        }
                        monitorSamples = ShortArray(0)
                        lastMonitorAt = now
                    }
                }
                if (decoded != null) {
                    val surveyMessage = if (channelSurveyActive) AcousticChannelSurveyCodec.decode(decoded) else null
                    if (channelSurveyActive) {
                        if (surveyMessage != null) {
                            channelSurveyInbound.trySend(ChannelSurveyInbound(
                                message = surveyMessage,
                                decodedFirstBin = decoder.lastDecodedFirstBin,
                                estimate = decoder.lastChannelEstimate,
                                frameRmsDbfs = decoder.lastFrameRmsDbfs,
                                receiveGain = decoder.lastFrameReceiveGain
                            ))
                        } else {
                            // The survey owns its control frames exclusively, but the
                            // ordinary digital Roger marker may trail CONNECT_CONFIRM_ACK
                            // into CHANNEL_SURVEY. Route that one protocol frame through
                            // the normal dispatcher so handlePacket() closes the peer turn.
                            val marked = AcousticTurnMarkerCodec.unwrap(decoded)
                            if (marked?.type == PACKET_ROGER_BEEP) {
                                val queued = packetDispatcher?.offer(
                                    ReceivedAudioPacket(decoded.copyOf(), decoder.lastChannelEstimate, decoder.lastCompletedFrameStartedAtMs)
                                ) == true
                                events.tryEmit(AdapterEvent.Diagnostic(
                                    if (queued) "audio_dmt_channel_survey_roger_beep_routed"
                                    else "audio_dmt_channel_survey_roger_beep_route_rejected",
                                    mapOf(
                                        "bytes" to decoded.size.toString(),
                                        "queued" to queued.toString(),
                                        "protocolState" to protocolV2.snapshot().state.name
                                    )
                                ))
                            } else {
                                events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_ignored_non_survey_frame", mapOf(
                                    "bytes" to decoded.size.toString(),
                                    "firstBin" to (decoder.lastDecodedFirstBin?.toString() ?: "unknown")
                                )))
                            }
                        }
                    } else {
                        val queued = packetDispatcher?.offer(
                            ReceivedAudioPacket(decoded.copyOf(), decoder.lastChannelEstimate, decoder.lastCompletedFrameStartedAtMs)
                        ) == true
                        if (!queued) {
                            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_packet_dispatch_rejected", mapOf(
                                "reason" to "dispatcher_unavailable_or_closed",
                                "bytes" to decoded.size.toString()
                            )))
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_receiver_failed", mapOf("reason" to error.javaClass.simpleName)))
            events.emit(AdapterEvent.Diagnostic("audio_dmt_receiver_failed", mapOf("reason" to error.javaClass.simpleName)))
        } finally {
            runCatching { input.stop() }
            runCatching { input.release() }
            if (recording === input) recording = null
            events.emit(AdapterEvent.Diagnostic("audio_dmt_receiver_stopped"))
        }
    }

    private fun randomBeaconIntervalMs(): Long {
        val settings = settingsProvider().normalized()
        val fromMs = kotlin.math.round(settings.beaconIntervalFromSeconds * 1_000.0).toLong()
        val toMs = kotlin.math.round(settings.beaconIntervalToSeconds * 1_000.0).toLong()
        return if (fromMs == toMs) fromMs else Random.nextLong(fromMs, toMs + 1L)
    }

    private fun startDiscoveryLoop(activeScope: CoroutineScope) {
        if (!AcousticReceiverReadinessPolicy.shouldStartDiscovery(
                receiverRequested, receiverJob?.isActive == true, isReceiverRunning()
            )
        ) {
            events.tryEmit(AdapterEvent.Diagnostic("acoustic_discovery_start_blocked", mapOf(
                "reason" to "receiver_not_ready",
                "receiverRequested" to receiverRequested.toString(),
                "receiverJobActive" to (receiverJob?.isActive == true).toString(),
                "recordingState" to (recording?.isRecording?.toString() ?: "none")
            )))
            return
        }
        if (channelSurveyActive) {
            events.tryEmit(AdapterEvent.Diagnostic("acoustic_discovery_start_blocked", mapOf(
                "reason" to "channel_survey_exclusive"
            )))
            return
        }
        if (discoveryBeaconProvider == null || discoveryJob?.isActive == true) return
        events.tryEmit(AdapterEvent.Diagnostic("acoustic_discovery_started", mapOf(
            "state" to protocolV2.snapshot().state.name
        )))
        discoveryJob = activeScope.launch {
            events.tryEmit(AdapterEvent.Diagnostic("acoustic_beacon_started", mapOf(
                "mode" to "randomized_bursts",
                "intervalMinMs" to kotlin.math.round(settingsProvider().beaconIntervalFromSeconds * 1_000.0).toLong().toString(),
                "intervalMaxMs" to kotlin.math.round(settingsProvider().beaconIntervalToSeconds * 1_000.0).toLong().toString()
            )))
            delay(DISCOVERY_INITIAL_DELAY_MS + Random.nextLong(DISCOVERY_INITIAL_JITTER_MS))
            var activeSettings = settingsProvider().normalized()
            var nextBeaconAtMs = System.currentTimeMillis() + randomBeaconIntervalMs()
            while (isActive && settingsProvider().enabled && !channelSurveyActive) {
                if (!AcousticReceiverReadinessPolicy.shouldStartDiscovery(
                        receiverRequested, receiverJob?.isActive == true, isReceiverRunning()
                    )
                ) {
                    events.emit(AdapterEvent.Diagnostic("acoustic_discovery_stopped_rx_not_ready", mapOf(
                        "receiverRequested" to receiverRequested.toString(),
                        "receiverJobActive" to (receiverJob?.isActive == true).toString(),
                        "recordingState" to (recording?.isRecording?.toString() ?: "none")
                    )))
                    scheduleReceiverRecovery()
                    return@launch
                }
                val latestSettings = settingsProvider().normalized()
                if (latestSettings.beaconIntervalFromSeconds != activeSettings.beaconIntervalFromSeconds ||
                    latestSettings.beaconIntervalToSeconds != activeSettings.beaconIntervalToSeconds
                ) {
                    activeSettings = latestSettings
                    nextBeaconAtMs = System.currentTimeMillis() + randomBeaconIntervalMs()
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_beacon_interval_applied", mapOf(
                        "fromMs" to kotlin.math.round(activeSettings.beaconIntervalFromSeconds * 1_000.0).toLong().toString(),
                        "toMs" to kotlin.math.round(activeSettings.beaconIntervalToSeconds * 1_000.0).toLong().toString()
                    )))
                }
                if (System.currentTimeMillis() >= nextBeaconAtMs) {
                    if (!channelSurveyActive &&
                        protocolV2.snapshot().state == AcousticProtocolV2StateMachine.State.DISCOVERY
                    ) {
                        val payload = runCatching { discoveryBeaconProvider.invoke() }.getOrNull()
                        if (payload != null && payload.isNotEmpty() && payload.size <= MAX_CALLSIGN_BYTES) {
                            events.emit(AdapterEvent.Diagnostic("audio_dmt_callsign_transmit_started", mapOf(
                                "bytes" to payload.size.toString()
                            )))
                            val result = runCatching {
                                transmitPacket(
                                    AcousticTurnMarkerCodec.wrap(PACKET_CALLSIGN, payload),
                                    "CALLSIGN-${System.currentTimeMillis()}"
                                )
                            }.exceptionOrNull()
                            events.emit(AdapterEvent.Diagnostic(
                                if (result == null) "audio_dmt_callsign_transmitted" else "audio_dmt_callsign_transmit_failed",
                                mapOf(
                                    "bytes" to payload.size.toString(),
                                    "reason" to (result?.javaClass?.simpleName ?: "none")
                                )
                            ))
                        }
                    }
                    nextBeaconAtMs = System.currentTimeMillis() + randomBeaconIntervalMs()
                }
                delay(50L)
            }
        }
    }

    private fun stopDiscoveryBeacon(reason: String) {
        val job = discoveryJob
        if (job != null) {
            discoveryJob = null
            job.cancel()
        }
        events.tryEmit(AdapterEvent.Diagnostic("acoustic_beacon_stopped", mapOf(
            "reason" to reason,
            "state" to protocolV2.snapshot().state.name
        )))
    }

    private fun reportPeerProtocolState(
        state: AcousticProtocolV2StateMachine.State,
        source: String,
        authenticated: Boolean = false
    ) {
        val snapshot = protocolV2.snapshot()
        events.tryEmit(AdapterEvent.Diagnostic(
            if (authenticated) "acoustic_peer_state_confirmed" else "acoustic_peer_state_observed",
            mapOf(
                "state" to state.name,
                "source" to source,
                "peerNodeId" to (snapshot.peerNodeId ?: ""),
                "sessionId" to (snapshot.sessionId ?: "")
            )
        ))
    }

    private fun restartDiscoveryAfterRecovery(reason: String = "protocol_recovery") {
        if (channelSurveyActive) {
            events.tryEmit(AdapterEvent.Diagnostic("acoustic_discovery_restart_deferred", mapOf(
                "reason" to "channel_survey_exclusive",
                "trigger" to reason
            )))
            return
        }
        val state = protocolV2.snapshot().state
        if (state == AcousticProtocolV2StateMachine.State.RECOVERY ||
            state == AcousticProtocolV2StateMachine.State.DISCONNECTED
        ) protocolV2.startDiscovery()
        discoveredPeers.clear()
        lastPeerPacketReceivedAtMs = 0L
        lastPeerRogerBeepReceivedAtMs = 0L
        lastPeerRogerAudioDetectedAtMs = 0L
        lastPeerEndToneReceivedAtMs = 0L
        lastPeerPacketRequiresRogerBeep = false
        if (receiverJob?.isActive == true && isReceiverRunning()) scope?.let(::startDiscoveryLoop)
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_discovery_restarted", mapOf(
            "reason" to reason, "state" to protocolV2.snapshot().state.name
        )))
    }

    private suspend fun handlePacket(
        packet: ByteArray,
        channelEstimate: DmtOfdmCodec.ChannelEstimate? = null,
        frameStartedAtMs: Long = System.currentTimeMillis()
    ) {
        val marked = AcousticTurnMarkerCodec.unwrap(packet)
        if (marked == null) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_turn_marker_rejected", mapOf(
                "reason" to "missing_or_invalid_start_end_marker",
                "bytes" to packet.size.toString()
            )))
            return
        }
        events.emit(AdapterEvent.Diagnostic("audio_dmt_turn_end_received", mapOf(
            "packetType" to marked.type.toString()
        )))
        if (marked.type !in setOf(PACKET_CALLSIGN, PACKET_ROGER_BEEP, PACKET_TDD_POLL)) {
            lastPeerPacketReceivedAtMs = frameStartedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
            lastPeerPacketRequiresRogerBeep = marked.rogerBeepRequired
            events.emit(AdapterEvent.Diagnostic("audio_dmt_peer_turn_end_observed", mapOf(
                "rogerBeepRequired" to marked.rogerBeepRequired.toString(),
                "packetType" to marked.type.toString(),
                "frameStartedAtMs" to lastPeerPacketReceivedAtMs.toString(),
                "decodedAtMs" to System.currentTimeMillis().toString()
            )))
        }
        when (marked.type) {
            PACKET_ROGER_BEEP -> {
                if (!marked.payload.contentEquals(ROGER_BEEP_MAGIC)) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_roger_beep_rejected", mapOf("reason" to "invalid_marker")))
                    return
                }
                lastPeerRogerBeepReceivedAtMs = System.currentTimeMillis()
                events.emit(AdapterEvent.Diagnostic("audio_dmt_roger_beep_received", mapOf(
                    "peerNodeId" to (tddPeerNodeId ?: "unbound"),
                    "waitMs" to (lastPeerRogerBeepReceivedAtMs - lastPeerPacketReceivedAtMs).coerceAtLeast(0L).toString(),
                    "protocolState" to protocolV2.snapshot().state.name
                )))
            }
            PACKET_CALLSIGN -> {
                val callsign = AcousticCallsignCodec.decode(marked.payload)
                if (callsign == null || callsign.nodeId == localNodeId) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_callsign_rejected", mapOf(
                        "reason" to if (callsign == null) "invalid_callsign" else "self_callsign"
                    )))
                    return
                }
                discoveredPeers[callsign.nodeId] = System.currentTimeMillis() + DISCOVERY_BEACON_TTL_MS
                runCatching { AcousticRendezvousPolicy.selectNodeIds(localNodeId, callsign.nodeId) }
                    .getOrElse { return }
                val current = protocolV2.snapshot()
                if (current.state == AcousticProtocolV2StateMachine.State.DISCOVERY) {
                    stopDiscoveryBeacon("callsign_detected")
                    protocolV2.onCallsignDetected(callsign.nodeId)
                    events.emit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
                        "state" to AcousticProtocolV2StateMachine.State.RENDEZVOUS.name,
                        "peerNodeId" to callsign.nodeId
                    )))
                    events.emit(AdapterEvent.Diagnostic("acoustic_callsign_detected", mapOf(
                        "peerNodeId" to callsign.nodeId,
                        "localAction" to "initiate_rendezvous"
                    )))
                } else if (current.state != AcousticProtocolV2StateMachine.State.RENDEZVOUS ||
                    current.peerNodeId != callsign.nodeId
                ) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_callsign_ignored", mapOf(
                        "reason" to "v2_session_already_selected",
                        "state" to current.state.name,
                        "peerNodeId" to callsign.nodeId
                    )))
                    return
                }
                events.emit(AdapterEvent.Diagnostic("audio_dmt_callsign_received", mapOf(
                    "peerNodeId" to callsign.nodeId,
                    "role" to (protocolV2.snapshot().role?.name ?: "INITIATOR"),
                    "state" to protocolV2.snapshot().state.name,
                    "payloadBytes" to marked.payload.size.toString()
                )))
                if (current.state == AcousticProtocolV2StateMachine.State.DISCOVERY ||
                    protocolV2.snapshot().sessionId == null
                ) {
                    val sessionId = AcousticRendezvousCodec.newSessionId()
                    protocolV2.selectRoles(
                        localNodeId, callsign.nodeId, sessionId,
                        preferredRole = AcousticRendezvousPolicy.Role.INITIATOR
                    )
                    rendezvousAttemptJob?.cancel()
                    rendezvousAttemptJob = scope?.launch { runInitiatorRendezvous(callsign.nodeId, sessionId) }
                }
            }
            PACKET_CONNECT_REQUEST, PACKET_CONNECT_ACCEPT, PACKET_CONNECT_CONFIRM, PACKET_CONNECT_CONFIRM_ACK ->
                handleRendezvousControl(marked.type, marked.payload)
            PACKET_TRAINING_PROBE, PACKET_TRAINING_REPORT, PACKET_TRAINING_ACK ->
                handleTrainingControl(marked.type, marked.payload, channelEstimate)
            PACKET_IDENTITY_EXCHANGE -> {
                // KEY_OFFER/KEY_ACK handlers may transmit a reply. transmitPacket waits for
                // a physical end-of-turn frequency (END or either Roger tone); doing that on
                // the single packet-dispatch worker can deadlock tone delivery behind this
                // handler. Run protocol work independently and keep inbound identity messages
                // ordered without holding up subsequent physical-layer packets.
                val inboundScope = scope
                if (inboundScope == null) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_identity_dispatch_rejected", mapOf(
                        "reason" to "adapter_scope_unavailable"
                    )))
                } else {
                    inboundScope.launch {
                        identityInboundMutex.withLock {
                            try {
                                handleIdentityControl(marked.payload)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                events.emit(AdapterEvent.Diagnostic("audio_dmt_identity_dispatch_failed", mapOf(
                                    "reason" to error.javaClass.simpleName,
                                    "message" to (error.message ?: "").take(240)
                                )))
                            }
                        }
                    }
                }
            }
            PACKET_TDD_POLL -> {
                val poll = decodeAuthenticatedTddControl(marked.payload, acknowledgement = false)
                val rejection = AcousticTddPollValidator.pollRejectionReason(
                    poll = poll,
                    expectedPeerNodeId = framePeerForTdd(),
                    localNodeId = localNodeId,
                    lastReceivedSequence = lastReceivedTddPollSequence
                )
                if (rejection != null) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_poll_rejected", mapOf(
                        "reason" to rejection,
                        "senderNodeId" to (poll?.senderNodeId ?: "unknown"),
                        "sequence" to (poll?.sequence?.toString() ?: "unknown"),
                        "expectedPeerNodeId" to (framePeerForTdd() ?: "none")
                    )))
                    return
                }
                val acceptedPoll = requireNotNull(poll)
                var boundaryReady = peerTurnBoundaryReady()
                val boundaryPacketAtMs = lastPeerPacketReceivedAtMs
                val boundaryRogerAudioAtMs = lastPeerRogerAudioDetectedAtMs
                val boundaryEndToneAtMs = lastPeerEndToneReceivedAtMs
                if (!boundaryReady && AcousticTurnBoundaryPolicy.hasCompletionSignal(
                        boundaryPacketAtMs, boundaryEndToneAtMs, boundaryRogerAudioAtMs
                    )
                ) {
                    // END or either Roger frequency is sufficient. Keep the guard
                    // anchored to the latest successfully detected component.
                    while (!boundaryReady && lastPeerPacketReceivedAtMs == boundaryPacketAtMs &&
                        AcousticTurnBoundaryPolicy.hasCompletionSignal(
                            boundaryPacketAtMs, lastPeerEndToneReceivedAtMs, lastPeerRogerAudioDetectedAtMs
                        )
                    ) {
                        val guardRemainingMs = AcousticTurnBoundaryPolicy.guardRemainingMs(
                            boundaryPacketAtMs, lastPeerEndToneReceivedAtMs,
                            lastPeerRogerAudioDetectedAtMs, System.currentTimeMillis(),
                            AcousticControlToneCodec.RX_GUARD_MS.toLong()
                        )
                        if (guardRemainingMs > 0L) {
                            events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_poll_waiting_rx_guard", mapOf(
                                "sequence" to acceptedPoll.sequence.toString(),
                                "guardRemainingMs" to guardRemainingMs.toString(),
                                "endToneAtMs" to lastPeerEndToneReceivedAtMs.toString(),
                                "rogerAudioAtMs" to lastPeerRogerAudioDetectedAtMs.toString()
                            )))
                            delay(guardRemainingMs)
                        }
                        boundaryReady = lastPeerPacketReceivedAtMs == boundaryPacketAtMs &&
                            peerTurnBoundaryReady()
                    }
                }
                if (!boundaryReady) {
                    val boundaryNowMs = System.currentTimeMillis()
                    val hasSignal = AcousticTurnBoundaryPolicy.hasCompletionSignal(
                        lastPeerPacketReceivedAtMs, lastPeerEndToneReceivedAtMs, lastPeerRogerAudioDetectedAtMs
                    )
                    val reason = if (!hasSignal) "turn_signal_not_detected" else "turn_signal_rx_guard_not_elapsed"
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_poll_rejected", mapOf(
                        "reason" to reason,
                        "rogerBeepRequired" to lastPeerPacketRequiresRogerBeep.toString(),
                        "packetAtMs" to lastPeerPacketReceivedAtMs.toString(),
                        "rogerMarkerAtMs" to lastPeerRogerBeepReceivedAtMs.toString(),
                        "rogerAudioAtMs" to lastPeerRogerAudioDetectedAtMs.toString(),
                        "endToneAtMs" to lastPeerEndToneReceivedAtMs.toString(),
                        "nowMs" to boundaryNowMs.toString()
                    )))
                    return
                }
                events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_poll_received", mapOf(
                    "peerNodeId" to acceptedPoll.senderNodeId,
                    "sequence" to acceptedPoll.sequence.toString(),
                    "pendingSends" to tddAdmissionGate.pendingSendCount.toString()
                )))
                lastReceivedTddPollSequence = acceptedPoll.sequence
                when (val admission = tddAdmissionGate.reservePollResponse()) {
                    AcousticTddAdmissionGate.PollDecision.GrantPendingSend -> {
                        scope?.launch {
                            // The MASTER needs time to restart AudioRecord after its POLL TX.
                            // Granting immediately can make the SLAVE start TX while MASTER RX is still down.
                            delay(AcousticTddTiming.PEER_TURN_GUARD_MS)
                            if (lastReceivedTddPollSequence == acceptedPoll.sequence && tddPeerNodeId == acceptedPoll.senderNodeId) {
                                tddGrant.trySend(acceptedPoll.sequence)
                                events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_grant_received", mapOf(
                                    "peerNodeId" to acceptedPoll.senderNodeId,
                                    "sequence" to acceptedPoll.sequence.toString(),
                                    "guardMs" to AcousticTddTiming.PEER_TURN_GUARD_MS.toString()
                                )))
                            }
                        }
                    }
                    is AcousticTddAdmissionGate.PollDecision.ReserveAck -> {
                        val reservation = admission.reservation
                        val ackScope = scope
                        if (ackScope == null) {
                            tddAdmissionGate.releaseAck(reservation)
                        } else {
                            ackScope.launch {
                                try {
                                    delay(AcousticTddTiming.PEER_TURN_GUARD_MS)
                                    if (lastReceivedTddPollSequence != acceptedPoll.sequence ||
                                        tddPeerNodeId != acceptedPoll.senderNodeId
                                    ) return@launch
                                    transmitPacket(
                                        encodeAuthenticatedTddAck(acceptedPoll),
                                        "TDD-ACK-${acceptedPoll.sequence}",
                                        tddControl = true
                                    )
                                } finally {
                                    // Release queued data senders only after the ACK has completed
                                    // (or definitively failed), never before it owns the turn.
                                    tddAdmissionGate.releaseAck(reservation)
                                }
                            }
                        }
                    }
                    AcousticTddAdmissionGate.PollDecision.AckAlreadyReserved -> {
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_ack_already_reserved", mapOf(
                            "sequence" to acceptedPoll.sequence.toString()
                        )))
                    }
                }
            }
            PACKET_TDD_ACK -> {
                val ack = decodeAuthenticatedTddControl(marked.payload, acknowledgement = true)
                val activeSequence = tddPollTracker.awaitingSequence()
                val rejection = AcousticTddPollValidator.ackRejectionReason(
                    ack = ack,
                    expectedPeerNodeId = framePeerForTdd(),
                    localNodeId = localNodeId,
                    activeSequence = activeSequence
                )
                if (rejection != null) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_ack_rejected", mapOf(
                        "reason" to rejection,
                        "senderNodeId" to (ack?.senderNodeId ?: "unknown"),
                        "sequence" to (ack?.sequence?.toString() ?: "unknown"),
                        "awaitingSequence" to (activeSequence?.toString() ?: "none")
                    )))
                    return
                }
                val acceptedAck = requireNotNull(ack)
                events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_ack_received", mapOf(
                    "peerNodeId" to acceptedAck.senderNodeId, "sequence" to acceptedAck.sequence.toString()
                )))
                if (activeSequence != null) {
                    scheduleTddResponseCompletion(
                        acceptedAck.senderNodeId, activeSequence, "TDD_ACK"
                    )
                }
            }
            PACKET_DATA -> {
                val frame = AcousticUtFrameCodec.decode(marked.payload)
                if (frame.recipientNodeId != localNodeId || frame.senderNodeId == localNodeId) return
                val activeSequence = tddPollTracker.awaitingSequence()
                if (frame.senderNodeId == tddPeerNodeId && localNodeId < frame.senderNodeId &&
                    activeSequence != null
                ) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_data_response_received", mapOf(
                        "peerNodeId" to frame.senderNodeId,
                        "activeSequence" to activeSequence.toString()
                    )))
                    scheduleTddResponseCompletion(frame.senderNodeId, activeSequence, "DATA")
                }
                val endpoint = AdapterEndpoint(ADAPTER_ID, frame.senderNodeId, frame.senderNodeId)
                events.emit(AdapterEvent.IncomingFrame(endpoint, frame))
                events.emit(AdapterEvent.Diagnostic("audio_dmt_frame_received", mapOf(
                    "frameId" to frame.frameId, "bytes" to frame.payload.size.toString()
                )))
            }
            PACKET_ROGER -> {
                val input = DataInputStream(ByteArrayInputStream(marked.payload))
                val frameId = input.readUTF()
                val senderNodeId = input.readUTF()
                val recipientNodeId = input.readUTF()
                val level = AdapterAcknowledgementLevel.valueOf(input.readUTF())
                if (senderNodeId == recipientNodeId || recipientNodeId != localNodeId || input.available() != 0) return
                val activeSequence = tddPollTracker.awaitingSequence()
                if (senderNodeId == tddPeerNodeId && localNodeId < senderNodeId &&
                    activeSequence != null
                ) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_roger_response_received", mapOf(
                        "peerNodeId" to senderNodeId,
                        "activeSequence" to activeSequence.toString()
                    )))
                    scheduleTddResponseCompletion(senderNodeId, activeSequence, "ROGER")
                }
                events.emit(AdapterEvent.ReceiptObserved(frameId, level))
                events.emit(AdapterEvent.Diagnostic("audio_dmt_roger_received", mapOf(
                    "frameId" to frameId, "senderNodeId" to senderNodeId
                )))
            }
            else -> events.emit(AdapterEvent.Diagnostic("audio_dmt_unknown_packet_type"))
        }
    }

    private suspend fun runInitiatorRendezvous(peerNodeId: String, sessionId: String) {
        val arbitrationDelay = AcousticRendezvousPolicy.initialRequestArbitrationDelayMs(localNodeId, peerNodeId)
        if (arbitrationDelay > 0L) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_arbitration_wait", mapOf(
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId,
                "delayMs" to arbitrationDelay.toString(),
                "winnerNodeId" to minOf(localNodeId, peerNodeId)
            )))
            delay(arbitrationDelay)
            val afterArbitration = protocolV2.snapshot()
            if (afterArbitration.state != AcousticProtocolV2StateMachine.State.RENDEZVOUS ||
                afterArbitration.peerNodeId != peerNodeId || afterArbitration.sessionId != sessionId ||
                afterArbitration.role != AcousticRendezvousPolicy.Role.INITIATOR
            ) return
        }

        // A request is a complete half-duplex turn. Do not start another one
        // until the responder has had time to receive it, send ACCEPT and its
        // Roger Beep, and the local receiver has had a full response window.
        val acceptSignal = CompletableDeferred<Unit>()
        rendezvousAcceptSessionId = sessionId
        rendezvousAcceptSignal = acceptSignal
        events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_accept_waiter_armed", mapOf(
            "peerNodeId" to peerNodeId,
            "sessionId" to sessionId,
            "responseTimeoutMs" to RENDEZVOUS_ACCEPT_RESPONSE_TIMEOUT_MS.toString()
        )))
        try {
            repeat(RENDEZVOUS_MAX_ATTEMPTS) { attempt ->
                val snapshot = protocolV2.snapshot()
                if (snapshot.state != AcousticProtocolV2StateMachine.State.RENDEZVOUS ||
                    snapshot.peerNodeId != peerNodeId || snapshot.sessionId != sessionId ||
                    snapshot.role != AcousticRendezvousPolicy.Role.INITIATOR
                ) return
                val message = AcousticRendezvousCodec.Message(
                    AcousticRendezvousCodec.Type.CONNECT_REQUEST, localNodeId, peerNodeId, sessionId
                )
                try {
                    transmitPacket(
                        AcousticTurnMarkerCodec.wrap(PACKET_CONNECT_REQUEST, AcousticRendezvousCodec.encode(message)),
                        "RENDEZVOUS-REQUEST-" + sessionId + "-" + (attempt + 1)
                    )
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_request_sent", mapOf(
                        "peerNodeId" to peerNodeId, "sessionId" to sessionId,
                        "attempt" to (attempt + 1).toString()
                    )))
                    events.emit(AdapterEvent.Diagnostic("acoustic_connect_request_sent", mapOf(
                        "peerNodeId" to peerNodeId, "sessionId" to sessionId,
                        "attempt" to (attempt + 1).toString()
                    )))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_request_failed", mapOf(
                        "peerNodeId" to peerNodeId, "sessionId" to sessionId,
                        "attempt" to (attempt + 1).toString(),
                        "reason" to error.javaClass.simpleName
                    )))
                }

                events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_response_window_started", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId,
                    "attempt" to (attempt + 1).toString(),
                    "timeoutMs" to RENDEZVOUS_ACCEPT_RESPONSE_TIMEOUT_MS.toString()
                )))
                val accepted = withTimeoutOrNull(RENDEZVOUS_ACCEPT_RESPONSE_TIMEOUT_MS) {
                    acceptSignal.await()
                    true
                } == true
                if (accepted) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_response_window_completed", mapOf(
                        "peerNodeId" to peerNodeId,
                        "sessionId" to sessionId,
                        "attempt" to (attempt + 1).toString()
                    )))
                    return
                }
                events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_response_window_expired", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId,
                    "attempt" to (attempt + 1).toString(),
                    "waitedMs" to RENDEZVOUS_ACCEPT_RESPONSE_TIMEOUT_MS.toString()
                )))
                if (attempt < RENDEZVOUS_MAX_ATTEMPTS - 1) delay(RENDEZVOUS_RETRY_DELAY_MS)
            }

            val snapshot = protocolV2.snapshot()
            if (snapshot.state == AcousticProtocolV2StateMachine.State.RENDEZVOUS &&
                snapshot.peerNodeId == peerNodeId && snapshot.sessionId == sessionId &&
                snapshot.role == AcousticRendezvousPolicy.Role.INITIATOR
            ) {
                events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_timeout", mapOf(
                    "peerNodeId" to peerNodeId, "sessionId" to sessionId,
                    "attempts" to RENDEZVOUS_MAX_ATTEMPTS.toString(),
                    "totalResponseWaitMs" to (RENDEZVOUS_MAX_ATTEMPTS * RENDEZVOUS_ACCEPT_RESPONSE_TIMEOUT_MS).toString()
                )))
                delay(Random.nextLong(150L, 451L))
                protocolV2.connectionLost()
                restartDiscoveryAfterRecovery()
            }
        } finally {
            if (rendezvousAcceptSessionId == sessionId) {
                rendezvousAcceptSessionId = null
                rendezvousAcceptSignal = null
            }
        }
    }

    private suspend fun handleRendezvousControl(packetType: Int, payload: ByteArray) {
        val message = AcousticRendezvousCodec.decode(payload)
        val expectedType = when (packetType) {
            PACKET_CONNECT_REQUEST -> AcousticRendezvousCodec.Type.CONNECT_REQUEST
            PACKET_CONNECT_ACCEPT -> AcousticRendezvousCodec.Type.CONNECT_ACCEPT
            PACKET_CONNECT_CONFIRM -> AcousticRendezvousCodec.Type.CONNECT_CONFIRM
            PACKET_CONNECT_CONFIRM_ACK -> AcousticRendezvousCodec.Type.CONNECT_CONFIRM_ACK
            else -> return
        }
        if (message == null || message.type != expectedType ||
            message.recipientNodeId != localNodeId || message.senderNodeId == localNodeId
        ) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_frame_rejected", mapOf(
                "reason" to "invalid_envelope_or_address", "packetType" to packetType.toString()
            )))
            return
        }
        val current = protocolV2.snapshot()
        if (message.type != AcousticRendezvousCodec.Type.CONNECT_REQUEST &&
            (discoveredPeers[message.senderNodeId] ?: 0L) <= System.currentTimeMillis()
        ) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_frame_rejected", mapOf(
                "reason" to "callsign_candidate_expired", "peerNodeId" to message.senderNodeId
            )))
            return
        }

        when (message.type) {
            AcousticRendezvousCodec.Type.CONNECT_REQUEST -> {
                // A request is sufficient to start rendezvous. In half-duplex the
                // receiver may never have heard the sender's discovery callsign.
                discoveredPeers[message.senderNodeId] = System.currentTimeMillis() + DISCOVERY_BEACON_TTL_MS
                var selected = protocolV2.snapshot()
                if (selected.state == AcousticProtocolV2StateMachine.State.DISCOVERY) {
                    stopDiscoveryBeacon("connect_request_received")
                    protocolV2.onCallsignDetected(message.senderNodeId)
                    if (!AcousticRendezvousPolicy.shouldYieldToIncomingRequest(localNodeId, message.senderNodeId)) {
                        // The lower Node ID owns the initiator role even if the
                        // higher-ID request reached it before the peer callsign.
                        val localSessionId = AcousticRendezvousCodec.newSessionId()
                        val rendezvousState = protocolV2.selectRoles(localNodeId, message.senderNodeId, localSessionId)
                        events.emit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
                            "state" to rendezvousState.state.name,
                            "peerNodeId" to message.senderNodeId,
                            "sessionId" to localSessionId,
                            "reason" to "incoming_request_tie_break_local_initiator"
                        )))
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_frame_rejected", mapOf(
                            "reason" to "simultaneous_request_tie_break_local_initiator",
                            "peerNodeId" to message.senderNodeId,
                            "incomingSessionId" to message.sessionId,
                            "localSessionId" to localSessionId
                        )))
                        rendezvousAttemptJob?.cancel()
                        rendezvousAttemptJob = scope?.launch {
                            runInitiatorRendezvous(message.senderNodeId, localSessionId)
                        }
                        return
                    }
                    protocolV2.selectRoles(
                        localNodeId, message.senderNodeId, message.sessionId,
                        preferredRole = AcousticRendezvousPolicy.Role.RESPONDER
                    )
                    events.emit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
                        "state" to AcousticProtocolV2StateMachine.State.RENDEZVOUS.name,
                        "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId
                    )))
                    rendezvousAcceptResponses = 0
                    scheduleResponderRendezvousExpiry(message.senderNodeId, message.sessionId)
                } else if (selected.peerNodeId == message.senderNodeId &&
                    selected.state == AcousticProtocolV2StateMachine.State.RENDEZVOUS &&
                    selected.role == AcousticRendezvousPolicy.Role.INITIATOR
                ) {
                    // Both heard each other. The smaller Node ID keeps INITIATOR;
                    // the larger Node ID cancels its request and yields to RESPONDER.
                    if (!AcousticRendezvousPolicy.shouldYieldToIncomingRequest(localNodeId, message.senderNodeId)) {
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_frame_rejected", mapOf(
                            "reason" to "simultaneous_request_tie_break_local_initiator",
                            "peerNodeId" to message.senderNodeId
                        )))
                        return
                    }
                    rendezvousAttemptJob?.cancel()
                    rendezvousAttemptJob = null
                    protocolV2.selectRoles(
                        localNodeId, message.senderNodeId, message.sessionId,
                        preferredRole = AcousticRendezvousPolicy.Role.RESPONDER
                    )
                    events.emit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
                        "state" to AcousticProtocolV2StateMachine.State.RENDEZVOUS.name,
                        "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId
                    )))
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_request_peer_discovered", mapOf(
                        "peerNodeId" to message.senderNodeId,
                        "state" to protocolV2.snapshot().state.name
                    )))
                    rendezvousAcceptResponses = 0
                    scheduleResponderRendezvousExpiry(message.senderNodeId, message.sessionId)
                } else if (selected.peerNodeId != message.senderNodeId ||
                    selected.state !in setOf(
                        AcousticProtocolV2StateMachine.State.RENDEZVOUS,
                        AcousticProtocolV2StateMachine.State.CHANNEL_TRAINING
                    ) || selected.role != AcousticRendezvousPolicy.Role.RESPONDER
                ) return
                selected = protocolV2.snapshot()
                if (selected.sessionId != message.sessionId) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_frame_rejected", mapOf(
                        "reason" to "session_id_conflict", "peerNodeId" to message.senderNodeId,
                        "selectedSessionId" to (selected.sessionId ?: "none"),
                        "incomingSessionId" to message.sessionId
                    )))
                    return
                }
                // Refresh on every valid duplicate REQUEST: it is evidence that
                // the initiator is still waiting for this exact session.
                scheduleResponderRendezvousExpiry(message.senderNodeId, message.sessionId)
                reportPeerProtocolState(AcousticProtocolV2StateMachine.State.RENDEZVOUS, "CONNECT_REQUEST")
                events.emit(AdapterEvent.Diagnostic("acoustic_connect_request_received", mapOf(
                    "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId
                )))
                events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_request_received", mapOf(
                    "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId
                )))
                scope?.launch {
                    rendezvousControlMutex.withLock {
                        val active = protocolV2.snapshot()
                        if (active.peerNodeId != message.senderNodeId || active.sessionId != message.sessionId ||
                            active.state !in setOf(
                                AcousticProtocolV2StateMachine.State.RENDEZVOUS,
                                AcousticProtocolV2StateMachine.State.CHANNEL_TRAINING
                            )
                        ) return@withLock
                        if (rendezvousAcceptResponses >= RENDEZVOUS_MAX_ATTEMPTS) {
                            events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_accept_rate_limited", mapOf(
                                "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId
                            )))
                            return@withLock
                        }
                        rendezvousAcceptResponses += 1
                        delay(RENDEZVOUS_RESPONSE_GUARD_MS)
                        val accept = AcousticRendezvousCodec.Message(
                            AcousticRendezvousCodec.Type.CONNECT_ACCEPT,
                            localNodeId, message.senderNodeId, message.sessionId
                        )
                        try {
                            transmitPacket(
                                AcousticTurnMarkerCodec.wrap(PACKET_CONNECT_ACCEPT, AcousticRendezvousCodec.encode(accept)),
                                "RENDEZVOUS-ACCEPT-" + message.sessionId
                            )
                            events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_accept_sent", mapOf(
                                "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId
                            )))
                            // Start the responder's CONFIRM deadline after the
                            // complete ACCEPT + Roger Beep TX, not before it.
                            scheduleResponderRendezvousExpiry(message.senderNodeId, message.sessionId)
                            events.emit(AdapterEvent.Diagnostic("acoustic_connect_accept_sent", mapOf(
                                "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId
                            )))
                        } catch (error: Exception) {
                            if (error is CancellationException) throw error
                            events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_accept_failed", mapOf(
                                "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId,
                                "reason" to error.javaClass.simpleName
                            )))
                        }
                    }
                }
            }
            AcousticRendezvousCodec.Type.CONNECT_ACCEPT -> {
                if (current.role != AcousticRendezvousPolicy.Role.INITIATOR ||
                    current.peerNodeId != message.senderNodeId || current.sessionId != message.sessionId ||
                    current.state !in setOf(
                        AcousticProtocolV2StateMachine.State.RENDEZVOUS,
                        AcousticProtocolV2StateMachine.State.CHANNEL_TRAINING
                    )
                ) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_accept_rejected", mapOf(
                        "reason" to "stale_or_unselected_session",
                        "incomingPeerNodeId" to message.senderNodeId,
                        "incomingSessionId" to message.sessionId,
                        "activePeerNodeId" to (current.peerNodeId ?: "none"),
                        "activeSessionId" to (current.sessionId ?: "none"),
                        "activeRole" to (current.role?.name ?: "none"),
                        "activeState" to current.state.name
                    )))
                    return
                }
                reportPeerProtocolState(AcousticProtocolV2StateMachine.State.RENDEZVOUS, "CONNECT_ACCEPT")
                events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_accept_received", mapOf(
                    "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId
                )))
                if (rendezvousAcceptSessionId == message.sessionId) {
                    val signaled = rendezvousAcceptSignal?.complete(Unit) == true
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_accept_waiter_signaled", mapOf(
                        "peerNodeId" to message.senderNodeId,
                        "sessionId" to message.sessionId,
                        "waiterSignaled" to signaled.toString()
                    )))
                }
                scope?.launch {
                    rendezvousControlMutex.withLock {
                        val confirmAck = CompletableDeferred<Unit>()
                        rendezvousConfirmAckSessionId = message.sessionId
                        rendezvousConfirmAckSignal = confirmAck
                        var confirmAcknowledged = false
                        try {
                            for (attempt in 0 until AcousticRendezvousConfirmPolicy.MAX_ATTEMPTS) {
                                val active = protocolV2.snapshot()
                                if (active.peerNodeId != message.senderNodeId || active.sessionId != message.sessionId ||
                                    active.state != AcousticProtocolV2StateMachine.State.RENDEZVOUS
                                ) return@withLock
                                delay(RENDEZVOUS_RESPONSE_GUARD_MS)
                                val confirm = AcousticRendezvousCodec.Message(
                                    AcousticRendezvousCodec.Type.CONNECT_CONFIRM,
                                    localNodeId, message.senderNodeId, message.sessionId
                                )
                                try {
                                    events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_confirm_tx_started", mapOf(
                                        "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId,
                                        "attempt" to (attempt + 1).toString()
                                    )))
                                    transmitPacket(
                                        AcousticTurnMarkerCodec.wrap(PACKET_CONNECT_CONFIRM, AcousticRendezvousCodec.encode(confirm)),
                                        "RENDEZVOUS-CONFIRM-" + message.sessionId
                                    )
                                    events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_confirm_tx_completed", mapOf(
                                        "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId,
                                        "attempt" to (attempt + 1).toString()
                                    )))
                                    events.emit(AdapterEvent.Diagnostic("acoustic_connect_confirm_sent", mapOf(
                                        "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId,
                                        "attempt" to (attempt + 1).toString()
                                    )))
                                    confirmAcknowledged = withTimeoutOrNull(AcousticRendezvousConfirmPolicy.ACK_TIMEOUT_MS) {
                                        confirmAck.await()
                                        true
                                    } == true
                                    if (confirmAcknowledged) break
                                    events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_confirm_ack_timeout", mapOf(
                                        "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId,
                                        "attempt" to (attempt + 1).toString(),
                                        "timeoutMs" to AcousticRendezvousConfirmPolicy.ACK_TIMEOUT_MS.toString()
                                    )))
                                } catch (error: Exception) {
                                    if (error is CancellationException) throw error
                                    events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_confirm_failed", mapOf(
                                        "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId,
                                        "attempt" to (attempt + 1).toString(),
                                        "reason" to error.javaClass.simpleName
                                    )))
                                }
                                if (AcousticRendezvousConfirmPolicy.shouldRetry(attempt, confirmAcknowledged)) {
                                    delay(RENDEZVOUS_RETRY_DELAY_MS)
                                }
                            }
                            if (confirmAcknowledged) {
                                events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_confirm_acknowledged", mapOf(
                                    "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId
                                )))
                                completeRendezvous(message.senderNodeId, message.sessionId)
                            } else {
                                events.emit(AdapterEvent.Diagnostic("acoustic_connection_failed", mapOf(
                                    "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId,
                                    "stage" to "rendezvous", "reason" to "confirm_ack_timeout"
                                )))
                                protocolV2.connectionLost()
                                delay(Random.nextLong(150L, 451L))
                                restartDiscoveryAfterRecovery()
                            }
                        } finally {
                            if (rendezvousConfirmAckSessionId == message.sessionId) {
                                rendezvousConfirmAckSessionId = null
                                rendezvousConfirmAckSignal = null
                            }
                        }
                    }
                }
            }
            AcousticRendezvousCodec.Type.CONNECT_CONFIRM -> {
                if (!AcousticRendezvousConfirmPolicy.acceptsConfirm(
                        localNodeId = localNodeId,
                        peerNodeId = message.senderNodeId,
                        sessionId = message.sessionId,
                        activePeerNodeId = current.peerNodeId,
                        activeSessionId = current.sessionId,
                        activeRole = current.role,
                        activeState = current.state
                    )
                ) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_confirm_rejected", mapOf(
                        "reason" to "stale_or_unselected_session",
                        "incomingPeerNodeId" to message.senderNodeId,
                        "incomingSessionId" to message.sessionId,
                        "activePeerNodeId" to (current.peerNodeId ?: "none"),
                        "activeSessionId" to (current.sessionId ?: "none"),
                        "activeRole" to (current.role?.name ?: "none"),
                        "activeState" to current.state.name
                    )))
                    return
                }
                if (current.state == AcousticProtocolV2StateMachine.State.RENDEZVOUS) {
                    reportPeerProtocolState(AcousticProtocolV2StateMachine.State.CHANNEL_SURVEY, "CONNECT_CONFIRM")
                    scheduleResponderRendezvousExpiry(message.senderNodeId, message.sessionId)
                }
                // A CONFIRM is not complete until the responder's ACK reaches the initiator.
                // Repeated CONFIRM frames are idempotently ACKed while the survey is active.
                scope?.launch {
                    rendezvousControlMutex.withLock {
                        val active = protocolV2.snapshot()
                        if (active.peerNodeId != message.senderNodeId || active.sessionId != message.sessionId ||
                            active.state !in setOf(
                                AcousticProtocolV2StateMachine.State.RENDEZVOUS,
                                AcousticProtocolV2StateMachine.State.CHANNEL_SURVEY
                            )
                        ) return@withLock
                        val ack = AcousticRendezvousCodec.Message(
                            AcousticRendezvousCodec.Type.CONNECT_CONFIRM_ACK,
                            localNodeId, message.senderNodeId, message.sessionId
                        )
                        try {
                            transmitPacket(
                                AcousticTurnMarkerCodec.wrap(PACKET_CONNECT_CONFIRM_ACK, AcousticRendezvousCodec.encode(ack)),
                                "RENDEZVOUS-CONFIRM-ACK-" + message.sessionId
                            )
                            events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_confirm_ack_sent", mapOf(
                                "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId,
                                "duplicate" to (active.state == AcousticProtocolV2StateMachine.State.CHANNEL_SURVEY).toString()
                            )))
                            if (active.state == AcousticProtocolV2StateMachine.State.RENDEZVOUS) {
                                completeRendezvous(message.senderNodeId, message.sessionId)
                            }
                        } catch (error: Exception) {
                            if (error is CancellationException) throw error
                            events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_confirm_ack_failed", mapOf(
                                "peerNodeId" to message.senderNodeId, "sessionId" to message.sessionId,
                                "reason" to error.javaClass.simpleName
                            )))
                        }
                    }
                }
            }
            AcousticRendezvousCodec.Type.CONNECT_CONFIRM_ACK -> {
                if (!AcousticRendezvousConfirmPolicy.acceptsAck(
                        localNodeId = localNodeId,
                        peerNodeId = message.senderNodeId,
                        sessionId = message.sessionId,
                        activePeerNodeId = current.peerNodeId,
                        activeSessionId = current.sessionId,
                        activeRole = current.role,
                        activeState = current.state
                    )
                ) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_confirm_ack_rejected", mapOf(
                        "reason" to "stale_or_unselected_session",
                        "incomingPeerNodeId" to message.senderNodeId,
                        "incomingSessionId" to message.sessionId,
                        "activePeerNodeId" to (current.peerNodeId ?: "none"),
                        "activeSessionId" to (current.sessionId ?: "none"),
                        "activeRole" to (current.role?.name ?: "none"),
                        "activeState" to current.state.name
                    )))
                    return
                }
                val signaled = if (rendezvousConfirmAckSessionId == message.sessionId) {
                    rendezvousConfirmAckSignal?.complete(Unit) == true
                } else false
                events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_confirm_ack_received", mapOf(
                    "peerNodeId" to message.senderNodeId,
                    "sessionId" to message.sessionId,
                    "waiterSignaled" to signaled.toString()
                )))
            }
        }
    }

    private fun scheduleResponderRendezvousExpiry(peerNodeId: String, expectedSessionId: String?) {
        rendezvousExpiryJob?.cancel()
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_responder_expiry_armed", mapOf(
            "peerNodeId" to peerNodeId,
            "sessionId" to (expectedSessionId ?: "awaiting_request"),
            "timeoutMs" to RENDEZVOUS_RESPONDER_TIMEOUT_MS.toString()
        )))
        rendezvousExpiryJob = scope?.launch {
            delay(RENDEZVOUS_RESPONDER_TIMEOUT_MS)
            val pending = protocolV2.snapshot()
            if (pending.state == AcousticProtocolV2StateMachine.State.RENDEZVOUS &&
                pending.peerNodeId == peerNodeId && pending.sessionId == expectedSessionId
            ) {
                events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_timeout", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sessionId" to (expectedSessionId ?: "awaiting_request"),
                    "role" to "RESPONDER",
                    "timeoutMs" to RENDEZVOUS_RESPONDER_TIMEOUT_MS.toString()
                )))
                protocolV2.connectionLost()
                delay(Random.nextLong(150L, 451L))
                restartDiscoveryAfterRecovery()
            }
        }
    }

    private suspend fun completeRendezvous(peerNodeId: String, sessionId: String) {
        val current = protocolV2.snapshot()
        if (current.peerNodeId != peerNodeId || current.sessionId != sessionId) return
        if (current.state == AcousticProtocolV2StateMachine.State.RENDEZVOUS) {
            rendezvousExpiryJob?.cancel()
            rendezvousExpiryJob = null
            rendezvousAttemptJob?.cancel()
            val next = protocolV2.rendezvousCompleted(peerNodeId, sessionId)
            // Lifecycle transitions are contract-critical diagnostics. Use suspending
            // emit so a busy diagnostic stream cannot silently drop RENDEZVOUS.
            events.emit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
                "state" to next.state.name,
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId,
                "reason" to "rendezvous_completed"
            )))
            events.emit(AdapterEvent.Diagnostic("acoustic_rendezvous_completed", mapOf(
                "peerNodeId" to peerNodeId, "sessionId" to sessionId,
                "role" to (next.role?.name ?: "unknown")
            )))
            events.emit(AdapterEvent.Diagnostic("audio_dmt_rendezvous_completed", mapOf(
                "peerNodeId" to peerNodeId, "sessionId" to sessionId,
                "role" to (next.role?.name ?: "unknown"),
                "nextState" to next.state.name,
                "identityAuthenticated" to "false",
                "nextStage" to "CHANNEL_SURVEY"
            )))
            scope?.launch { startChannelSurvey(peerNodeId, sessionId, next.role) }
        }
    }

    private fun failChannelSurvey(peerNodeId: String, sessionId: String, reason: String) {
        val state = protocolV2.snapshot()
        if (state.peerNodeId != peerNodeId || state.sessionId != sessionId ||
            state.state != AcousticProtocolV2StateMachine.State.CHANNEL_SURVEY
        ) return
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_channel_survey_failed", mapOf(
            "peerNodeId" to peerNodeId, "sessionId" to sessionId,
            "reason" to reason, "state" to state.state.name
        )))
        events.tryEmit(AdapterEvent.Diagnostic("acoustic_connection_failed", mapOf(
            "peerNodeId" to peerNodeId, "sessionId" to sessionId,
            "reason" to reason, "stage" to "channel_survey"
        )))
        protocolV2.connectionLost()
        events.tryEmit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
            "state" to AcousticProtocolV2StateMachine.State.RECOVERY.name,
            "peerNodeId" to peerNodeId, "sessionId" to sessionId
        )))
        scope?.launch {
            delay(Random.nextLong(150L, 451L))
            restartDiscoveryAfterRecovery()
        }
    }

    private fun resetTrainingState() {
        trainingExchangeJob?.cancel()
        trainingExchangeJob = null
        trainingInboundFrames?.close()
        trainingInboundFrames = null
        trainingTimeoutJob?.cancel()
        trainingTimeoutJob = null
        retrainingRequestJob?.cancel()
        retrainingRequestJob = null
        retrainingRequestAccepted = false
        trainingProbe1Metrics = null
        trainingProbe2Metrics = null
        channelTrainingFinalized = false
    }

    private fun startChannelTraining(
        peerNodeId: String,
        sessionId: String,
        role: AcousticRendezvousPolicy.Role?
    ) {
        AcousticV2SessionRegistry.clear(localNodeId)
        activeDmtProfile = DmtOfdmCodec.DEFAULT_PROFILE
        candidateDmtProfile = null
        resetTrainingState()
        trainingTimeoutJob = scope?.launch {
            delay(TRAINING_TIMEOUT_MS)
            val state = protocolV2.snapshot()
            if (state.peerNodeId == peerNodeId && state.sessionId == sessionId &&
                (state.state in setOf(
                    AcousticProtocolV2StateMachine.State.CHANNEL_TRAINING,
                    AcousticProtocolV2StateMachine.State.IDENTIFICATION,
                    AcousticProtocolV2StateMachine.State.RETRAINING
                ) || (state.state == AcousticProtocolV2StateMachine.State.CONNECTED && !channelTrainingFinalized))
            ) failChannelTraining(peerNodeId, sessionId, "training_timeout")
        }
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_channel_training_started", mapOf(
            "peerNodeId" to peerNodeId, "sessionId" to sessionId,
            "role" to (role?.name ?: "unknown"),
            "method" to "bidirectional_dmt_probe_report_ack"
        )))
        events.tryEmit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
            "state" to AcousticProtocolV2StateMachine.State.CHANNEL_TRAINING.name,
            "peerNodeId" to peerNodeId, "sessionId" to sessionId
        )))
        events.tryEmit(AdapterEvent.Diagnostic("acoustic_channel_training_started", mapOf(
            "peerNodeId" to peerNodeId, "sessionId" to sessionId,
            "role" to (role?.name ?: "unknown")
        )))
        val activeRole = role ?: run {
            failChannelTraining(peerNodeId, sessionId, "training_role_missing")
            return
        }
        // Pre-authentication control traffic is strictly bounded in memory.
        val inbound = Channel<TrainingInboundFrame>(capacity = 8)
        trainingInboundFrames = inbound
        trainingExchangeJob = scope?.launch {
            runTrainingExchange(peerNodeId, sessionId, activeRole, inbound)
        }
    }

    private fun toTrainingMetrics(estimate: DmtOfdmCodec.ChannelEstimate): AcousticTrainingCodec.Metrics {
        // Keep noiseless/high-SNR channel estimates inside the finite wire range.
        val finiteSnrDb = AcousticTrainingCodec.boundedSnrDb(estimate.estimatedSnrDb)
        return AcousticTrainingCodec.quantize(
            AcousticTrainingCodec.Metrics(
                activeSubcarriers = estimate.activeSubcarriers,
                totalSubcarriers = estimate.totalSubcarriers,
                snrDb = finiteSnrDb,
                medianGain = estimate.medianGain,
                subcarrierGains = estimate.gains
            )
        )
    }

    private fun toTrainingResult(metrics: AcousticTrainingCodec.Metrics) =
        AcousticProtocolV2StateMachine.TrainingResult(
            activeSubcarriers = metrics.activeSubcarriers,
            totalSubcarriers = metrics.totalSubcarriers,
            snrDb = metrics.snrDb,
            medianGain = metrics.medianGain,
            subcarrierGains = metrics.subcarrierGains
        )

    private fun trainingMessage(
        type: AcousticTrainingCodec.Type,
        sequence: Int,
        peerNodeId: String,
        sessionId: String,
        metrics: AcousticTrainingCodec.Metrics? = null
    ) = AcousticTrainingCodec.Message(
        type = type,
        sequence = sequence,
        senderNodeId = localNodeId,
        recipientNodeId = peerNodeId,
        sessionId = sessionId,
        metrics = metrics
    )

    private suspend fun sendTrainingMessage(message: AcousticTrainingCodec.Message) {
        val packetType = when (message.type) {
            AcousticTrainingCodec.Type.PROBE -> PACKET_TRAINING_PROBE
            AcousticTrainingCodec.Type.REPORT -> PACKET_TRAINING_REPORT
            AcousticTrainingCodec.Type.ACK -> PACKET_TRAINING_ACK
        }
        val frameId = "TRAINING-${message.type.name}-${message.sequence}-${message.sessionId}"
        events.emit(AdapterEvent.Diagnostic("TRAINING_TX_STARTED", mapOf(
            "sessionId" to message.sessionId,
            "peerNodeId" to message.recipientNodeId,
            "type" to message.type.name,
            "sequence" to message.sequence.toString(),
            "frameId" to frameId
        )))
        delay(RENDEZVOUS_RESPONSE_GUARD_MS)
        transmitPacket(
            AcousticTurnMarkerCodec.wrap(packetType, AcousticTrainingCodec.encode(message)),
            frameId
        )
        events.emit(AdapterEvent.Diagnostic("TRAINING_TX_COMPLETED", mapOf(
            "sessionId" to message.sessionId,
            "peerNodeId" to message.recipientNodeId,
            "type" to message.type.name,
            "sequence" to message.sequence.toString(),
            "frameId" to frameId
        )))
    }

    private fun trainingMessageForTurn(
        turn: AcousticTrainingStopAndWaitPolicy.Turn,
        peerNodeId: String,
        sessionId: String
    ): AcousticTrainingCodec.Message {
        val metrics = if (turn.outboundType == AcousticTrainingCodec.Type.REPORT) {
            if (turn.outboundSequence == 1) trainingProbe1Metrics else trainingProbe2Metrics
        } else null
        if (turn.outboundType == AcousticTrainingCodec.Type.REPORT && metrics == null) {
            throw IllegalStateException("training_report_metrics_missing_seq_${turn.outboundSequence}")
        }
        return trainingMessage(
            turn.outboundType, turn.outboundSequence, peerNodeId, sessionId, metrics
        )
    }

    private suspend fun runTrainingExchange(
        peerNodeId: String,
        sessionId: String,
        role: AcousticRendezvousPolicy.Role,
        inbound: Channel<TrainingInboundFrame>
    ) {
        try {
            var previousInbound: AcousticTrainingCodec.Message? = null

            if (role == AcousticRendezvousPolicy.Role.RESPONDER) {
                val first = awaitInitialTrainingProbe(peerNodeId, sessionId, inbound)
                acceptTrainingInbound(first)
                previousInbound = first.message
            }

            val turns = AcousticTrainingStopAndWaitPolicy.turns(role)
            for (turn in turns) {
                val outgoing = trainingMessageForTurn(turn, peerNodeId, sessionId)
                val expectedType = turn.expectedType
                if (expectedType == null) {
                    // The final ACK is terminal: its successful local TX is not
                    // represented as proof that the peer received it.
                    var finalAckSent = false
                    repeat(AcousticTrainingStopAndWaitPolicy.MAX_ATTEMPTS) { finalAttempt ->
                        if (finalAckSent) return@repeat
                        try {
                            sendTrainingMessage(outgoing)
                            finalAckSent = true
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            events.emit(AdapterEvent.Diagnostic("TRAINING_TX_FAILED", mapOf(
                                "peerNodeId" to peerNodeId,
                                "sessionId" to sessionId,
                                "type" to outgoing.type.name,
                                "sequence" to outgoing.sequence.toString(),
                                "attempt" to (finalAttempt + 1).toString(),
                                "reason" to error.javaClass.simpleName
                            )))
                        }
                    }
                    if (!finalAckSent) throw IllegalStateException("training_final_ack_tx_failed")
                    awaitTerminalTrainingAckQuiet(
                        outgoing = outgoing,
                        previousInbound = previousInbound,
                        peerNodeId = peerNodeId,
                        sessionId = sessionId,
                        inbound = inbound
                    )
                    finishChannelTraining(peerNodeId, sessionId, role.name)
                    if (channelTrainingFinalized) {
                        events.emit(AdapterEvent.Diagnostic("TRAINING_SESSION_COMPLETED", mapOf(
                            "peerNodeId" to peerNodeId,
                            "sessionId" to sessionId,
                            "role" to role.name,
                            "finalAckTransmitted" to "true",
                            "peerReceiptKnown" to "false"
                        )))
                    }
                    return
                }

                val response = sendTrainingTurnAndAwait(
                    outgoing = outgoing,
                    turn = turn,
                    peerNodeId = peerNodeId,
                    sessionId = sessionId,
                    inbound = inbound,
                    previousInbound = previousInbound
                )
                acceptTrainingInbound(response)
                events.emit(AdapterEvent.Diagnostic("TRAINING_STEP_COMPLETED", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId,
                    "outboundType" to outgoing.type.name,
                    "outboundSequence" to outgoing.sequence.toString(),
                    "responseType" to response.message.type.name,
                    "responseSequence" to response.message.sequence.toString()
                )))
                previousInbound = response.message
            }
            finishChannelTraining(peerNodeId, sessionId, role.name)
            if (channelTrainingFinalized) {
                events.emit(AdapterEvent.Diagnostic("TRAINING_SESSION_COMPLETED", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId,
                    "role" to role.name,
                    "finalAckTransmitted" to "true",
                    "peerReceiptKnown" to "true"
                )))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            trainingExchangeJob = null
            failChannelTraining(
                peerNodeId, sessionId,
                error.message?.takeIf { it.isNotBlank() } ?: "training_exchange_error"
            )
        } finally {
            if (trainingInboundFrames === inbound) {
                trainingInboundFrames = null
                trainingExchangeJob = null
            }
            inbound.close()
        }
    }

    private suspend fun awaitTerminalTrainingAckQuiet(
        outgoing: AcousticTrainingCodec.Message,
        previousInbound: AcousticTrainingCodec.Message?,
        peerNodeId: String,
        sessionId: String,
        inbound: Channel<TrainingInboundFrame>
    ) {
        var duplicateResends = 0
        var deadline = System.nanoTime() +
            AcousticTrainingStopAndWaitPolicy.RESPONSE_TIMEOUT_MS * 1_000_000L
        events.emit(AdapterEvent.Diagnostic("TRAINING_RX_WINDOW_STARTED", mapOf(
            "peerNodeId" to peerNodeId,
            "sessionId" to sessionId,
            "expected" to "QUIET_OR_DUPLICATE_ACK_2",
            "timeoutMs" to AcousticTrainingStopAndWaitPolicy.RESPONSE_TIMEOUT_MS.toString()
        )))
        while (true) {
            val remainingMs = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(1L)
            val received = withTimeoutOrNull(remainingMs) { inbound.receive() } ?: break
            if (previousInbound != null &&
                AcousticTrainingStopAndWaitPolicy.isDuplicate(received.message, previousInbound)
            ) {
                if (duplicateResends < AcousticTrainingStopAndWaitPolicy.MAX_ATTEMPTS) {
                    duplicateResends++
                    events.emit(AdapterEvent.Diagnostic("TRAINING_RETRY", mapOf(
                        "peerNodeId" to peerNodeId,
                        "sessionId" to sessionId,
                        "reason" to "duplicate_terminal_ack2",
                        "duplicateResend" to duplicateResends.toString()
                    )))
                    sendTrainingMessage(outgoing)
                    deadline = System.nanoTime() +
                        AcousticTrainingStopAndWaitPolicy.RESPONSE_TIMEOUT_MS * 1_000_000L
                    continue
                }
                emitTrainingFrameRejected(received.message, peerNodeId, sessionId, "terminal_duplicate_resend_limit")
            } else {
                emitTrainingFrameRejected(received.message, peerNodeId, sessionId, "expected_quiet_after_final_ack")
            }
        }
        events.emit(AdapterEvent.Diagnostic("TRAINING_RX_WINDOW_COMPLETED", mapOf(
            "peerNodeId" to peerNodeId,
            "sessionId" to sessionId,
            "expected" to "QUIET_OR_DUPLICATE_ACK_2",
            "duplicateResends" to duplicateResends.toString()
        )))
    }

    private suspend fun awaitInitialTrainingProbe(
        peerNodeId: String,
        sessionId: String,
        inbound: Channel<TrainingInboundFrame>
    ): TrainingInboundFrame {
        val initialWindowMs = AcousticTrainingStopAndWaitPolicy.RESPONSE_TIMEOUT_MS *
            AcousticTrainingStopAndWaitPolicy.MAX_ATTEMPTS
        val deadline = System.nanoTime() + initialWindowMs * 1_000_000L
        events.emit(AdapterEvent.Diagnostic("TRAINING_RX_WINDOW_STARTED", mapOf(
            "peerNodeId" to peerNodeId,
            "sessionId" to sessionId,
            "expected" to "PROBE_1",
            "timeoutMs" to initialWindowMs.toString(),
            "stage" to "initial_probe"
        )))
        while (true) {
            val remainingMs = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(1L)
            val frame = withTimeoutOrNull(remainingMs) { inbound.receive() }
                ?: run {
                    events.emit(AdapterEvent.Diagnostic("TRAINING_RX_TIMEOUT", mapOf(
                        "peerNodeId" to peerNodeId,
                        "sessionId" to sessionId,
                        "expected" to "PROBE_1",
                        "timeoutMs" to initialWindowMs.toString(),
                        "stage" to "initial_probe"
                    )))
                    throw IllegalStateException("training_initial_probe_timeout")
                }
            val expected = frame.message.type == AcousticTrainingCodec.Type.PROBE &&
                frame.message.sequence == 1 &&
                frame.message.senderNodeId == peerNodeId &&
                frame.message.recipientNodeId == localNodeId &&
                frame.message.sessionId == sessionId
            if (expected) {
                events.emit(AdapterEvent.Diagnostic("TRAINING_RX_FRAME_ACCEPTED", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId,
                    "type" to frame.message.type.name,
                    "sequence" to frame.message.sequence.toString(),
                    "stage" to "initial_probe"
                )))
                events.emit(AdapterEvent.Diagnostic("TRAINING_RX_WINDOW_COMPLETED", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId,
                    "expected" to "PROBE_1",
                    "stage" to "initial_probe",
                    "elapsedMs" to ((initialWindowMs * 1_000_000L - (deadline - System.nanoTime())) / 1_000_000L).toString()
                )))
                return frame
            }
            emitTrainingFrameRejected(frame.message, peerNodeId, sessionId, "expected_initial_probe_1")
        }
    }

    private suspend fun sendTrainingTurnAndAwait(
        outgoing: AcousticTrainingCodec.Message,
        turn: AcousticTrainingStopAndWaitPolicy.Turn,
        peerNodeId: String,
        sessionId: String,
        inbound: Channel<TrainingInboundFrame>,
        previousInbound: AcousticTrainingCodec.Message?
    ): TrainingInboundFrame {
        var duplicateResends = 0
        repeat(AcousticTrainingStopAndWaitPolicy.MAX_ATTEMPTS) { attemptIndex ->
            val attempt = attemptIndex + 1
            events.emit(AdapterEvent.Diagnostic("TRAINING_TURN_STARTED", mapOf(
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId,
                "role" to (protocolV2.snapshot().role?.name ?: "unknown"),
                "outboundType" to outgoing.type.name,
                "outboundSequence" to outgoing.sequence.toString(),
                "expected" to AcousticTrainingStopAndWaitPolicy.expectedLabel(turn),
                "attempt" to attempt.toString()
            )))
            try {
                sendTrainingMessage(outgoing)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                events.emit(AdapterEvent.Diagnostic("TRAINING_TX_FAILED", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId,
                    "type" to outgoing.type.name,
                    "sequence" to outgoing.sequence.toString(),
                    "attempt" to attempt.toString(),
                    "reason" to error.javaClass.simpleName,
                    "message" to (error.message ?: "")
                )))
                if (attempt < AcousticTrainingStopAndWaitPolicy.MAX_ATTEMPTS) {
                    events.emit(AdapterEvent.Diagnostic("TRAINING_RETRY", mapOf(
                        "peerNodeId" to peerNodeId,
                        "sessionId" to sessionId,
                        "outboundType" to outgoing.type.name,
                        "outboundSequence" to outgoing.sequence.toString(),
                        "nextAttempt" to (attempt + 1).toString(),
                        "reason" to "tx_failed"
                    )))
                }
                return@repeat
            }

            var windowStartedNs = System.nanoTime()
            var deadline = windowStartedNs +
                AcousticTrainingStopAndWaitPolicy.RESPONSE_TIMEOUT_MS * 1_000_000L
            events.emit(AdapterEvent.Diagnostic("TRAINING_RX_WINDOW_STARTED", mapOf(
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId,
                "expected" to AcousticTrainingStopAndWaitPolicy.expectedLabel(turn),
                "attempt" to attempt.toString(),
                "timeoutMs" to AcousticTrainingStopAndWaitPolicy.RESPONSE_TIMEOUT_MS.toString()
            )))
            while (true) {
                val remainingMs = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(1L)
                val received = withTimeoutOrNull(remainingMs) { inbound.receive() }
                if (received == null) break

                if (AcousticTrainingStopAndWaitPolicy.isExpected(
                    received.message, turn, localNodeId, peerNodeId, sessionId
                )) {
                    events.emit(AdapterEvent.Diagnostic("TRAINING_RX_FRAME_ACCEPTED", mapOf(
                        "peerNodeId" to peerNodeId,
                        "sessionId" to sessionId,
                        "type" to received.message.type.name,
                        "sequence" to received.message.sequence.toString(),
                        "expected" to AcousticTrainingStopAndWaitPolicy.expectedLabel(turn),
                        "attempt" to attempt.toString()
                    )))
                    events.emit(AdapterEvent.Diagnostic("TRAINING_RX_WINDOW_COMPLETED", mapOf(
                        "peerNodeId" to peerNodeId,
                        "sessionId" to sessionId,
                        "expected" to AcousticTrainingStopAndWaitPolicy.expectedLabel(turn),
                        "attempt" to attempt.toString(),
                        "elapsedMs" to ((System.nanoTime() - windowStartedNs) / 1_000_000L).toString()
                    )))
                    return received
                }

                if (previousInbound != null &&
                    AcousticTrainingStopAndWaitPolicy.isDuplicate(received.message, previousInbound)
                ) {
                    if (duplicateResends < AcousticTrainingStopAndWaitPolicy.MAX_ATTEMPTS) {
                        duplicateResends++
                        events.emit(AdapterEvent.Diagnostic("TRAINING_RETRY", mapOf(
                            "peerNodeId" to peerNodeId,
                            "sessionId" to sessionId,
                            "reason" to "duplicate_previous_frame",
                            "duplicateType" to received.message.type.name,
                            "duplicateSequence" to received.message.sequence.toString(),
                            "resendType" to outgoing.type.name,
                            "resendSequence" to outgoing.sequence.toString(),
                            "duplicateResend" to duplicateResends.toString()
                        )))
                        sendTrainingMessage(outgoing)
                        windowStartedNs = System.nanoTime()
                        deadline = windowStartedNs +
                            AcousticTrainingStopAndWaitPolicy.RESPONSE_TIMEOUT_MS * 1_000_000L
                        events.emit(AdapterEvent.Diagnostic("TRAINING_RX_WINDOW_STARTED", mapOf(
                            "peerNodeId" to peerNodeId,
                            "sessionId" to sessionId,
                            "expected" to AcousticTrainingStopAndWaitPolicy.expectedLabel(turn),
                            "attempt" to attempt.toString(),
                            "timeoutMs" to AcousticTrainingStopAndWaitPolicy.RESPONSE_TIMEOUT_MS.toString(),
                            "reason" to "duplicate_previous_frame_resend"
                        )))
                        continue
                    }
                    emitTrainingFrameRejected(received.message, peerNodeId, sessionId, "duplicate_resend_limit")
                    continue
                }
                emitTrainingFrameRejected(
                    received.message, peerNodeId, sessionId,
                    "expected_${AcousticTrainingStopAndWaitPolicy.expectedLabel(turn)}"
                )
            }

            events.emit(AdapterEvent.Diagnostic("TRAINING_RX_TIMEOUT", mapOf(
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId,
                "expected" to AcousticTrainingStopAndWaitPolicy.expectedLabel(turn),
                "attempt" to attempt.toString(),
                "timeoutMs" to AcousticTrainingStopAndWaitPolicy.RESPONSE_TIMEOUT_MS.toString()
            )))
            if (attempt < AcousticTrainingStopAndWaitPolicy.MAX_ATTEMPTS) {
                events.emit(AdapterEvent.Diagnostic("TRAINING_RETRY", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sessionId" to sessionId,
                    "outboundType" to outgoing.type.name,
                    "outboundSequence" to outgoing.sequence.toString(),
                    "expected" to AcousticTrainingStopAndWaitPolicy.expectedLabel(turn),
                    "nextAttempt" to (attempt + 1).toString(),
                    "reason" to "response_timeout"
                )))
            }
        }
        throw IllegalStateException(
            "training_response_exhausted_${turn.outboundType.name.toLowerCase()}_${turn.outboundSequence}_waiting_${AcousticTrainingStopAndWaitPolicy.expectedLabel(turn)}"
        )
    }

    private suspend fun acceptTrainingInbound(frame: TrainingInboundFrame) {
        val message = frame.message
        when (message.type) {
            AcousticTrainingCodec.Type.PROBE -> {
                val metrics = (if (message.sequence == 1) trainingProbe1Metrics else trainingProbe2Metrics)
                    ?: frame.channelEstimate?.let(::toTrainingMetrics)
                    ?: throw IllegalStateException("training_probe_unmeasured_seq_${message.sequence}")
                if (message.sequence == 1) {
                    trainingProbe1Metrics = metrics
                    protocolV2.recordTraining(
                        AcousticProtocolV2StateMachine.Direction.PEER_TO_LOCAL,
                        toTrainingResult(metrics)
                    )
                } else {
                    trainingProbe2Metrics = metrics
                    protocolV2.recordTraining(
                        AcousticProtocolV2StateMachine.Direction.PEER_TO_LOCAL,
                        toTrainingResult(metrics)
                    )
                    prepareCandidateDmtProfile(message.senderNodeId, message.sessionId)
                }
                events.emit(AdapterEvent.Diagnostic("audio_dmt_training_probe_measured", mapOf(
                    "sequence" to message.sequence.toString(),
                    "peerNodeId" to message.senderNodeId,
                    "sessionId" to message.sessionId,
                    "activeSubcarriers" to metrics.activeSubcarriers.toString(),
                    "totalSubcarriers" to metrics.totalSubcarriers.toString(),
                    "snrDb" to metrics.snrDb.toString(),
                    "medianGain" to metrics.medianGain.toString(),
                    "subcarrierGains" to (frame.channelEstimate?.gains?.joinToString(",") {
                        "%.4f".format(java.util.Locale.US, it)
                    } ?: "")
                )))
            }
            AcousticTrainingCodec.Type.REPORT -> {
                val metrics = message.metrics
                    ?: throw IllegalStateException("training_report_metrics_missing_seq_${message.sequence}")
                if (message.sequence == 1) {
                    protocolV2.recordTraining(
                        AcousticProtocolV2StateMachine.Direction.LOCAL_TO_PEER,
                        toTrainingResult(metrics)
                    )
                } else {
                    protocolV2.recordTraining(
                        AcousticProtocolV2StateMachine.Direction.LOCAL_TO_PEER,
                        toTrainingResult(metrics)
                    )
                    prepareCandidateDmtProfile(message.senderNodeId, message.sessionId)
                }
                events.emit(AdapterEvent.Diagnostic("audio_dmt_training_report_received", mapOf(
                    "sequence" to message.sequence.toString(),
                    "peerNodeId" to message.senderNodeId,
                    "sessionId" to message.sessionId,
                    "activeSubcarriers" to metrics.activeSubcarriers.toString(),
                    "snrDb" to metrics.snrDb.toString()
                )))
            }
            AcousticTrainingCodec.Type.ACK -> Unit
        }
    }

    private fun emitTrainingFrameRejected(
        message: AcousticTrainingCodec.Message,
        peerNodeId: String,
        sessionId: String,
        reason: String
    ) {
        events.tryEmit(AdapterEvent.Diagnostic("TRAINING_RX_FRAME_REJECTED", mapOf(
            "peerNodeId" to peerNodeId,
            "sessionId" to sessionId,
            "type" to message.type.name,
            "sequence" to message.sequence.toString(),
            "senderNodeId" to message.senderNodeId,
            "recipientNodeId" to message.recipientNodeId,
            "reason" to reason
        )))
    }

    private suspend fun handleTrainingControl(
        packetType: Int,
        payload: ByteArray,
        channelEstimate: DmtOfdmCodec.ChannelEstimate?
    ) {
        val message = AcousticTrainingCodec.decode(payload)
        val expectedType = when (packetType) {
            PACKET_TRAINING_PROBE -> AcousticTrainingCodec.Type.PROBE
            PACKET_TRAINING_REPORT -> AcousticTrainingCodec.Type.REPORT
            PACKET_TRAINING_ACK -> AcousticTrainingCodec.Type.ACK
            else -> return
        }
        val current = protocolV2.snapshot()
        val stateAllowed = current.state in setOf(
            AcousticProtocolV2StateMachine.State.CHANNEL_TRAINING,
            AcousticProtocolV2StateMachine.State.IDENTIFICATION,
            AcousticProtocolV2StateMachine.State.RETRAINING
        ) || (current.state == AcousticProtocolV2StateMachine.State.CONNECTED && !channelTrainingFinalized)
        val rejection = when {
            message == null -> "decode_failed"
            message.type != expectedType -> "packet_type_mismatch"
            message.recipientNodeId != localNodeId -> "wrong_recipient"
            message.senderNodeId != current.peerNodeId -> "wrong_peer"
            message.sessionId != current.sessionId -> "wrong_session"
            !stateAllowed -> "wrong_protocol_state_${current.state.name}"
            trainingInboundFrames == null -> "coordinator_unavailable"
            else -> null
        }
        if (rejection != null) {
            events.emit(AdapterEvent.Diagnostic("TRAINING_RX_FRAME_REJECTED", mapOf(
                "reason" to rejection,
                "packetType" to packetType.toString(),
                "peerNodeId" to (current.peerNodeId ?: "none"),
                "sessionId" to (current.sessionId ?: "none")
            )))
            return
        }

        val valid = message ?: return
        reportPeerProtocolState(
            AcousticProtocolV2StateMachine.State.CHANNEL_TRAINING,
            "TRAINING_" + valid.type.name
        )
        val sent = trainingInboundFrames?.trySend(TrainingInboundFrame(valid, channelEstimate))
        if (sent == null || sent.isFailure) {
            val reason = when {
                sent == null -> "coordinator_unavailable"
                sent.isClosed -> "coordinator_channel_closed"
                else -> "coordinator_queue_full"
            }
            events.emit(AdapterEvent.Diagnostic("TRAINING_RX_FRAME_REJECTED", mapOf(
                "reason" to reason,
                "type" to valid.type.name,
                "sequence" to valid.sequence.toString(),
                "peerNodeId" to valid.senderNodeId,
                "sessionId" to valid.sessionId
            )))
        }
    }

    private fun prepareCandidateDmtProfile(peerNodeId: String, sessionId: String) {
        val state = protocolV2.snapshot()
        if (state.peerNodeId != peerNodeId || state.sessionId != sessionId ||
            state.state != AcousticProtocolV2StateMachine.State.IDENTIFICATION
        ) return
        val outbound = state.localToPeerTraining ?: return
        val inbound = state.peerToLocalTraining ?: return
        val profile = AcousticChannelProfileSelector.select(outbound, inbound) ?: return
        candidateDmtProfile = profile
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_candidate_profile_selected", mapOf(
            "peerNodeId" to peerNodeId,
            "sessionId" to sessionId,
            "subcarrierCount" to profile.indices.size.toString(),
            "subcarriers" to profile.indices.joinToString(","),
            "activation" to "after_final_training_ack"
        )))
    }

    @Synchronized
    private fun finishChannelTraining(peerNodeId: String, sessionId: String, role: String) {
        if (channelTrainingFinalized) return
        val state = protocolV2.snapshot()
        if (state.peerNodeId != peerNodeId || state.sessionId != sessionId) return
        if (state.state == AcousticProtocolV2StateMachine.State.IDENTIFICATION) {
            val localToPeer = state.localToPeerTraining
            val peerToLocal = state.peerToLocalTraining
            if (localToPeer == null || peerToLocal == null) {
                failChannelTraining(peerNodeId, sessionId, "missing_directional_training_result")
                return
            }
            val profile = candidateDmtProfile
                ?: AcousticChannelProfileSelector.select(localToPeer, peerToLocal)
            if (profile == null) {
                failChannelTraining(peerNodeId, sessionId, "no_common_subcarrier_profile")
                return
            }
            channelTrainingFinalized = true
            activeDmtProfile = profile
            candidateDmtProfile = profile
            pendingPeerRetrainingRequestProof?.let { lastCompletedPeerRetrainingRequestProof = it }
            pendingPeerRetrainingRequestProof = null
            activeRetrainingRequestProof = null
            trainingTimeoutJob?.cancel()
            startIdentitySessionDeadline(peerNodeId, sessionId)
            events.tryEmit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
                "state" to AcousticProtocolV2StateMachine.State.IDENTIFICATION.name,
                "peerNodeId" to peerNodeId, "sessionId" to sessionId
            )))
            events.tryEmit(AdapterEvent.Diagnostic("acoustic_channel_training_completed", mapOf(
                "peerNodeId" to peerNodeId, "sessionId" to sessionId,
                "selectedSubcarrierCount" to profile.indices.size.toString()
            )))
            events.tryEmit(AdapterEvent.Diagnostic("acoustic_key_exchange_started", mapOf(
                "peerNodeId" to peerNodeId, "sessionId" to sessionId
            )))
            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_channel_training_completed", mapOf(
                "peerNodeId" to peerNodeId, "sessionId" to sessionId,
                "role" to role,
                "localToPeerReady" to (localToPeer.isUsable()).toString(),
                "peerToLocalReady" to (peerToLocal.isUsable()).toString(),
                "selectedSubcarrierCount" to profile.indices.size.toString(),
                "selectedSubcarriers" to profile.indices.joinToString(","),
                "profileAgreement" to "deterministic_from_both_directional_reports"
            )))
            // The local receiver must be armed before the initiator starts KEY_OFFER.
            scope?.launch {
                ensureReceiverForIdentity(peerNodeId, sessionId)
                if (role == AcousticRendezvousPolicy.Role.INITIATOR.name) {
                    identityExchangeJob?.cancel()
                    identityExchangeJob = launch { runInitiatorIdentityOffer(peerNodeId, sessionId) }
                } else if (protocolV2.snapshot().state == AcousticProtocolV2StateMachine.State.IDENTIFICATION &&
                    identityContext == null
                ) {
                    armIdentityStageWatchdog(peerNodeId, sessionId, "KEY_OFFER")
                }
            }
        } else if (state.state == AcousticProtocolV2StateMachine.State.CONNECTED &&
            state.identityVerified && state.keysEstablished
        ) {
            val localToPeer = state.localToPeerTraining
            val peerToLocal = state.peerToLocalTraining
            if (localToPeer == null || peerToLocal == null) {
                failChannelTraining(peerNodeId, sessionId, "retraining_missing_directional_result")
                return
            }
            val profile = candidateDmtProfile
                ?: AcousticChannelProfileSelector.select(localToPeer, peerToLocal)
            if (profile == null) {
                failChannelTraining(peerNodeId, sessionId, "retraining_no_common_subcarrier_profile")
                return
            }
            channelTrainingFinalized = true
            activeDmtProfile = profile
            candidateDmtProfile = profile
            trainingTimeoutJob?.cancel()
            trainingTimeoutJob = null
            retrainingRequestJob?.cancel()
            retrainingRequestJob = null
            identityStageTimeoutJob?.cancel()
            AcousticV2SessionRegistry.markConnected(localNodeId, peerNodeId, sessionId)
            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_channel_retrained", mapOf(
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId,
                "role" to role,
                "selectedSubcarrierCount" to profile.indices.size.toString(),
                "selectedSubcarriers" to profile.indices.joinToString(","),
                "identityReused" to "true",
                "connectionState" to protocolV2.snapshot().state.name
            )))
        } else {
            failChannelTraining(peerNodeId, sessionId, "weak_channel_measurement")
        }
    }


    @Synchronized
    private fun resetIdentityExchangeState() {
        identityExchangeJob?.cancel()
        identityExchangeJob = null
        retrainingRequestJob?.cancel()
        retrainingRequestJob = null
        retrainingRequestAccepted = false
        activeRetrainingRequestProof = null
        pendingPeerRetrainingRequestProof = null
        lastCompletedPeerRetrainingRequestProof = null
        cancelIdentityWatchdogs()
        identityContext?.sessionKey?.fill(0)
        identityContext = null
        identityInitiatorNonce = null
        identityKeyAckReceived = false
        identityConfirmAckReceived = false
        identityChannelAckReceived = false
        identityChannelFinalAckReceived = false
        identityReadyAckReceived = false
        identityFinalAckSent = false
        identityProgressRank = 0
    }

    private fun monotonicElapsedMs(): Long = System.nanoTime() / 1_000_000L

    @Synchronized
    private fun startIdentitySessionDeadline(peerNodeId: String, sessionId: String) {
        val existing = identityStageWatchdogPolicy.sessionDeadline()
        if (existing != null && existing.peerNodeId == peerNodeId && existing.sessionId == sessionId) return
        identitySessionDeadlineJob?.cancel()
        identityStageTimeoutJob?.cancel()
        identityStageTimeoutJob = null
        identityProgressRank = 0
        val token = identityStageWatchdogPolicy.beginSession(peerNodeId, sessionId, monotonicElapsedMs())
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_protocol_session_deadline", mapOf(
            "peerNodeId" to peerNodeId,
            "sessionId" to sessionId,
            "timeoutMs" to AcousticIdentityStageWatchdogPolicy.SESSION_TIMEOUT_MS.toString(),
            "deadlineAtElapsedMs" to token.deadlineAtMs.toString(),
            "action" to "armed"
        )))
        identitySessionDeadlineJob = scope?.launch {
            delay(AcousticIdentityStageWatchdogPolicy.SESSION_TIMEOUT_MS)
            if (identityStageWatchdogPolicy.isSessionExpired(token, monotonicElapsedMs())) {
                val current = protocolV2.snapshot()
                if (current.peerNodeId == peerNodeId && current.sessionId == sessionId &&
                    current.state != AcousticProtocolV2StateMachine.State.CONNECTED
                ) {
                    events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_protocol_session_deadline", mapOf(
                        "peerNodeId" to peerNodeId,
                        "sessionId" to sessionId,
                        "timeoutMs" to AcousticIdentityStageWatchdogPolicy.SESSION_TIMEOUT_MS.toString(),
                        "elapsedMs" to (monotonicElapsedMs() - token.startedAtMs).toString(),
                        "action" to "expired"
                    )))
                    failIdentityExchange(peerNodeId, sessionId, "identity_session_deadline")
                }
            }
        }
    }

    @Synchronized
    private fun armIdentityStageWatchdog(peerNodeId: String, sessionId: String, expectedType: String) {
        val current = protocolV2.snapshot()
        if (current.peerNodeId != peerNodeId || current.sessionId != sessionId ||
            current.state == AcousticProtocolV2StateMachine.State.CONNECTED
        ) return
        val expectedPhase = AcousticIdentityStageWatchdogPolicy.protocolPhaseForType(expectedType) ?: return
        if (identityProgressRank != expectedPhase) {
            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_protocol_step_wait_skipped", mapOf(
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId,
                "expectedType" to expectedType,
                "expectedPhase" to expectedPhase.toString(),
                "currentPhase" to identityProgressRank.toString(),
                "reason" to "protocol_already_advanced_or_not_ready"
            )))
            return
        }
        val currentStep = identityStageWatchdogPolicy.currentStep()
        if (currentStep != null && currentStep.peerNodeId == peerNodeId &&
            currentStep.sessionId == sessionId && currentStep.expectedType == expectedType
        ) return
        val now = monotonicElapsedMs()
        val token = identityStageWatchdogPolicy.beginStep(peerNodeId, sessionId, expectedType, now) ?: return
        identityStageTimeoutJob?.cancel()
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_protocol_step_wait_started", mapOf(
            "peerNodeId" to peerNodeId,
            "sessionId" to sessionId,
            "expectedType" to expectedType,
            "stage" to expectedType,
            "attempt" to AcousticIdentityStageWatchdogPolicy.MAX_ATTEMPTS.toString(),
            "maxAttempts" to AcousticIdentityStageWatchdogPolicy.MAX_ATTEMPTS.toString(),
            "timeoutMs" to AcousticIdentityStageWatchdogPolicy.STEP_TIMEOUT_MS.toString(),
            "deadlineAtElapsedMs" to token.deadlineAtMs.toString()
        )))
        identityStageTimeoutJob = scope?.launch {
            delay(AcousticIdentityStageWatchdogPolicy.STEP_TIMEOUT_MS)
            if (identityStageWatchdogPolicy.isExpired(token, monotonicElapsedMs())) {
                val pending = protocolV2.snapshot()
                if (pending.peerNodeId == peerNodeId && pending.sessionId == sessionId &&
                    pending.state != AcousticProtocolV2StateMachine.State.CONNECTED
                ) {
                    events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_protocol_step_timeout", mapOf(
                        "peerNodeId" to peerNodeId,
                        "sessionId" to sessionId,
                        "expectedType" to expectedType,
                        "stage" to expectedType,
                        "timeoutMs" to AcousticIdentityStageWatchdogPolicy.STEP_TIMEOUT_MS.toString(),
                        "elapsedMs" to (monotonicElapsedMs() - token.startedAtMs).toString()
                    )))
                    failIdentityExchange(peerNodeId, sessionId, expectedType.lowercase() + "_timeout")
                }
            }
        }
    }

    @Synchronized
    private fun completeIdentityStage(peerNodeId: String, sessionId: String, receivedType: String): Boolean {
        val framePhase = AcousticIdentityStageWatchdogPolicy.protocolPhaseForType(receivedType) ?: return false
        val now = monotonicElapsedMs()
        val state = protocolV2.snapshot()
        val alreadyConnected = state.peerNodeId == peerNodeId && state.sessionId == sessionId &&
            state.state == AcousticProtocolV2StateMachine.State.CONNECTED
        if (framePhase > identityProgressRank) {
            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_protocol_step_progress_rejected", mapOf(
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId,
                "receivedType" to receivedType,
                "reason" to "out_of_order_protocol_phase",
                "expectedPhase" to identityProgressRank.toString(),
                "receivedPhase" to framePhase.toString()
            )))
            return false
        }
        val duplicate = framePhase < identityProgressRank
        val progress = identityStageWatchdogPolicy.acceptProgress(peerNodeId, sessionId, receivedType, now)
        if (!progress.accepted && !(alreadyConnected && duplicate)) {
            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_protocol_step_progress_rejected", mapOf(
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId,
                "receivedType" to receivedType,
                "reason" to "wrong_peer_session_or_expired_deadline"
            )))
            return false
        }
        if (!duplicate) identityProgressRank = framePhase + 1
        val token = progress.completedStep
        if (token != null) {
            identityStageTimeoutJob?.cancel()
            identityStageTimeoutJob = null
        }
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_protocol_step_progress", mapOf(
            "peerNodeId" to peerNodeId,
            "sessionId" to sessionId,
            "receivedType" to receivedType,
            "expectedType" to receivedType,
            "matchedExpected" to progress.matchedExpected.toString(),
            "duplicate" to duplicate.toString(),
            "phase" to framePhase.toString(),
            "elapsedMs" to (token?.let { now - it.startedAtMs }?.toString() ?: "0")
        )))
        if (token != null) {
            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_protocol_step_completed", mapOf(
                "peerNodeId" to peerNodeId,
                "sessionId" to sessionId,
                "expectedType" to receivedType,
                "elapsedMs" to (now - token.startedAtMs).toString()
            )))
        }
        return true
    }

    private suspend fun awaitIdentityStageResponse(
        peerNodeId: String,
        sessionId: String,
        expectedType: String,
        isReceived: () -> Boolean
    ) {
        if (isReceived()) return
        armIdentityStageWatchdog(peerNodeId, sessionId, expectedType)
        while (!isReceived()) {
            val current = protocolV2.snapshot()
            if (current.peerNodeId != peerNodeId || current.sessionId != sessionId ||
                current.state in setOf(
                    AcousticProtocolV2StateMachine.State.RECOVERY,
                    AcousticProtocolV2StateMachine.State.DISCONNECTED,
                    AcousticProtocolV2StateMachine.State.CONNECTED
                )
            ) return
            delay(50L)
        }
        completeIdentityStage(peerNodeId, sessionId, expectedType)
    }

    private fun emitIdentityStepRetry(peerNodeId: String, sessionId: String, expectedType: String, attempt: Int) {
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_protocol_step_retry", mapOf(
            "peerNodeId" to peerNodeId,
            "sessionId" to sessionId,
            "expectedType" to expectedType,
            "attempt" to attempt.toString(),
            "maxAttempts" to AcousticIdentityStageWatchdogPolicy.MAX_ATTEMPTS.toString(),
            "retryDelayMs" to AcousticIdentityStageWatchdogPolicy.RETRY_DELAY_MS.toString()
        )))
    }

    @Synchronized
    private fun cancelIdentityWatchdogs() {
        identityStageTimeoutJob?.cancel()
        identityStageTimeoutJob = null
        identitySessionDeadlineJob?.cancel()
        identitySessionDeadlineJob = null
        identityStageWatchdogPolicy.clear()
    }

    private fun localAcousticIdentity(): AcousticLocalIdentity? =
        runCatching { localIdentityProvider?.invoke() }.getOrNull()?.takeIf {
            it.nodeId == localNodeId &&
                runCatching { AcousticCallsignCodec.nodeId(it.ed25519PublicKey) == localNodeId }.getOrDefault(false) &&
                it.email == runCatching { AcousticIdentityTranscript.normalizeEmail(it.email) }.getOrNull()
        }

    private fun identityTranscript(
        local: AcousticLocalIdentity,
        peerEmail: String,
        peerEd25519: String,
        peerX25519: String,
        initiatorNonce: String,
        responderNonce: String
    ): ByteArray {
        val localIdentity = AcousticIdentityTranscript.Identity(
            local.email, local.ed25519PublicKey, local.x25519PublicKey
        )
        val peerIdentity = AcousticIdentityTranscript.Identity(
            peerEmail, peerEd25519, peerX25519
        )
        val role = protocolV2.snapshot().role
        val initiator = if (role == AcousticRendezvousPolicy.Role.INITIATOR) localIdentity else peerIdentity
        val responder = if (role == AcousticRendezvousPolicy.Role.RESPONDER) localIdentity else peerIdentity
        return AcousticIdentityTranscript.canonicalTranscriptBytes(
            AcousticIdentityTranscript.Transcript(
                sessionId = protocolV2.snapshot().sessionId ?: error("Missing acoustic session"),
                initiator = initiator,
                responder = responder,
                initiatorNonce = initiatorNonce,
                responderNonce = responderNonce
            )
        )
    }

    private fun createIdentityContext(
        local: AcousticLocalIdentity,
        peerEmail: String,
        peerEd25519: String,
        peerX25519: String,
        initiatorNonce: String,
        responderNonce: String
    ): IdentityExchangeContext {
        require(local.validateX25519PublicKey(peerX25519)) { "Invalid peer X25519 public key" }
        val transcript = identityTranscript(
            local, peerEmail, peerEd25519, peerX25519, initiatorNonce, responderNonce
        )
        val sharedSecret = local.deriveSharedSecret(peerX25519)
        val sessionKey = try {
            require(sharedSecret.size == 32 && sharedSecret.any { it != 0.toByte() }) { "Invalid X25519 shared secret" }
            AcousticSessionKeyDerivation.derive(sharedSecret, transcript)
        } finally {
            sharedSecret.fill(0)
        }
        return IdentityExchangeContext(
            peerEmail, peerEd25519, peerX25519,
            initiatorNonce, responderNonce, transcript, sessionKey
        )
    }

    private fun peerIdentityAllowed(
        local: AcousticLocalIdentity,
        email: String,
        ed25519: String,
        x25519: String
    ): Boolean {
        if (AcousticCallsignCodec.nodeId(ed25519) != protocolV2.snapshot().peerNodeId) return false
        if (!local.validateX25519PublicKey(x25519)) return false
        val pinnedByNodeId = local.trustedPeerIdentityForNodeId(protocolV2.snapshot().peerNodeId ?: return false)
        if (pinnedByNodeId != null &&
            (pinnedByNodeId.first != email || pinnedByNodeId.second != ed25519)
        ) return false
        val pinnedEd = local.trustedPeerEd25519PublicKey(email)
        val pinnedX = local.trustedPeerX25519PublicKey(email)
        return (pinnedEd == null || pinnedEd == ed25519) &&
            (pinnedX == null || pinnedX == x25519)
    }

    private fun signIdentityMessage(
        local: AcousticLocalIdentity,
        message: AcousticIdentityExchangeCodec.Message
    ): AcousticIdentityExchangeCodec.Message {
        val unsigned = message.copy(signature = IDENTITY_SIGNATURE_PLACEHOLDER)
        return unsigned.copy(signature = local.sign(AcousticIdentityExchangeCodec.canonicalBytes(unsigned)))
    }

    private fun verifyIdentitySignature(
        local: AcousticLocalIdentity,
        message: AcousticIdentityExchangeCodec.Message,
        peerEd25519: String
    ): Boolean = runCatching {
        local.verify(peerEd25519, AcousticIdentityExchangeCodec.canonicalBytes(message), message.signature)
    }.getOrDefault(false)

    private suspend fun sendIdentityMessage(message: AcousticIdentityExchangeCodec.Message) {
        identityControlMutex.withLock {
            if (tddPeerNodeId == null) delay(IDENTITY_RESPONSE_GUARD_MS)
            transmitPacket(
                AcousticTurnMarkerCodec.wrap(PACKET_IDENTITY_EXCHANGE, AcousticIdentityExchangeCodec.encode(message)),
                "IDENTITY-${message.type.name}-${message.sessionId}"
            )
            events.emit(AdapterEvent.Diagnostic("audio_dmt_identity_frame_sent", mapOf(
                "type" to message.type.name,
                "peerNodeId" to message.recipientNodeId,
                "sessionId" to message.sessionId
            )))
        }
    }

    private fun identityMessage(
        local: AcousticLocalIdentity,
        type: AcousticIdentityExchangeCodec.Type,
        peerNodeId: String,
        sessionId: String,
        senderNonce: String = "",
        peerNonce: String = "",
        proof: String = "",
        includeIdentity: Boolean = false
    ): AcousticIdentityExchangeCodec.Message = signIdentityMessage(
        local,
        AcousticIdentityExchangeCodec.Message(
            type = type,
            sessionId = sessionId,
            senderNodeId = localNodeId,
            recipientNodeId = peerNodeId,
            senderEmail = if (includeIdentity) local.email else "",
            ed25519PublicKey = if (includeIdentity) local.ed25519PublicKey else "",
            x25519PublicKey = if (includeIdentity) local.x25519PublicKey else "",
            senderNonce = senderNonce,
            peerNonce = peerNonce,
            proof = proof,
            signature = IDENTITY_SIGNATURE_PLACEHOLDER
        )
    )

    private suspend fun runInitiatorIdentityOffer(peerNodeId: String, sessionId: String) {
        val local = localAcousticIdentity()
        if (local == null) {
            failIdentityExchange(peerNodeId, sessionId, "local_identity_unavailable")
            return
        }
        val nonce = AcousticRendezvousCodec.newSessionId()
        identityInitiatorNonce = nonce
        identityKeyAckReceived = false
        val offer = identityMessage(
            local, AcousticIdentityExchangeCodec.Type.KEY_OFFER, peerNodeId, sessionId,
            senderNonce = nonce, includeIdentity = true
        )
        repeat(IDENTITY_MAX_ATTEMPTS) { attempt ->
            if (identityKeyAckReceived) return
            if (protocolV2.snapshot().sessionId != sessionId) return
            try {
                sendIdentityMessage(offer)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                events.emit(AdapterEvent.Diagnostic("audio_dmt_identity_offer_failed", mapOf(
                    "attempt" to (attempt + 1).toString(), "reason" to error.javaClass.simpleName
                )))
            }
            if (attempt < IDENTITY_MAX_ATTEMPTS - 1 && !identityKeyAckReceived) {
                emitIdentityStepRetry(peerNodeId, sessionId, "KEY_ACK", attempt + 2)
                delay(IDENTITY_RETRY_DELAY_MS)
            }
        }
        if (!identityKeyAckReceived) {
            awaitIdentityStageResponse(peerNodeId, sessionId, "KEY_ACK") { identityKeyAckReceived }
        }
        if (!identityKeyAckReceived && protocolV2.snapshot().sessionId == sessionId) {
            failIdentityExchange(peerNodeId, sessionId, "key_offer_timeout")
        }
    }

    private suspend fun handleIdentityControl(payload: ByteArray) {
        val message = AcousticIdentityExchangeCodec.decode(payload)
        val current = protocolV2.snapshot()
        val local = localAcousticIdentity()
        if (message == null) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_identity_frame_rejected", mapOf(
                "reason" to "identity_message_decode_failed",
                "protocolState" to current.state.name,
                "activeSessionId" to (current.sessionId ?: "null"),
                "activePeerNodeId" to (current.peerNodeId ?: "null"),
                "localNodeId" to localNodeId
            )))
            return
        }
        if (local == null) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_identity_frame_rejected", mapOf(
                "reason" to "local_identity_unavailable",
                "messageType" to message.type.name,
                "messageSessionId" to message.sessionId,
                "messageSenderNodeId" to message.senderNodeId,
                "messageRecipientNodeId" to message.recipientNodeId,
                "protocolState" to current.state.name
            )))
            return
        }
        val allowedIdentityStates = setOf(
            AcousticProtocolV2StateMachine.State.IDENTIFICATION,
            AcousticProtocolV2StateMachine.State.KEY_ESTABLISHMENT,
            AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION,
            AcousticProtocolV2StateMachine.State.CONNECTED,
            AcousticProtocolV2StateMachine.State.RETRAINING
        )
        val guard = AcousticIdentityFrameGuard.evaluate(
            receivedSessionId = message.sessionId,
            expectedSessionId = current.sessionId,
            receivedSenderNodeId = message.senderNodeId,
            expectedPeerNodeId = current.peerNodeId,
            receivedRecipientNodeId = message.recipientNodeId,
            expectedLocalNodeId = localNodeId,
            currentState = current.state.name,
            allowedStates = allowedIdentityStates.map { it.name }.toSet()
        )
        if (!guard.accepted) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_identity_frame_rejected", mapOf(
                "reason" to "invalid_session_address_or_state",
                "messageType" to message.type.name,
                "failedChecks" to guard.failedChecks.joinToString(","),
                "sessionMatches" to guard.sessionMatches.toString(),
                "senderMatchesExpectedPeer" to guard.senderMatchesExpectedPeer.toString(),
                "recipientMatchesLocal" to guard.recipientMatchesLocal.toString(),
                "stateAllowed" to guard.stateAllowed.toString(),
                "receivedSessionId" to message.sessionId,
                "expectedSessionId" to (current.sessionId ?: "null"),
                "receivedSenderNodeId" to message.senderNodeId,
                "expectedPeerNodeId" to (current.peerNodeId ?: "null"),
                "receivedRecipientNodeId" to message.recipientNodeId,
                "expectedLocalNodeId" to localNodeId,
                "protocolState" to current.state.name,
                "allowedStates" to allowedIdentityStates.joinToString(",") { it.name }
            )))
            return
        }
        val sessionId = message.sessionId
        val peerNodeId = message.senderNodeId
        val context = identityContext
        when (message.type) {
            AcousticIdentityExchangeCodec.Type.KEY_OFFER -> {
                if (current.role != AcousticRendezvousPolicy.Role.RESPONDER ||
                    current.state !in setOf(
                        AcousticProtocolV2StateMachine.State.IDENTIFICATION,
                        AcousticProtocolV2StateMachine.State.KEY_ESTABLISHMENT
                    )
                ) return
                if (!peerIdentityAllowed(local, message.senderEmail, message.ed25519PublicKey, message.x25519PublicKey) ||
                    !verifyIdentitySignature(local, message, message.ed25519PublicKey)
                ) {
                    failIdentityExchange(peerNodeId, sessionId, "key_offer_identity_or_signature_rejected")
                    return
                }
                reportPeerProtocolState(AcousticProtocolV2StateMachine.State.IDENTIFICATION, "KEY_OFFER")
                if (!completeIdentityStage(peerNodeId, sessionId, "KEY_OFFER")) return
                val existing = identityContext
                if (existing == null) {
                    if (message.peerNonce.isNotEmpty() || message.senderNonce.isBlank()) return
                    val keyState = protocolV2.identityVerified(peerNodeId, sessionId)
                    events.emit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
                        "state" to keyState.state.name,
                        "peerNodeId" to peerNodeId,
                        "sessionId" to sessionId,
                        "reason" to "peer_identity_verified"
                    )))
                    val responderNonce = AcousticRendezvousCodec.newSessionId()
                    identityContext = runCatching {
                        createIdentityContext(
                            local, message.senderEmail, message.ed25519PublicKey, message.x25519PublicKey,
                            message.senderNonce, responderNonce
                        )
                    }.getOrElse {
                        failIdentityExchange(peerNodeId, sessionId, "x25519_derivation_failed")
                        return
                    }
                } else if (existing.peerEmail != message.senderEmail ||
                    existing.peerEd25519PublicKey != message.ed25519PublicKey ||
                    existing.peerX25519PublicKey != message.x25519PublicKey ||
                    existing.initiatorNonce != message.senderNonce
                ) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_identity_frame_rejected", mapOf(
                        "reason" to "conflicting_duplicate_key_offer"
                    )))
                    return
                }
                val active = identityContext ?: return
                val ack = identityMessage(
                    local, AcousticIdentityExchangeCodec.Type.KEY_ACK, peerNodeId, sessionId,
                    senderNonce = active.responderNonce,
                    peerNonce = active.initiatorNonce,
                    proof = AcousticSessionKeyDerivation.proof(active.sessionKey, "KEY_ACK", active.transcript),
                    includeIdentity = true
                )
                runCatching { sendIdentityMessage(ack) }
                    .onSuccess { armIdentityStageWatchdog(peerNodeId, sessionId, "KEY_CONFIRM") }
                    .onFailure { error ->
                        if (error is CancellationException) throw error
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_identity_ack_failed", mapOf(
                            "reason" to error.javaClass.simpleName
                        )))
                    }
            }
            AcousticIdentityExchangeCodec.Type.KEY_ACK -> {
                if (current.role != AcousticRendezvousPolicy.Role.INITIATOR ||
                    current.state !in setOf(
                        AcousticProtocolV2StateMachine.State.IDENTIFICATION,
                        AcousticProtocolV2StateMachine.State.KEY_ESTABLISHMENT
                    )
                ) return
                val nonce = identityInitiatorNonce ?: return
                if (message.peerNonce != nonce ||
                    !peerIdentityAllowed(local, message.senderEmail, message.ed25519PublicKey, message.x25519PublicKey) ||
                    !verifyIdentitySignature(local, message, message.ed25519PublicKey)
                ) {
                    failIdentityExchange(peerNodeId, sessionId, "key_ack_identity_or_signature_rejected")
                    return
                }
                val candidate = runCatching {
                    createIdentityContext(
                        local, message.senderEmail, message.ed25519PublicKey, message.x25519PublicKey,
                        nonce, message.senderNonce
                    )
                }.getOrElse {
                    failIdentityExchange(peerNodeId, sessionId, "x25519_derivation_failed")
                    return
                }
                if (!AcousticSessionKeyDerivation.verify(
                        candidate.sessionKey, "KEY_ACK", candidate.transcript, message.proof
                    )
                ) {
                    candidate.sessionKey.fill(0)
                    failIdentityExchange(peerNodeId, sessionId, "key_ack_proof_rejected")
                    return
                }
                reportPeerProtocolState(AcousticProtocolV2StateMachine.State.KEY_ESTABLISHMENT, "KEY_ACK", authenticated = true)
                if (identityContext == null) {
                    val keyState = protocolV2.identityVerified(peerNodeId, sessionId)
                    events.tryEmit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
                        "state" to keyState.state.name,
                        "peerNodeId" to peerNodeId,
                        "sessionId" to sessionId,
                        "reason" to "peer_key_ack_verified"
                    )))
                    protocolV2.keysEstablished(peerNodeId, sessionId)
                    events.tryEmit(AdapterEvent.Diagnostic("acoustic_key_exchange_completed", mapOf(
                        "peerNodeId" to peerNodeId, "sessionId" to sessionId
                    )))
                    events.tryEmit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
                        "state" to AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION.name,
                        "peerNodeId" to peerNodeId, "sessionId" to sessionId
                    )))
                    events.tryEmit(AdapterEvent.Diagnostic("acoustic_channel_validation_started", mapOf(
                        "peerNodeId" to peerNodeId, "sessionId" to sessionId
                    )))
                    identityContext = candidate
                } else {
                    candidate.sessionKey.fill(0)
                }
                if (!completeIdentityStage(peerNodeId, sessionId, "KEY_ACK")) return
                identityKeyAckReceived = true
                identityExchangeJob?.cancel()
                identityExchangeJob = scope?.launch { runInitiatorConfirmAndValidate(peerNodeId, sessionId) }
            }
            AcousticIdentityExchangeCodec.Type.KEY_CONFIRM -> {
                if (current.role != AcousticRendezvousPolicy.Role.RESPONDER ||
                    current.state !in setOf(
                        AcousticProtocolV2StateMachine.State.KEY_ESTABLISHMENT,
                        AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION
                    )
                ) return
                val active = context ?: return
                if (message.senderNonce != active.initiatorNonce ||
                    message.peerNonce != active.responderNonce ||
                    !verifyIdentitySignature(local, message, active.peerEd25519PublicKey) ||
                    !AcousticSessionKeyDerivation.verify(
                        active.sessionKey, "KEY_CONFIRM", active.transcript, message.proof
                    )
                ) {
                    failIdentityExchange(peerNodeId, sessionId, "key_confirm_proof_rejected")
                    return
                }
                reportPeerProtocolState(AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION, "KEY_CONFIRM", authenticated = true)
                if (!completeIdentityStage(peerNodeId, sessionId, "KEY_CONFIRM")) return
                if (protocolV2.snapshot().state == AcousticProtocolV2StateMachine.State.KEY_ESTABLISHMENT) {
                    protocolV2.keysEstablished(peerNodeId, sessionId)
                    events.tryEmit(AdapterEvent.Diagnostic("acoustic_key_exchange_completed", mapOf(
                        "peerNodeId" to peerNodeId, "sessionId" to sessionId
                    )))
                    events.tryEmit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
                        "state" to AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION.name,
                        "peerNodeId" to peerNodeId, "sessionId" to sessionId
                    )))
                    events.tryEmit(AdapterEvent.Diagnostic("acoustic_channel_validation_started", mapOf(
                        "peerNodeId" to peerNodeId, "sessionId" to sessionId
                    )))
                }
                if (!local.pinPeerKeysAfterConfirmation(
                        active.peerEmail, active.peerEd25519PublicKey, active.peerX25519PublicKey
                    )
                ) {
                    failIdentityExchange(peerNodeId, sessionId, "peer_trust_pin_rejected")
                    return
                }
                val ack = identityMessage(
                    local, AcousticIdentityExchangeCodec.Type.KEY_CONFIRM_ACK, peerNodeId, sessionId,
                    proof = AcousticSessionKeyDerivation.proof(active.sessionKey, "KEY_CONFIRM_ACK", active.transcript)
                )
                runCatching { sendIdentityMessage(ack) }
                    .onSuccess { armIdentityStageWatchdog(peerNodeId, sessionId, "CHANNEL_PROBE") }
                    .onFailure { error ->
                        if (error is CancellationException) throw error
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_identity_confirm_ack_failed", mapOf(
                            "reason" to error.javaClass.simpleName
                        )))
                    }
            }
            AcousticIdentityExchangeCodec.Type.KEY_CONFIRM_ACK -> {
                if (current.role != AcousticRendezvousPolicy.Role.INITIATOR ||
                    current.state !in setOf(
                        AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION,
                        AcousticProtocolV2StateMachine.State.CONNECTED
                    )
                ) return
                val active = context ?: return
                if (!verifyIdentitySignature(local, message, active.peerEd25519PublicKey) ||
                    !AcousticSessionKeyDerivation.verify(
                        active.sessionKey, "KEY_CONFIRM_ACK", active.transcript, message.proof
                    )
                ) {
                    failIdentityExchange(peerNodeId, sessionId, "key_confirm_ack_rejected")
                    return
                }
                reportPeerProtocolState(AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION, "KEY_CONFIRM_ACK", authenticated = true)
                if (!local.pinPeerKeysAfterConfirmation(
                        active.peerEmail, active.peerEd25519PublicKey, active.peerX25519PublicKey
                    )
                ) {
                    failIdentityExchange(peerNodeId, sessionId, "peer_trust_pin_rejected")
                    return
                }
                // The initiator binds only after it has verified the responder's
                // signed KEY_CONFIRM_ACK and matching session-key proof.
                bindTddPeer(peerNodeId, startPolling = true, source = "v2_identity_confirmed")
                if (!completeIdentityStage(peerNodeId, sessionId, "KEY_CONFIRM_ACK")) return
                identityConfirmAckReceived = true
                identityExchangeJob?.cancel()
                identityExchangeJob = scope?.launch { runInitiatorChannelProbe(peerNodeId, sessionId) }
            }
            AcousticIdentityExchangeCodec.Type.CHANNEL_PROBE -> {
                if (current.role != AcousticRendezvousPolicy.Role.RESPONDER ||
                    current.state !in setOf(
                        AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION,
                        AcousticProtocolV2StateMachine.State.CONNECTED
                    )
                ) return
                val active = context ?: return
                if (!verifyIdentitySignature(local, message, active.peerEd25519PublicKey) ||
                    !verifyEncryptedChannelProof(active, "CHANNEL_PROBE", message.proof, "MC-UT-CHANNEL-PROBE-v2")
                ) return
                reportPeerProtocolState(AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION, "CHANNEL_PROBE", authenticated = true)
                if (!completeIdentityStage(peerNodeId, sessionId, "CHANNEL_PROBE")) return
                // Receiving the initiator's first post-confirmation frame proves
                // it received KEY_CONFIRM_ACK; only now may the responder join TDD.
                bindTddPeer(peerNodeId, startPolling = true, source = "v2_identity_confirmed")
                val ack = identityMessage(
                    local, AcousticIdentityExchangeCodec.Type.CHANNEL_ACK, peerNodeId, sessionId,
                    proof = AcousticSessionKeyDerivation.encrypt(
                        active.sessionKey, "CHANNEL_ACK", active.transcript,
                        "MC-UT-CHANNEL-ACK-v2".toByteArray(Charsets.US_ASCII)
                    )
                )
                scope?.launch {
                    runCatching { sendIdentityMessage(ack) }
                        .onSuccess { armIdentityStageWatchdog(peerNodeId, sessionId, "CHANNEL_FINAL") }
                        .onFailure { error ->
                            if (error is CancellationException) throw error
                        }
                }
            }
            AcousticIdentityExchangeCodec.Type.CHANNEL_ACK -> {
                if (current.role != AcousticRendezvousPolicy.Role.INITIATOR ||
                    current.state !in setOf(
                        AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION,
                        AcousticProtocolV2StateMachine.State.CONNECTED
                    )
                ) return
                val active = context ?: return
                if (!verifyIdentitySignature(local, message, active.peerEd25519PublicKey) ||
                    !verifyEncryptedChannelProof(active, "CHANNEL_ACK", message.proof, "MC-UT-CHANNEL-ACK-v2")
                ) return
                reportPeerProtocolState(AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION, "CHANNEL_ACK", authenticated = true)
                if (!completeIdentityStage(peerNodeId, sessionId, "CHANNEL_ACK")) return
                identityChannelAckReceived = true
                identityExchangeJob?.cancel()
                identityExchangeJob = scope?.launch { runInitiatorChannelFinal(peerNodeId, sessionId) }
            }
            AcousticIdentityExchangeCodec.Type.CHANNEL_FINAL -> {
                if (current.role != AcousticRendezvousPolicy.Role.RESPONDER ||
                    current.state !in setOf(
                        AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION,
                        AcousticProtocolV2StateMachine.State.CONNECTED
                    )
                ) return
                val active = context ?: return
                if (!verifyIdentitySignature(local, message, active.peerEd25519PublicKey) ||
                    !verifyEncryptedChannelProof(active, "CHANNEL_FINAL", message.proof, "MC-UT-CHANNEL-FINAL-v2")
                ) return
                reportPeerProtocolState(AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION, "CHANNEL_FINAL", authenticated = true)
                if (!completeIdentityStage(peerNodeId, sessionId, "CHANNEL_FINAL")) return
                val ack = identityMessage(
                    local, AcousticIdentityExchangeCodec.Type.CHANNEL_FINAL_ACK, peerNodeId, sessionId,
                    proof = AcousticSessionKeyDerivation.encrypt(
                        active.sessionKey, "CHANNEL_FINAL_ACK", active.transcript,
                        "MC-UT-CHANNEL-FINAL-ACK-v2".toByteArray(Charsets.US_ASCII)
                    )
                )
                // Set before TX: the peer may receive the ACK and return CHANNEL_READY
                // while transmitPacket is still finishing its TDD turn.
                identityFinalAckSent = true
                scope?.launch {
                    runCatching { sendIdentityMessage(ack) }
                        .onSuccess { armIdentityStageWatchdog(peerNodeId, sessionId, "CHANNEL_READY") }
                        .onFailure { error ->
                            if (error is CancellationException) throw error
                            if (protocolV2.snapshot().state != AcousticProtocolV2StateMachine.State.CONNECTED) {
                                identityFinalAckSent = false
                            }
                            events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_final_ack_failed", mapOf(
                                "reason" to error.javaClass.simpleName
                            )))
                        }
                }
            }
            AcousticIdentityExchangeCodec.Type.CHANNEL_FINAL_ACK -> {
                if (current.role != AcousticRendezvousPolicy.Role.INITIATOR ||
                    current.state !in setOf(
                        AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION,
                        AcousticProtocolV2StateMachine.State.CONNECTED
                    )
                ) return
                val active = context ?: return
                if (!verifyIdentitySignature(local, message, active.peerEd25519PublicKey) ||
                    !verifyEncryptedChannelProof(active, "CHANNEL_FINAL_ACK", message.proof, "MC-UT-CHANNEL-FINAL-ACK-v2")
                ) return
                // CHANNEL_FINAL_ACK is the authenticated response to the MASTER's
                // outstanding TDD-POLL. Count it as the peer's response only after
                // its complete END/Roger/marker boundary has drained; otherwise the
                // MASTER times out, emits NACK, and can truncate CHANNEL_READY.
                if (localNodeId < peerNodeId) {
                    tddPollTracker.awaitingSequence()?.let { sequence ->
                        scheduleTddResponseCompletion(
                            peerNodeId, sequence, "IDENTITY_CHANNEL_FINAL_ACK"
                        )
                    }
                }
                if (!completeIdentityStage(peerNodeId, sessionId, "CHANNEL_FINAL_ACK")) return
                identityChannelFinalAckReceived = true
                reportPeerProtocolState(AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION, "CHANNEL_FINAL_ACK", authenticated = true)
                identityExchangeJob?.cancel()
                identityExchangeJob = scope?.launch { runInitiatorChannelReady(peerNodeId, sessionId) }
            }
            AcousticIdentityExchangeCodec.Type.CHANNEL_READY -> {
                if (current.role != AcousticRendezvousPolicy.Role.RESPONDER ||
                    current.state !in setOf(
                        AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION,
                        AcousticProtocolV2StateMachine.State.CONNECTED
                    )
                ) return
                if (current.state == AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION && !identityFinalAckSent) return
                val active = context ?: return
                if (!verifyIdentitySignature(local, message, active.peerEd25519PublicKey) ||
                    !verifyEncryptedChannelProof(active, "CHANNEL_READY", message.proof, "MC-UT-CHANNEL-READY-v2")
                ) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_identity_frame_rejected", mapOf(
                        "reason" to "channel_ready_signature_or_proof_rejected",
                        "peerNodeId" to peerNodeId,
                        "sessionId" to sessionId
                    )))
                    return
                }
                // The roles are independent of INITIATOR/RESPONDER. If the
                // RESPONDER is MASTER, CHANNEL_READY is its authenticated
                // peer response to the outstanding poll just as FINAL_ACK is
                // when the INITIATOR is MASTER.
                if (localNodeId < peerNodeId) {
                    tddPollTracker.awaitingSequence()?.let { sequence ->
                        scheduleTddResponseCompletion(peerNodeId, sequence, "IDENTITY_CHANNEL_READY")
                    }
                }
                if (!completeIdentityStage(peerNodeId, sessionId, "CHANNEL_READY")) return
                reportPeerProtocolState(AcousticProtocolV2StateMachine.State.CONNECTED, "CHANNEL_READY", authenticated = true)
                if (protocolV2.snapshot().state == AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION) {
                    markAcousticConnected(peerNodeId, sessionId, "RESPONDER")
                }
                if (protocolV2.snapshot().state != AcousticProtocolV2StateMachine.State.CONNECTED) return
                val readyAck = identityMessage(
                    local, AcousticIdentityExchangeCodec.Type.CHANNEL_READY_ACK, peerNodeId, sessionId,
                    proof = AcousticSessionKeyDerivation.encrypt(
                        active.sessionKey, "CHANNEL_READY_ACK", active.transcript,
                        "MC-UT-CHANNEL-READY-ACK-v2".toByteArray(Charsets.US_ASCII)
                    )
                )
                scope?.launch {
                    runCatching { sendIdentityMessage(readyAck) }
                        .onFailure { error ->
                            if (error is CancellationException) throw error
                            events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_ready_ack_failed", mapOf(
                                "reason" to error.javaClass.simpleName
                            )))
                        }
                }
            }
            AcousticIdentityExchangeCodec.Type.CHANNEL_READY_ACK -> {
                if (current.role != AcousticRendezvousPolicy.Role.INITIATOR ||
                    current.state !in setOf(
                        AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION,
                        AcousticProtocolV2StateMachine.State.CONNECTED
                    )
                ) return
                if (!identityChannelFinalAckReceived) return
                val active = context ?: return
                if (!verifyIdentitySignature(local, message, active.peerEd25519PublicKey) ||
                    !verifyEncryptedChannelProof(active, "CHANNEL_READY_ACK", message.proof, "MC-UT-CHANNEL-READY-ACK-v2")
                ) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_identity_frame_rejected", mapOf(
                        "reason" to "channel_ready_ack_signature_or_proof_rejected",
                        "peerNodeId" to peerNodeId,
                        "sessionId" to sessionId
                    )))
                    return
                }
                if (!completeIdentityStage(peerNodeId, sessionId, "CHANNEL_READY_ACK")) return
                identityReadyAckReceived = true
                reportPeerProtocolState(AcousticProtocolV2StateMachine.State.CONNECTED, "CHANNEL_READY_ACK", authenticated = true)
                markAcousticConnected(peerNodeId, sessionId, "INITIATOR")
            }
            AcousticIdentityExchangeCodec.Type.RETRAIN_REQUEST -> {
                if (current.state !in setOf(
                        AcousticProtocolV2StateMachine.State.CONNECTED,
                        AcousticProtocolV2StateMachine.State.RETRAINING
                    )
                ) return
                val active = context ?: return
                if (!verifyIdentitySignature(local, message, active.peerEd25519PublicKey) ||
                    !verifyEncryptedChannelProof(
                        active, "RETRAIN_REQUEST", message.proof, "MC-UT-RETRAIN-REQUEST-v2"
                    )
                ) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_retrain_request_rejected", mapOf(
                        "reason" to "signature_or_session_proof_invalid"
                    )))
                    return
                }
                if (message.proof == lastCompletedPeerRetrainingRequestProof ||
                    (pendingPeerRetrainingRequestProof != null &&
                        pendingPeerRetrainingRequestProof != message.proof)
                ) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_retrain_request_rejected", mapOf(
                        "reason" to "duplicate_or_conflicting_request"
                    )))
                    return
                }
                pendingPeerRetrainingRequestProof = message.proof
                if (current.state == AcousticProtocolV2StateMachine.State.CONNECTED) {
                    AcousticV2SessionRegistry.clear(localNodeId)
                } else if (current.state == AcousticProtocolV2StateMachine.State.RETRAINING &&
                    channelTrainingFinalized
                ) {
                    // Simultaneous local/peer retraining requests converge on the
                    // authenticated peer request; do not keep sending our own request.
                    retrainingRequestAccepted = true
                    retrainingRequestJob?.cancel()
                    retrainingRequestJob = null
                }
                val acceptProof = AcousticSessionKeyDerivation.encrypt(
                    active.sessionKey, "RETRAIN_ACCEPT", active.transcript,
                    ("MC-UT-RETRAIN-ACCEPT-v2:" + message.proof).toByteArray(Charsets.US_ASCII)
                )
                val accept = identityMessage(
                    local, AcousticIdentityExchangeCodec.Type.RETRAIN_ACCEPT,
                    peerNodeId, sessionId, proof = acceptProof
                )
                try {
                    sendIdentityMessage(accept)
                } catch (timeout: TimeoutCancellationException) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_retrain_accept_failed", mapOf(
                        "reason" to "transmit_timeout"
                    )))
                    return
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_retrain_accept_failed", mapOf(
                        "reason" to error.javaClass.simpleName
                    )))
                    return
                }
                if (current.state in setOf(
                        AcousticProtocolV2StateMachine.State.CONNECTED,
                        AcousticProtocolV2StateMachine.State.RETRAINING
                    )
                ) {
                    beginChannelRetraining(peerNodeId, sessionId, "peer_requested")
                }
                events.emit(AdapterEvent.Diagnostic("audio_dmt_retrain_request_accepted", mapOf(
                    "peerNodeId" to peerNodeId, "sessionId" to sessionId
                )))
            }
            AcousticIdentityExchangeCodec.Type.RETRAIN_ACCEPT -> {
                if (current.state !in setOf(
                        AcousticProtocolV2StateMachine.State.CONNECTED,
                        AcousticProtocolV2StateMachine.State.RETRAINING
                    )
                ) return
                val active = context ?: return
                val requestProof = activeRetrainingRequestProof ?: return
                if (!verifyIdentitySignature(local, message, active.peerEd25519PublicKey) ||
                    !verifyEncryptedChannelProof(
                        active, "RETRAIN_ACCEPT", message.proof,
                        "MC-UT-RETRAIN-ACCEPT-v2:" + requestProof
                    )
                ) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_retrain_accept_rejected", mapOf(
                        "reason" to "signature_or_session_proof_invalid"
                    )))
                    return
                }
                retrainingRequestAccepted = true
                retrainingRequestJob?.cancel()
                retrainingRequestJob = null
                if (current.state in setOf(
                        AcousticProtocolV2StateMachine.State.CONNECTED,
                        AcousticProtocolV2StateMachine.State.RETRAINING
                    )
                ) {
                    beginChannelRetraining(peerNodeId, sessionId, "request_accepted")
                }
                events.emit(AdapterEvent.Diagnostic("audio_dmt_retrain_accept_received", mapOf(
                    "peerNodeId" to peerNodeId, "sessionId" to sessionId
                )))
            }
        }
    }

    private suspend fun runInitiatorConfirmAndValidate(peerNodeId: String, sessionId: String) {
        val local = localAcousticIdentity()
        if (local == null) return failIdentityExchange(peerNodeId, sessionId, "local_identity_unavailable")
        val active = identityContext ?: return
        val confirm = identityMessage(
            local, AcousticIdentityExchangeCodec.Type.KEY_CONFIRM, peerNodeId, sessionId,
            senderNonce = active.initiatorNonce, peerNonce = active.responderNonce,
            proof = AcousticSessionKeyDerivation.proof(active.sessionKey, "KEY_CONFIRM", active.transcript)
        )
        repeat(IDENTITY_MAX_ATTEMPTS) { attempt ->
            if (identityConfirmAckReceived) return
            if (protocolV2.snapshot().sessionId != sessionId) return
            runCatching { sendIdentityMessage(confirm) }.onFailure { error ->
                if (error is CancellationException) throw error
                events.emit(AdapterEvent.Diagnostic("audio_dmt_identity_confirm_failed", mapOf(
                    "attempt" to (attempt + 1).toString(), "reason" to error.javaClass.simpleName
                )))
            }
            if (attempt < IDENTITY_MAX_ATTEMPTS - 1 && !identityConfirmAckReceived) {
                emitIdentityStepRetry(peerNodeId, sessionId, "KEY_CONFIRM_ACK", attempt + 2)
                delay(IDENTITY_RETRY_DELAY_MS)
            }
        }
        if (!identityConfirmAckReceived) awaitIdentityStageResponse(peerNodeId, sessionId, "KEY_CONFIRM_ACK") { identityConfirmAckReceived }
        if (!identityConfirmAckReceived && protocolV2.snapshot().sessionId == sessionId) failIdentityExchange(peerNodeId, sessionId, "key_confirm_timeout")
    }

    private suspend fun runInitiatorChannelProbe(peerNodeId: String, sessionId: String) {
        val local = localAcousticIdentity()
        if (local == null) return failIdentityExchange(peerNodeId, sessionId, "local_identity_unavailable")
        val active = identityContext ?: return
        val probe = identityMessage(
            local, AcousticIdentityExchangeCodec.Type.CHANNEL_PROBE, peerNodeId, sessionId,
            proof = AcousticSessionKeyDerivation.encrypt(
                active.sessionKey, "CHANNEL_PROBE", active.transcript,
                "MC-UT-CHANNEL-PROBE-v2".toByteArray(Charsets.US_ASCII)
            )
        )
        repeat(IDENTITY_MAX_ATTEMPTS) { attempt ->
            if (identityChannelAckReceived) return
            if (protocolV2.snapshot().sessionId != sessionId) return
            runCatching { sendIdentityMessage(probe) }.onFailure { error ->
                if (error is CancellationException) throw error
                events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_probe_failed", mapOf(
                    "attempt" to (attempt + 1).toString(), "reason" to error.javaClass.simpleName
                )))
            }
            if (attempt < IDENTITY_MAX_ATTEMPTS - 1 && !identityChannelAckReceived) {
                emitIdentityStepRetry(peerNodeId, sessionId, "CHANNEL_ACK", attempt + 2)
                delay(IDENTITY_RETRY_DELAY_MS)
            }
        }
        if (!identityChannelAckReceived) awaitIdentityStageResponse(peerNodeId, sessionId, "CHANNEL_ACK") { identityChannelAckReceived }
        if (!identityChannelAckReceived && protocolV2.snapshot().sessionId == sessionId) failIdentityExchange(peerNodeId, sessionId, "channel_probe_timeout")
    }

    private suspend fun runInitiatorChannelFinal(peerNodeId: String, sessionId: String) {
        val local = localAcousticIdentity()
        if (local == null) return failIdentityExchange(peerNodeId, sessionId, "local_identity_unavailable")
        val active = identityContext ?: return
        val final = identityMessage(
            local, AcousticIdentityExchangeCodec.Type.CHANNEL_FINAL, peerNodeId, sessionId,
            proof = AcousticSessionKeyDerivation.encrypt(
                active.sessionKey, "CHANNEL_FINAL", active.transcript,
                "MC-UT-CHANNEL-FINAL-v2".toByteArray(Charsets.US_ASCII)
            )
        )
        repeat(IDENTITY_MAX_ATTEMPTS) { attempt ->
            if (identityChannelFinalAckReceived) return
            if (protocolV2.snapshot().sessionId != sessionId) return
            runCatching { sendIdentityMessage(final) }.onFailure { error ->
                if (error is CancellationException) throw error
                events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_final_failed", mapOf(
                    "attempt" to (attempt + 1).toString(), "reason" to error.javaClass.simpleName
                )))
            }
            if (attempt < IDENTITY_MAX_ATTEMPTS - 1 && !identityChannelFinalAckReceived) {
                emitIdentityStepRetry(peerNodeId, sessionId, "CHANNEL_FINAL_ACK", attempt + 2)
                delay(IDENTITY_RETRY_DELAY_MS)
            }
        }
        if (!identityChannelFinalAckReceived) awaitIdentityStageResponse(peerNodeId, sessionId, "CHANNEL_FINAL_ACK") { identityChannelFinalAckReceived }
        if (!identityChannelFinalAckReceived && protocolV2.snapshot().sessionId == sessionId) failIdentityExchange(peerNodeId, sessionId, "channel_final_timeout")
    }

    private suspend fun runInitiatorChannelReady(peerNodeId: String, sessionId: String) {
        val local = localAcousticIdentity()
        if (local == null) return failIdentityExchange(peerNodeId, sessionId, "local_identity_unavailable")
        val active = identityContext ?: return
        val ready = identityMessage(
            local, AcousticIdentityExchangeCodec.Type.CHANNEL_READY, peerNodeId, sessionId,
            proof = AcousticSessionKeyDerivation.encrypt(
                active.sessionKey, "CHANNEL_READY", active.transcript,
                "MC-UT-CHANNEL-READY-v2".toByteArray(Charsets.US_ASCII)
            )
        )
        repeat(IDENTITY_MAX_ATTEMPTS) { attempt ->
            if (identityReadyAckReceived) return
            if (protocolV2.snapshot().sessionId != sessionId) return
            runCatching { sendIdentityMessage(ready) }.onFailure { error ->
                if (error is CancellationException) throw error
                events.emit(AdapterEvent.Diagnostic("audio_dmt_channel_ready_failed", mapOf(
                    "attempt" to (attempt + 1).toString(), "reason" to error.javaClass.simpleName
                )))
            }
            if (attempt < IDENTITY_MAX_ATTEMPTS - 1 && !identityReadyAckReceived) {
                emitIdentityStepRetry(peerNodeId, sessionId, "CHANNEL_READY_ACK", attempt + 2)
                delay(IDENTITY_RETRY_DELAY_MS)
            }
        }
        if (!identityReadyAckReceived) awaitIdentityStageResponse(peerNodeId, sessionId, "CHANNEL_READY_ACK") { identityReadyAckReceived }
        if (!identityReadyAckReceived && protocolV2.snapshot().sessionId == sessionId) failIdentityExchange(peerNodeId, sessionId, "channel_ready_timeout")
    }

    private fun verifyEncryptedChannelProof(
        context: IdentityExchangeContext,
        label: String,
        encoded: String,
        expectedPlaintext: String
    ): Boolean {
        val plaintext = AcousticSessionKeyDerivation.decrypt(
            context.sessionKey, label, context.transcript, encoded
        ) ?: return false
        return plaintext.contentEquals(expectedPlaintext.toByteArray(Charsets.US_ASCII))
    }

    private fun markAcousticConnected(peerNodeId: String, sessionId: String, role: String) {
        val state = protocolV2.snapshot()
        if (state.peerNodeId != peerNodeId || state.sessionId != sessionId) return
        if (state.state == AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION) {
            cancelIdentityWatchdogs()
            val active = identityContext ?: return
            val local = localAcousticIdentity()
            if (local == null || !local.ensurePeerChat(active.peerEmail)) {
                failIdentityExchange(peerNodeId, sessionId, "authenticated_chat_commit_failed")
                return
            }
            identityStageTimeoutJob?.cancel()
            identityStageTimeoutJob = null
            protocolV2.channelValidated(peerNodeId, sessionId)
            events.tryEmit(AdapterEvent.Diagnostic("acoustic_channel_validation_completed", mapOf(
                "peerNodeId" to peerNodeId, "sessionId" to sessionId
            )))
            events.tryEmit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
                "state" to AcousticProtocolV2StateMachine.State.CONNECTED.name,
                "peerNodeId" to peerNodeId, "sessionId" to sessionId
            )))
            AcousticV2SessionRegistry.markConnected(localNodeId, peerNodeId, sessionId)
            events.tryEmit(AdapterEvent.Diagnostic("acoustic_connected", mapOf(
                "peerNodeId" to peerNodeId, "sessionId" to sessionId, "role" to role
            )))
            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_acoustic_connected", mapOf(
                "peerNodeId" to peerNodeId, "sessionId" to sessionId, "role" to role,
                "state" to protocolV2.snapshot().state.name,
                "identityAuthenticated" to "true",
                "sessionKeyFingerprint" to identityContext?.sessionKey?.let(AcousticSessionKeyDerivation::fingerprint).orEmpty()
            )))
        }
    }

    private fun failIdentityExchange(peerNodeId: String, sessionId: String, reason: String) {
        cancelIdentityWatchdogs()
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_identity_exchange_failed", mapOf(
            "peerNodeId" to peerNodeId, "sessionId" to sessionId, "reason" to reason
        )))
        events.tryEmit(AdapterEvent.Diagnostic("acoustic_connection_failed", mapOf(
            "peerNodeId" to peerNodeId, "sessionId" to sessionId, "reason" to reason,
            "stage" to "identity_or_validation"
        )))
        events.tryEmit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
            "state" to AcousticProtocolV2StateMachine.State.RECOVERY.name,
            "peerNodeId" to peerNodeId, "sessionId" to sessionId
        )))
        markConnectionLost("identity_exchange_${reason}")
    }

    private fun failChannelTraining(peerNodeId: String, sessionId: String, reason: String) {
        val state = protocolV2.snapshot()
        if (state.peerNodeId != peerNodeId || state.sessionId != sessionId ||
            (state.state !in setOf(
                AcousticProtocolV2StateMachine.State.CHANNEL_TRAINING,
                AcousticProtocolV2StateMachine.State.IDENTIFICATION,
                AcousticProtocolV2StateMachine.State.RETRAINING
            ) && !(state.state == AcousticProtocolV2StateMachine.State.CONNECTED && !channelTrainingFinalized))
        ) return
        events.tryEmit(AdapterEvent.Diagnostic("TRAINING_SESSION_FAILED", mapOf(
            "peerNodeId" to peerNodeId,
            "sessionId" to sessionId,
            "reason" to reason,
            "state" to state.state.name
        )))
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_channel_training_failed", mapOf(
            "peerNodeId" to peerNodeId, "sessionId" to sessionId, "reason" to reason,
            "state" to state.state.name
        )))
        events.tryEmit(AdapterEvent.Diagnostic("acoustic_connection_failed", mapOf(
            "peerNodeId" to peerNodeId, "sessionId" to sessionId, "reason" to reason,
            "stage" to "channel_training"
        )))
        events.tryEmit(AdapterEvent.Diagnostic("acoustic_state_changed", mapOf(
            "state" to AcousticProtocolV2StateMachine.State.RECOVERY.name,
            "peerNodeId" to peerNodeId, "sessionId" to sessionId
        )))
        resetTrainingState()
        activeDmtProfile = DmtOfdmCodec.DEFAULT_PROFILE
        candidateDmtProfile = null
        protocolV2.connectionLost()
        scope?.launch {
            delay(Random.nextLong(150L, 451L))
            restartDiscoveryAfterRecovery()
        }
    }

    private suspend fun transmitPacket(
        packet: ByteArray,
        frameId: String,
        tddControl: Boolean = false,
        tddPollPeerNodeId: String? = null
    ) {
        val sendJob = currentCoroutineContext()[Job]
        // Register ordinary sends before queueing on tddTurnMutex. This closes the
        // race where a POLL handler could reserve an ACK while a send was already
        // waiting to acquire the turn mutex.
        val sendAdmission = if (!tddControl) tddAdmissionGate.registerSend() else null
        try {
            sendAdmission?.let { tddAdmissionGate.awaitAckTurn(it) }
            var peer: String? = null
            var coordinated = false
            var slave = false
            var grant: Long? = null
            var waitForPeerTurn = false
            var ownedPollSequence: Long? = null
            tddTurnMutex.withLock {
            try {
                if (channelSurveyActive && !frameId.startsWith("CHANNEL-SURVEY-") &&
            !frameId.startsWith("RENDEZVOUS-CONFIRM-ACK-")) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_tx_blocked_by_channel_survey", mapOf(
                        "frameId" to frameId,
                        "reason" to "exclusive_survey_ownership"
                    )))
                    throw IllegalStateException("Акустический канал занят тестом частот")
                }
                // Resolve the authenticated peer only after entering the serialized turn.
                // A KEY_ACK may bind the peer while this transfer is queued; taking the
                // snapshot before the mutex incorrectly leaves the first post-bootstrap
                // frame in UNCOORDINATED mode.
                peer = tddPeerNodeId
                coordinated = peer != null && peer != localNodeId
                slave = coordinated && localNodeId > peer!!
                if (slave && !tddControl) {
                    grant = withTimeout(AcousticTddTiming.GRANT_TIMEOUT_MS) { tddGrant.receive() }
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_grant_consumed", mapOf(
                        "peerNodeId" to (peer ?: "none"),
                        "sequence" to (grant?.toString() ?: "none"),
                        "frameId" to frameId
                    )))
                }
                if (!frameId.startsWith("CALLSIGN-")) awaitPeerTurnBoundary()
                transmitMutex.withLock {
                    activeSendJob = sendJob
                    activeFrameId = frameId
                    val receiverWasActive = receiverJob?.isActive == true &&
                        recording?.isRecording == true
                    val resumeReceiver = pauseReceiverForTransmission()
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_receiver_paused_for_tx", mapOf(
                        "frameId" to frameId,
                        "receiverRequested" to resumeReceiver.toString(),
                        "receiverWasActive" to receiverWasActive.toString()
                    )))
                    try {
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_tx_decision", mapOf(
                            "role" to if (!coordinated) "UNCOORDINATED" else if (slave) "SLAVE" else "MASTER",
                            "peerNodeId" to (peer ?: "none"), "grantSequence" to (grant?.toString() ?: "none"),
                            "frameId" to frameId, "tddControl" to tddControl.toString()
                        )))
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_turn_started", mapOf("frameId" to frameId)))
                        val packetToTransmit = if (tddPollPeerNodeId != null) {
                            require(coordinated && !slave && peer == tddPollPeerNodeId) {
                                "Only the current acoustic MASTER may poll its bound peer"
                            }
                            while (tddResponseCompleted.tryReceive().isSuccess) { }
                            val sequence = tddPollTracker.begin()
                            ownedPollSequence = sequence
                            events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_poll_tx_started", mapOf(
                                "peerNodeId" to tddPollPeerNodeId, "sequence" to sequence.toString()
                            )))
                            encodeAuthenticatedTddPoll(tddPollPeerNodeId, sequence)
                        } else packet
                        val markedOutgoing = AcousticTurnMarkerCodec.unwrap(packetToTransmit)
                        val isBeacon = markedOutgoing?.type == PACKET_CALLSIGN || frameId.startsWith("CALLSIGN-")
                        val requiresRogerBeep = settingsProvider().rogerBeepEnabled && !isBeacon && tddPollPeerNodeId == null
                        val framedOutgoing = if (markedOutgoing != null && !isBeacon) {
                            AcousticTurnMarkerCodec.wrap(markedOutgoing.type, markedOutgoing.payload, requiresRogerBeep)
                        } else packetToTransmit
                        withTimeout(MAX_TRANSMISSION_TIME_MS) { transmit(framedOutgoing) }
                        if (tddPollPeerNodeId != null) {
                            // READY accompanies an authenticated POLL. The POLL, not this tone,
                            // is the only permission for the peer to begin its response.
                            withTimeout(AcousticAudioPlaybackPolicy.controlToneTimeoutMs(AcousticControlToneCodec.DURATION_MS, DMT_STREAM_TRAILING_QUIET_GUARD_MS)) { transmitControlTone(AcousticControlTone.READY, frameId) }
                        }
                        if (!isBeacon && tddPollPeerNodeId == null) {
                            // Acoustic ACK mirrors an already authenticated DMT/TDD ACK frame;
                            // it is a physical cue, not a standalone grant.
                            if (markedOutgoing?.type == PACKET_TDD_ACK) {
                                withTimeout(AcousticAudioPlaybackPolicy.controlToneTimeoutMs(AcousticControlToneCodec.DURATION_MS, DMT_STREAM_TRAILING_QUIET_GUARD_MS)) { transmitControlTone(AcousticControlTone.ACK, frameId) }
                            }
                            // END announces that payload TX has drained and this endpoint is
                            // about to return to RX. TDD POLL/ACK remains authoritative.
                            withTimeout(AcousticAudioPlaybackPolicy.controlToneTimeoutMs(AcousticControlToneCodec.DURATION_MS, DMT_STREAM_TRAILING_QUIET_GUARD_MS)) { transmitControlTone(AcousticControlTone.END, frameId) }
                            if (requiresRogerBeep) {
                                withTimeout(MAX_TRANSMISSION_TIME_MS) { transmitRogerBeep(frameId) }
                            } else {
                                delay(ROGER_BEEP_DISABLED_GUARD_MS)
                                events.emit(AdapterEvent.Diagnostic("audio_dmt_turn_guard_elapsed", mapOf(
                                    "frameId" to frameId, "guardMs" to ROGER_BEEP_DISABLED_GUARD_MS.toString()
                                )))
                            }
                        }
                        // MASTER must hand the channel to SLAVE after every
                        // addressed frame, including KEY_ACK/KEY_CONFIRM control frames.
                        // Waiting for a peer response without first sending POLL leaves
                        // the SLAVE unable to transmit and deadlocks first contact.
                        if (AcousticTddTurnPolicy.shouldMasterPollAfterFrame(coordinated, slave, tddPollPeerNodeId != null)) {
                            while (tddResponseCompleted.tryReceive().isSuccess) { }
                            val sequence = tddPollTracker.begin()
                            ownedPollSequence = sequence
                            transmit(encodeAuthenticatedTddPoll(peer!!, sequence))
                            events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_poll_sent", mapOf(
                                "peerNodeId" to (peer ?: "none"), "sequence" to sequence.toString(),
                                "afterFrameId" to frameId, "afterControl" to tddControl.toString()
                            )))
                            waitForPeerTurn = true
                        }
                        if (tddPollPeerNodeId != null) {
                            events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_poll_sent", mapOf(
                                "peerNodeId" to tddPollPeerNodeId, "sequence" to (ownedPollSequence?.toString() ?: "none")
                            )))
                            waitForPeerTurn = true
                        }
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_turn_ended", mapOf("frameId" to frameId)))
                    } finally {
                        activeSendJob = null
                        activeFrameId = null
                        activeTrack = null
                        if (resumeReceiver) {
                            withContext(NonCancellable + Dispatchers.IO) {
                                resumeReceiverAfterTransmission(frameId)
                            }
                        }
                    }
                }
                if (waitForPeerTurn) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_waiting_peer_turn", mapOf(
                        "peerNodeId" to (peer ?: tddPollPeerNodeId ?: "none"), "frameId" to frameId,
                        "sequence" to (ownedPollSequence?.toString() ?: "none"), "transmitMutexReleased" to "true"
                    )))
                    val response = withTimeoutOrNull(AcousticTddTiming.RESPONSE_TIMEOUT_MS) { tddResponseCompleted.receive() }
                    events.emit(AdapterEvent.Diagnostic(
                        if (response != null) "audio_dmt_tdd_peer_turn_completed" else "audio_dmt_tdd_response_timeout",
                        mapOf("peerNodeId" to (peer ?: tddPollPeerNodeId ?: "none"), "frameId" to frameId,
                            "sequence" to (ownedPollSequence?.toString() ?: "none"))
                    ))
                    if (response == null && coordinated && !slave) {
                        // Only the authenticated TDD master may send a timeout NACK here:
                        // it owns the outstanding poll turn and the peer is expected to be RX.
                        transmitStandaloneControlTone(AcousticControlTone.NACK, frameId)
                    }
                }
            } finally {
                ownedPollSequence?.let { sequence ->
                    tddPollTracker.complete(sequence)
                    ownedPollSequence = null
                }
            }
        }
        } finally {
            sendAdmission?.let { tddAdmissionGate.completeSend(it) }
        }
    }

    private fun bindTddPeer(peerNodeId: String, startPolling: Boolean = true, source: String = "unknown") {
        if (peerNodeId.isBlank() || peerNodeId == localNodeId) return
        if (!peerNodeId.matches(Regex("ed25519:[0-9a-f]{64}"))) {
            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_tdd_peer_bind_rejected", mapOf(
                "reason" to "peer_identity_not_confirmed_ed25519", "peerNodeId" to peerNodeId.take(80), "source" to source
            )))
            return
        }
        val previous = tddPeerNodeId
        if (previous != null && previous != peerNodeId) {
            events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_tdd_peer_bind_rejected", mapOf(
                "reason" to "peer_already_bound", "peerNodeId" to peerNodeId, "boundPeerNodeId" to previous, "source" to source
            )))
            return
        }
        tddPeerNodeId = peerNodeId
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_tdd_role_selected", mapOf(
            "peerNodeId" to peerNodeId, "localNodeId" to localNodeId,
            "role" to if (localNodeId < peerNodeId) "MASTER" else "SLAVE", "source" to source
        )))
        if (startPolling && localNodeId < peerNodeId) startTddPolling(peerNodeId)
    }

    private fun startTddPolling(peerNodeId: String) {
        val activeScope = scope ?: return
        if (tddPollJob?.isActive == true) return
        tddPollJob = activeScope.launch {
            while (isActive && settingsProvider().enabled && tddPeerNodeId == peerNodeId) {
                delay(AcousticTddTiming.POLL_INTERVAL_MS)
                runCatching {
                    transmitPacket(
                        packet = byteArrayOf(0),
                        frameId = "TDD-POLL",
                        tddControl = true,
                        tddPollPeerNodeId = peerNodeId
                    )
                }
                    .onFailure { error ->
                        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_tdd_poll_failed", mapOf(
                            "reason" to error.javaClass.simpleName
                        )))
                        if (error.message?.contains("turn completion signal was not detected") == true &&
                            protocolV2.snapshot().state != AcousticProtocolV2StateMachine.State.RECOVERY
                        ) {
                            markConnectionLost("turn_signal_not_detected")
                            return@launch
                        }
                    }
            }
        }
    }

    private fun resetPeerTurnBoundaryAfterChannelSurvey(peerNodeId: String, sessionId: String) {
        lastPeerPacketReceivedAtMs = 0L
        lastPeerRogerBeepReceivedAtMs = 0L
        lastPeerRogerAudioDetectedAtMs = 0L
        lastPeerEndToneReceivedAtMs = 0L
        lastPeerPacketRequiresRogerBeep = false
        events.tryEmit(AdapterEvent.Diagnostic("audio_dmt_peer_turn_boundary_reset", mapOf(
            "reason" to "channel_survey_completed",
            "peerNodeId" to peerNodeId,
            "sessionId" to sessionId
        )))
    }

    private fun peerTurnBoundaryReady(): Boolean {
        val packetAt = lastPeerPacketReceivedAtMs
        if (packetAt <= 0L) return true
        if (!AcousticTurnBoundaryPolicy.hasCompletionSignal(
                packetAt, lastPeerEndToneReceivedAtMs, lastPeerRogerAudioDetectedAtMs
            )
        ) return false
        return AcousticTurnBoundaryPolicy.guardRemainingMs(
            packetAt, lastPeerEndToneReceivedAtMs, lastPeerRogerAudioDetectedAtMs,
            System.currentTimeMillis(), AcousticControlToneCodec.RX_GUARD_MS.toLong()
        ) == 0L
    }

    private suspend fun awaitPeerTurnBoundary() {
        while (true) {
            val packetAt = lastPeerPacketReceivedAtMs
            if (packetAt <= 0L) return
            val deadline = packetAt + ROGER_BEEP_WAIT_TIMEOUT_MS
            while (!AcousticTurnBoundaryPolicy.hasCompletionSignal(
                    packetAt, lastPeerEndToneReceivedAtMs, lastPeerRogerAudioDetectedAtMs
                ) &&
                lastPeerPacketReceivedAtMs == packetAt &&
                System.currentTimeMillis() < deadline
            ) delay(20L)
            if (lastPeerPacketReceivedAtMs != packetAt) continue
            if (!AcousticTurnBoundaryPolicy.hasCompletionSignal(
                    packetAt, lastPeerEndToneReceivedAtMs, lastPeerRogerAudioDetectedAtMs
                )
            ) {
                val waitedMs = (System.currentTimeMillis() - packetAt).coerceAtLeast(0L)
                events.emit(AdapterEvent.Diagnostic("audio_dmt_turn_boundary_timeout", mapOf(
                    "reason" to "turn_signal_not_detected",
                    "waitedMs" to waitedMs.toString(),
                    "timeoutMs" to ROGER_BEEP_WAIT_TIMEOUT_MS.toString(),
                    "endToneAtMs" to lastPeerEndToneReceivedAtMs.toString(),
                    "rogerAudioAtMs" to lastPeerRogerAudioDetectedAtMs.toString()
                )))
                markConnectionLost("turn_signal_not_detected")
                throw IllegalStateException("Acoustic turn completion signal was not detected")
            }
            val latestSignalAt = AcousticTurnBoundaryPolicy.latestCompletionSignalAt(
                packetAt, lastPeerEndToneReceivedAtMs, lastPeerRogerAudioDetectedAtMs
            )
            val guardRemaining = AcousticTurnBoundaryPolicy.guardRemainingMs(
                packetAt, lastPeerEndToneReceivedAtMs, lastPeerRogerAudioDetectedAtMs,
                System.currentTimeMillis(), AcousticControlToneCodec.RX_GUARD_MS.toLong()
            )
            if (guardRemaining > 0L) delay(guardRemaining)
            if (lastPeerPacketReceivedAtMs != packetAt) continue
            events.emit(AdapterEvent.Diagnostic("audio_dmt_turn_boundary_signal_completed", mapOf(
                "signalAtMs" to latestSignalAt.toString(),
                "endToneAtMs" to lastPeerEndToneReceivedAtMs.toString(),
                "rogerAudioAtMs" to lastPeerRogerAudioDetectedAtMs.toString(),
                "digitalRogerMarkerOptional" to "true",
                "guardMs" to AcousticControlToneCodec.RX_GUARD_MS.toString()
            )))
            // Before authenticated TDD binding, the peer has no POLL/grant gate.
            // Give its AudioRecord time to restart after its speaker finishes.
            if (tddPeerNodeId == null) {
                delay(AcousticTddTiming.PEER_TURN_GUARD_MS)
                if (lastPeerPacketReceivedAtMs != packetAt) continue
            }
            return
        }
    }

    /**
     * A decoded DMT packet is not the end of a half-duplex response turn. The
     * receiver must detect at least one of END (4100 Hz), Roger first (1123 Hz),
     * or Roger second (865 Hz), then complete the RX guard. The digital marker
     * is supplemental and is not required for turn completion.
     */
    private fun scheduleTddResponseCompletion(
        peerNodeId: String,
        sequence: Long,
        responseType: String
    ) {
        if (tddResponseBoundarySequence == sequence && tddResponseBoundaryJob?.isActive == true) return
        val activeScope = scope ?: return
        tddResponseBoundarySequence = sequence
        tddResponseBoundaryJob = activeScope.launch {
            try {
                events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_response_waiting_boundary", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sequence" to sequence.toString(),
                    "responseType" to responseType
                )))
                awaitPeerTurnBoundary()
                if (tddPeerNodeId != peerNodeId || tddPollTracker.awaitingSequence() != sequence) {
                    events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_response_boundary_stale", mapOf(
                        "peerNodeId" to peerNodeId,
                        "sequence" to sequence.toString(),
                        "responseType" to responseType
                    )))
                    return@launch
                }
                events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_response_boundary_completed", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sequence" to sequence.toString(),
                    "responseType" to responseType
                )))
                tddResponseCompleted.trySend(Unit)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                events.emit(AdapterEvent.Diagnostic("audio_dmt_tdd_response_boundary_failed", mapOf(
                    "peerNodeId" to peerNodeId,
                    "sequence" to sequence.toString(),
                    "responseType" to responseType,
                    "reason" to error.javaClass.simpleName,
                    "message" to (error.message ?: "").take(160)
                )))
            } finally {
                if (tddResponseBoundarySequence == sequence) {
                    tddResponseBoundarySequence = null
                    tddResponseBoundaryJob = null
                }
            }
        }
    }

    private fun framePeerForTdd(): String? = tddPeerNodeId

    private fun encodeAuthenticatedTddPoll(peerNodeId: String, sequence: Long): ByteArray {
        val snapshot = protocolV2.snapshot()
        val sessionId = snapshot.sessionId
            ?: throw IllegalStateException("Authenticated TDD session ID is unavailable")
        require(snapshot.peerNodeId == peerNodeId) { "TDD peer does not match active v2 session" }
        val sessionKey = identityContext?.sessionKey?.copyOf()
            ?: throw IllegalStateException("Authenticated TDD session key is unavailable")
        return try {
            AcousticTddPollCodec.encode(localNodeId, peerNodeId, sessionId, sequence, sessionKey)
        } finally {
            sessionKey.fill(0)
        }
    }

    private fun encodeAuthenticatedTddAck(poll: AcousticTddPollCodec.Poll): ByteArray {
        val snapshot = protocolV2.snapshot()
        val sessionId = snapshot.sessionId
            ?: throw IllegalStateException("Authenticated TDD session ID is unavailable")
        require(sessionId == poll.sessionId && snapshot.peerNodeId == poll.senderNodeId) {
            "TDD ACK does not match active v2 session"
        }
        val sessionKey = identityContext?.sessionKey?.copyOf()
            ?: throw IllegalStateException("Authenticated TDD session key is unavailable")
        return try {
            AcousticTddPollCodec.encodeAck(
                localNodeId, poll.senderNodeId, sessionId, poll.sequence, sessionKey
            )
        } finally {
            sessionKey.fill(0)
        }
    }

    private fun decodeAuthenticatedTddControl(
        payload: ByteArray,
        acknowledgement: Boolean
    ): AcousticTddPollCodec.Poll? {
        val sessionId = protocolV2.snapshot().sessionId ?: return null
        val sessionKey = identityContext?.sessionKey?.copyOf() ?: return null
        if (sessionKey.size != 32) {
            sessionKey.fill(0)
            return null
        }
        return try {
            if (acknowledgement) {
                AcousticTddPollCodec.decodeAckPayload(payload, sessionId, sessionKey)
            } else {
                AcousticTddPollCodec.decodePayload(payload, sessionId, sessionKey)
            }
        } finally {
            sessionKey.fill(0)
        }
    }

    private suspend fun transmit(packet: ByteArray) {
        require(packet.size <= DmtOfdmCodec.MAX_PAYLOAD_BYTES)
        val settings = settingsProvider().normalized()
        val autoGain = if (settings.automaticTuning) autoGainController.transmitGain else 1.0
        val amplitude = (settings.transmitVolumePercent / 100.0 * autoGain).coerceIn(0.05, 1.0)
        val packetType = AcousticTurnMarkerCodec.unwrap(packet)?.type
        val firstBin = if (packetType == PACKET_CALLSIGN) {
            DmtOfdmCodec.DEFAULT_FIRST_BIN
        } else {
            DmtOfdmCodec.DEFAULT_FIRST_BIN
        }
        val modemSamples = DmtOfdmCodec.modulate(packet, amplitude, activeDmtProfile, firstBin)
        events.emit(AdapterEvent.Diagnostic("audio_dmt_frequency_profile_selected", mapOf(
            "frameId" to (activeFrameId ?: "unknown"),
            "packetType" to (packetType?.toString() ?: "unmarked"),
            "firstFrequencyHz" to DmtOfdmCodec.frequencyHzForSubcarrier(0, firstBin).toString(),
            "lastFrequencyHz" to DmtOfdmCodec.frequencyHzForSubcarrier(DmtOfdmCodec.SUBCARRIER_COUNT - 1, firstBin).toString(),
            "firstBin" to firstBin.toString(),
            "subcarriers" to DmtOfdmCodec.SUBCARRIER_COUNT.toString()
        )))
        playPcm(modemSamples, packet.size, "DMT_OFDM_QPSK")
    }

    private suspend fun playPcm(samples: ShortArray, payloadBytes: Int, modulation: String) =
        withContext(Dispatchers.IO) {
            require(samples.isNotEmpty()) { "Audio output sample buffer is empty" }
            val context = appContext ?: throw IllegalStateException("Audio adapter is not initialized")
            val minimum = audioIo.minOutputBufferSize(SAMPLE_RATE)
            require(minimum > 0) { "Audio output is unavailable: minBuffer=$minimum" }
            val bufferBytes = AcousticAudioPlaybackPolicy.outputBufferBytes(minimum, samples.size, SAMPLE_RATE / 4 * Short.SIZE_BYTES)
            val track = audioIo.createOutput(context, SAMPLE_RATE, bufferBytes)
            try {
                require(track.initialized) { "AudioTrack initialization failed" }
                require(track.sampleRate == SAMPLE_RATE) {
                    "AudioTrack sample rate mismatch: requested=$SAMPLE_RATE actual=${track.sampleRate}"
                }
                track.setVolume(1.0f)
                activeTrack = track
                track.play()
                val outputInfo = audioIo.outputDiagnostics(context, track)
                events.emit(AdapterEvent.Diagnostic("audio_dmt_waveform_started", mapOf(
                    "payloadBytes" to payloadBytes.toString(),
                    "samples" to samples.size.toString(),
                    "durationMs" to (samples.size * 1000L / SAMPLE_RATE).toString(),
                    "sampleRate" to SAMPLE_RATE.toString(),
                    "fftSize" to DmtOfdmCodec.FFT_SIZE.toString(),
                    "cyclicPrefix" to DmtOfdmCodec.CYCLIC_PREFIX_SAMPLES.toString(),
                    "subcarriers" to DmtOfdmCodec.SUBCARRIER_COUNT.toString(),
                    "modulation" to modulation,
                    "bufferBytes" to bufferBytes.toString()
                ) + outputInfo))
                var offset = 0
                while (offset < samples.size) {
                    currentCoroutineContext().ensureActive()
                    val count = track.write(samples, offset, minOf(2_048, samples.size - offset))
                    if (count <= 0) throw IllegalStateException("AudioTrack write failed: $count")
                    offset += count
                }
                val expectedFrames = samples.size
                val expectedDurationMs = samples.size * 1_000L / SAMPLE_RATE
                val playbackDeadline = System.nanoTime() +
                    ((expectedDurationMs + AcousticAudioPlaybackPolicy.PLAYBACK_HEAD_TIMEOUT_GRACE_MS) * 1_000_000L)
                var playbackHead = 0
                var playbackComplete = false
                var lastPlaybackDiagnosticNs = System.nanoTime()
                val playbackStartedNs = lastPlaybackDiagnosticNs
                while (!playbackComplete) {
                    currentCoroutineContext().ensureActive()
                    playbackHead = track.playbackHeadPosition
                    val nowNs = System.nanoTime()
                    val elapsedMs = (nowNs - playbackStartedNs) / 1_000_000L
                    playbackComplete = AcousticAudioPlaybackPolicy.isPlaybackComplete(
                        playbackHead, expectedFrames, elapsedMs, expectedDurationMs, track.isPlaying
                    )
                    if (playbackComplete && playbackHead < expectedFrames) {
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_playback_head_fallback", mapOf(
                            "playbackHeadFrames" to playbackHead.toString(),
                            "expectedFrames" to expectedFrames.toString(),
                            "elapsedMs" to elapsedMs.toString(),
                            "expectedDurationMs" to expectedDurationMs.toString(),
                            "playState" to track.isPlaying.toString()
                        )))
                    }
                    if (nowNs - lastPlaybackDiagnosticNs >= 250_000_000L) {
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_playback_progress", mapOf(
                            "playbackHeadFrames" to playbackHead.toString(),
                            "expectedFrames" to expectedFrames.toString(),
                            "playState" to track.isPlaying.toString(),
                            "bufferBytes" to bufferBytes.toString(),
                            "elapsedMs" to elapsedMs.toString()
                        )))
                        lastPlaybackDiagnosticNs = nowNs
                    }
                    if (!playbackComplete && nowNs > playbackDeadline) {
                        val message = "AudioTrack playback timeout: head=$playbackHead expected=$expectedFrames playing=${track.isPlaying} bufferBytes=$bufferBytes samples=${samples.size}"
                        events.emit(AdapterEvent.Diagnostic("audio_dmt_playback_timeout", mapOf(
                            "message" to message,
                            "playbackHeadFrames" to playbackHead.toString(),
                            "expectedFrames" to expectedFrames.toString()
                        )))
                        throw IllegalStateException(message)
                    }
                    if (!playbackComplete) delay(10)
                }
                events.emit(AdapterEvent.Diagnostic("audio_dmt_waveform_completed", mapOf(
                    "samplesWritten" to offset.toString(),
                    "playbackHeadFrames" to playbackHead.toString(),
                    "expectedFrames" to expectedFrames.toString(),
                    "playState" to track.isPlaying.toString(),
                    "routedDevice" to (track.routedDeviceName ?: "unknown")
                )))
            } finally {
                if (activeTrack === track) activeTrack = null
                runCatching { if (track.isPlaying) track.stop() }
                track.release()
            }
            // DmtOfdmStreamDecoder closes a captured frame only after 70 ms of
            // trailing quiet. Each PCM segment (DMT, END tone, Baofeng beep,
            // digital Roger marker) must be separated so the next segment is
            // not appended to the previous decoder buffer.
            delay(DMT_STREAM_TRAILING_QUIET_GUARD_MS)
        }

    private fun stopTrack() {
        runCatching { activeTrack?.pause() }
        runCatching { activeTrack?.flush() }
        runCatching { activeTrack?.stop() }
    }

    private fun encodeDataPacket(frame: UtFrame): ByteArray =
        AcousticTurnMarkerCodec.wrap(PACKET_DATA, AcousticUtFrameCodec.encode(frame))

    private suspend fun transmitStandaloneControlTone(tone: AcousticControlTone, frameId: String) {
        transmitMutex.withLock {
            val resumeReceiver = pauseReceiverForTransmission()
            try {
                transmitControlTone(tone, frameId)
            } finally {
                if (resumeReceiver) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        resumeReceiverAfterTransmission("$frameId-${tone.name}")
                    }
                }
            }
        }
    }

    private suspend fun transmitControlTone(tone: AcousticControlTone, frameId: String) {
        val settings = settingsProvider().normalized()
        val autoGain = if (settings.automaticTuning) autoGainController.transmitGain else 1.0
        val amplitude = (settings.transmitVolumePercent / 100.0 * autoGain).coerceIn(0.05, 1.0)
        events.emit(AdapterEvent.Diagnostic("audio_dmt_control_tone_tx_started", mapOf(
            "frameId" to frameId,
            "command" to tone.name,
            "frequencyHz" to tone.frequencyHz.toString(),
            "durationMs" to AcousticControlToneCodec.DURATION_MS.toString(),
            "amplitude" to amplitude.toString()
        )))
        try {
            playPcm(
                AcousticControlToneCodec.generate(tone, SAMPLE_RATE, amplitude),
                0,
                "CONTROL_TONE_${tone.name}"
            )
        } catch (cancelled: CancellationException) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_control_tone_tx_failed", mapOf(
                "frameId" to frameId, "command" to tone.name,
                "reason" to if (cancelled is TimeoutCancellationException) "timeout" else "cancelled"
            )))
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_control_tone_tx_failed", mapOf(
                "frameId" to frameId, "command" to tone.name,
                "reason" to error.javaClass.simpleName, "message" to (error.message ?: "")
            )))
            throw error
        }
        events.emit(AdapterEvent.Diagnostic("audio_dmt_control_tone_tx_completed", mapOf(
            "frameId" to frameId,
            "command" to tone.name,
            "frequencyHz" to tone.frequencyHz.toString()
        )))
    }

    private suspend fun transmitRogerBeep(frameId: String) {
        val settings = settingsProvider().normalized()
        val autoGain = if (settings.automaticTuning) autoGainController.transmitGain else 1.0
        val amplitude = (settings.transmitVolumePercent / 100.0 * autoGain).coerceIn(0.05, 1.0)
        events.emit(AdapterEvent.Diagnostic("audio_dmt_roger_beep_audio_started", mapOf(
            "frameId" to frameId,
            "waveform" to "BAOFENG_UV5R_CLASSIC",
            "firstFrequencyHz" to AcousticRogerBeepSignal.FIRST_FREQUENCY_HZ.toString(),
            "firstDurationMs" to AcousticRogerBeepSignal.FIRST_DURATION_MS.toString(),
            "secondFrequencyHz" to AcousticRogerBeepSignal.SECOND_FREQUENCY_HZ.toString(),
            "secondDurationMs" to AcousticRogerBeepSignal.SECOND_DURATION_MS.toString(),
            "durationMs" to AcousticRogerBeepSignal.DURATION_MS.toString(),
            "amplitude" to amplitude.toString()
        )))
        try {
            // The audible cue precedes the optional digital marker. The receiver's
            // turn gate can already complete from END or either detected Roger tone.
            playPcm(
                AcousticRogerBeepSignal.generate(SAMPLE_RATE, amplitude),
                0,
                "ROGER_BEEP_BAOFENG_UV5R"
            )
        } catch (cancelled: CancellationException) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_roger_beep_audio_failed", mapOf(
                "frameId" to frameId,
                "reason" to if (cancelled is TimeoutCancellationException) "timeout" else "cancelled"
            )))
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_roger_beep_audio_failed", mapOf(
                "frameId" to frameId, "reason" to error.javaClass.simpleName,
                "message" to (error.message ?: "")
            )))
            throw error
        }
        events.emit(AdapterEvent.Diagnostic("audio_dmt_roger_beep_audio_completed", mapOf(
            "frameId" to frameId,
            "waveform" to "BAOFENG_UV5R_CLASSIC",
            "firstFrequencyHz" to AcousticRogerBeepSignal.FIRST_FREQUENCY_HZ.toString(),
            "firstDurationMs" to AcousticRogerBeepSignal.FIRST_DURATION_MS.toString(),
            "secondFrequencyHz" to AcousticRogerBeepSignal.SECOND_FREQUENCY_HZ.toString(),
            "secondDurationMs" to AcousticRogerBeepSignal.SECOND_DURATION_MS.toString(),
            "durationMs" to AcousticRogerBeepSignal.DURATION_MS.toString()
        )))
        try {
            // The marker is short and may be truncated by real AudioRecord startup,
            // routing or acoustic path jitter. Send a second independent PHY frame;
            // the peer-turn guard keeps the receiver silent until the whole burst drains.
            repeat(AcousticTddTiming.ROGER_MARKER_COPIES) { copyIndex ->
                if (copyIndex > 0) delay(AcousticTddTiming.ROGER_MARKER_INTER_COPY_GAP_MS)
                events.emit(AdapterEvent.Diagnostic("audio_dmt_roger_beep_marker_tx_started", mapOf(
                    "frameId" to frameId,
                    "copy" to (copyIndex + 1).toString(),
                    "copies" to AcousticTddTiming.ROGER_MARKER_COPIES.toString()
                )))
                transmit(encodeRogerBeepPacket())
                events.emit(AdapterEvent.Diagnostic("audio_dmt_roger_beep_marker_tx_completed", mapOf(
                    "frameId" to frameId,
                    "copy" to (copyIndex + 1).toString()
                )))
            }
        } catch (cancelled: CancellationException) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_roger_beep_marker_failed", mapOf(
                "frameId" to frameId,
                "reason" to if (cancelled is TimeoutCancellationException) "timeout" else "cancelled"
            )))
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("audio_dmt_roger_beep_marker_failed", mapOf(
                "frameId" to frameId, "reason" to error.javaClass.simpleName,
                "message" to (error.message ?: "")
            )))
            throw error
        }
        events.emit(AdapterEvent.Diagnostic("audio_dmt_roger_beep_sent", mapOf(
            "frameId" to frameId,
            "audioCueCompleted" to "true",
            "markerCopies" to AcousticTddTiming.ROGER_MARKER_COPIES.toString()
        )))
    }

    private fun encodeRogerBeepPacket(): ByteArray =
        AcousticTurnMarkerCodec.wrap(PACKET_ROGER_BEEP, ROGER_BEEP_MAGIC)

    private fun encodeReceiptPacket(
        frameId: String, senderNodeId: String, recipientNodeId: String, level: AdapterAcknowledgementLevel
    ): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeUTF(frameId)
            output.writeUTF(senderNodeId)
            output.writeUTF(recipientNodeId)
            output.writeUTF(level.name)
        }
        return AcousticTurnMarkerCodec.wrap(PACKET_ROGER, bytes.toByteArray())
    }

    private fun hasRecordPermission(): Boolean =
        appContext?.let(audioIo::hasRecordPermission) == true

    private fun rejected(code: TransportErrorCode, message: String) =
        AdapterSendResult.Rejected(TransportError(code, message))

    private fun appendMonitorSamples(current: ShortArray, block: ShortArray, count: Int): ShortArray {
        val keep = minOf(current.size, 4_096 - count)
        return ShortArray(keep + count).also {
            if (keep > 0) current.copyInto(it, 0, current.size - keep, current.size)
            block.copyInto(it, keep, 0, count)
        }
    }

    private fun buildSnapshot(samples: ShortArray): AcousticSignalSnapshot {
        if (samples.isEmpty()) return AcousticSignalSnapshot(emptyList(), emptyList(), -120f, SAMPLE_RATE)
        val waveform = (0 until 64).map { index ->
            val sample = samples[(index * samples.size / 64).coerceAtMost(samples.lastIndex)]
            sample.toFloat() / Short.MAX_VALUE
        }
        var energy = 0.0
        samples.forEach { energy += it.toDouble() * it.toDouble() }
        val rms = sqrt(energy / samples.size).coerceAtLeast(1.0)
        val levelDb = (20.0 * kotlin.math.log10(rms / Short.MAX_VALUE)).toFloat()
        val window = ShortArray(DmtOfdmCodec.FFT_SIZE)
        val start = (samples.size - window.size).coerceAtLeast(0)
        for (i in window.indices) window[i] = samples[start + i.coerceAtMost(samples.lastIndex)]
        val spectrum = (0 until 32).map { index ->
            val frequencyBin = AcousticSpectrumScale.frequencyBin(index)
            var re = 0.0
            var im = 0.0
            for (n in window.indices) {
                val angle = 2.0 * Math.PI * frequencyBin * n / window.size
                val value = window[n].toDouble() / Short.MAX_VALUE
                re += value * kotlin.math.cos(angle)
                im -= value * kotlin.math.sin(angle)
            }
            (20.0 * kotlin.math.log10(sqrt(re * re + im * im).coerceAtLeast(1e-9) / window.size))
                .toFloat().coerceIn(-100f, 0f)
        }
        return AcousticSignalSnapshot(waveform, spectrum, levelDb, SAMPLE_RATE)
    }

    companion object {
        private const val RX_READY_TIMEOUT_MS = 5_000L
        private const val RX_START_MAX_ATTEMPTS = 2
        private const val RX_START_RETRY_DELAY_MS = 300L
        private const val KEEPALIVE_INITIAL_STAGGER_LOW_MS = 8_000L
        private const val KEEPALIVE_INITIAL_STAGGER_HIGH_MS = 18_000L
        private const val KEEPALIVE_INTERVAL_MS = 20_000L
        private const val KEEPALIVE_TIMEOUT_MS = 65_000L
        private const val MAX_KEEPALIVE_OUTSTANDING = 4
        const val ADAPTER_ID = "audio.acoustic.dmt.ofdm"
        const val MAX_FRAME_BYTES = 1_024
        const val MAX_TRANSFER_BYTES = 8L * 1024L * 1024L
        private const val SAMPLE_RATE = DmtOfdmCodec.SAMPLE_RATE
        private const val READ_BLOCK_SAMPLES = 240
        private const val MONITOR_INTERVAL_NS = 33_333_333L
        private const val MAX_TRANSMISSION_TIME_MS = 30L * 60L * 1_000L
        private const val DISCOVERY_INITIAL_DELAY_MS = 0L
        private const val DISCOVERY_INITIAL_JITTER_MS = 350L
        private const val ROGER_BEEP_DISABLED_GUARD_MS = 300L
        private const val ROGER_BEEP_WAIT_TIMEOUT_MS = 5_000L
        private const val DMT_STREAM_TRAILING_QUIET_GUARD_MS = 100L
        private const val CHANNEL_SURVEY_READY_RESPONSE_TIMEOUT_MS = 5_000L
        private const val DISCOVERY_BEACON_TTL_MS = 60_000L
        private const val PACKET_TDD_POLL = AcousticTddPollCodec.PACKET_TYPE
        private const val PACKET_TDD_ACK = AcousticTddPollCodec.ACK_PACKET_TYPE
        private const val PACKET_DATA = 3
        private const val PACKET_CALLSIGN = 6
        private const val PACKET_CONNECT_REQUEST = 7
        private const val PACKET_CONNECT_ACCEPT = 8
        private const val PACKET_CONNECT_CONFIRM = 9
        private const val PACKET_CONNECT_CONFIRM_ACK = 15
        private const val PACKET_TRAINING_PROBE = 10
        private const val PACKET_TRAINING_REPORT = 11
        private const val PACKET_TRAINING_ACK = 12
        private const val PACKET_IDENTITY_EXCHANGE = 13
        private const val IDENTITY_MAX_ATTEMPTS = AcousticIdentityStageWatchdogPolicy.MAX_ATTEMPTS
        private const val IDENTITY_RETRY_DELAY_MS = AcousticIdentityStageWatchdogPolicy.RETRY_DELAY_MS
        private val IDENTITY_SIGNATURE_PLACEHOLDER = java.util.Base64.getEncoder().encodeToString(ByteArray(64))
        private const val RETRAIN_REQUEST_MAX_ATTEMPTS = 3
        private const val RETRAIN_REQUEST_RETRY_MS = 1_800L
        // Hard ceiling for the six sequential response windows, retries and complete TX turns.
        private const val TRAINING_TIMEOUT_MS = 90_000L
        private const val RENDEZVOUS_MAX_ATTEMPTS = AcousticRendezvousPolicy.MAX_ATTEMPTS
        private const val RENDEZVOUS_RETRY_DELAY_MS = AcousticRendezvousPolicy.RETRY_DELAY_MS
        private const val RENDEZVOUS_ACCEPT_RESPONSE_TIMEOUT_MS = AcousticRendezvousPolicy.ACCEPT_RESPONSE_TIMEOUT_MS
        private const val RENDEZVOUS_RESPONDER_TIMEOUT_MS = AcousticRendezvousPolicy.RESPONDER_TIMEOUT_MS
        private const val RENDEZVOUS_RESPONSE_GUARD_MS = 80L
        private const val RENDEZVOUS_CONFIRM_ACK_TIMEOUT_MS = 4_000L
        private const val IDENTITY_RESPONSE_GUARD_MS = 350L
        private const val MAX_CALLSIGN_BYTES = 64
        private const val PACKET_ROGER = 2
        private const val PACKET_ROGER_BEEP = 14
        private val ROGER_BEEP_MAGIC = "UT-ROGER-BEEP-v1".toByteArray(Charsets.US_ASCII)
    }
}
