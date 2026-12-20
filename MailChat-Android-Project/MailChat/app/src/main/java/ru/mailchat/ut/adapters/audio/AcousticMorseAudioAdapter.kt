package ru.mailchat.ut.adapters.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Process
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import ru.mailchat.ut.adapters.UtFrameWireCodec
import ru.mailchat.ut.api.AdapterAcknowledgementLevel
import ru.mailchat.ut.api.AdapterAvailability
import ru.mailchat.ut.api.AdapterContext
import ru.mailchat.ut.api.AdapterDescriptor
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.AdapterEvent
import ru.mailchat.ut.api.AdapterSendResult
import ru.mailchat.ut.api.AdapterStatus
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
import kotlin.math.max

data class AcousticSignalSnapshot(
    val waveform: List<Float>,
    val spectrum: List<Float>,
    val levelDb: Float,
    val sampleRate: Int
)

/**
 * First Acoustic Direct adapter: one carrier frequency, dot/dash represented
 * exclusively by pulse duration. It uses the existing UT frame contract and
 * adds only adapter-local framing for data and peer receipts.
 *
 * This is an experimental half-duplex modem. Physical two-device validation
 * is required before treating it as a production transport.
 */
class LegacyAcousticMorseAudioAdapter(
    private val localNodeId: String,
    private val settingsProvider: () -> AudioAdapterSettings
) : ru.mailchat.ut.api.UtTransportAdapter {
    override val descriptor = AdapterDescriptor(
        adapterId = ADAPTER_ID,
        adapterVersion = 2,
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
    private val signalSnapshots = MutableSharedFlow<AcousticSignalSnapshot>(extraBufferCapacity = 1)
    @Volatile private var signalMonitoringEnabled = false
    fun signalSnapshots(): Flow<AcousticSignalSnapshot> = signalSnapshots
    fun setSignalMonitoringEnabled(enabled: Boolean) { signalMonitoringEnabled = enabled }
    fun isReceiverRunning(): Boolean = recording?.recordingState == AudioRecord.RECORDSTATE_RECORDING
    private val transmitMutex = Mutex()
    private val receiverLifecycleMutex = Mutex()
    private var appContext: Context? = null
    private var scope: CoroutineScope? = null
    private var receiverJob: Job? = null
    @Volatile private var recording: AudioRecord? = null
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var activeFrameId: String? = null
    @Volatile private var activeSendJob: Job? = null
    @Volatile private var activeSessionId: String? = null
    @Volatile private var activeSessionSettings: AudioAdapterSettings? = null
    private var signalFrameCounter = 0
    @Volatile private var receiverStopping = false
    @Volatile private var helloTestMode = false

    /** Applies a negotiated profile only to the active acoustic session; user defaults are untouched. */
    fun applyNegotiatedProfile(sessionId: String, settings: AudioAdapterSettings): Boolean {
        if (sessionId.isBlank()) return false
        activeSessionId = sessionId
        activeSessionSettings = settings.normalized()
        events.tryEmit(AdapterEvent.Diagnostic("audio_morse_profile_negotiated", mapOf(
            "sessionId" to sessionId,
            "frequencyHz" to activeSessionSettings!!.frequencyHz.toString(),
            "dotMs" to activeSessionSettings!!.dotDurationMs.toString(),
            "interPulseGapUnits" to activeSessionSettings!!.interPulseGapUnits.toString(),
            "interByteGapUnits" to activeSessionSettings!!.interByteGapUnits.toString(),
            "endOfFrameGapUnits" to activeSessionSettings!!.endOfFrameGapUnits.toString()
        )))
        return true
    }

    fun clearNegotiatedProfile(sessionId: String) {
        if (activeSessionId == sessionId) {
            activeSessionId = null
            activeSessionSettings = null
            events.tryEmit(AdapterEvent.Diagnostic("audio_morse_profile_cleared", mapOf("sessionId" to sessionId)))
        }
    }

    private fun currentSettings(): AudioAdapterSettings =
        (activeSessionSettings ?: settingsProvider()).normalized()

    init {
        require(localNodeId.isNotBlank() && localNodeId.length <= 256)
    }

    override suspend fun initialize(context: AdapterContext) {
        appContext = context.applicationContext.applicationContext
        if (scope == null) scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override suspend fun getStatus(): AdapterStatus {
        val now = System.currentTimeMillis()
        if (!settingsProvider().enabled) {
            return AdapterStatus(
                AdapterAvailability.UNAVAILABLE,
                now,
                TransportError(TransportErrorCode.UNSUPPORTED, "Audio adapter is disabled in its settings")
            )
        }
        if (!hasRecordPermission()) {
            return AdapterStatus(
                AdapterAvailability.PERMISSION_REQUIRED,
                now,
                TransportError(TransportErrorCode.PERMISSION_REQUIRED, "Microphone permission is required")
            )
        }
        return AdapterStatus(AdapterAvailability.AVAILABLE, now)
    }

    override suspend fun discover(request: DiscoveryRequest): DiscoveryResult {
        if (!settingsProvider().enabled) return DiscoveryResult.NoEndpoints
        val target = request.targetNodeId?.takeIf { it.isNotBlank() } ?: return DiscoveryResult.NoEndpoints
        return DiscoveryResult.Found(
            listOf(AdapterEndpoint(ADAPTER_ID, target, target))
        )
    }

    suspend fun startHelloTestReceiver() {
        helloTestMode = true
        events.emit(AdapterEvent.Diagnostic("audio_morse_hello_receiver_armed", mapOf("expected" to "HELLO")))
        startReceiving()
    }

    suspend fun stopHelloTestMode() {
        helloTestMode = false
        events.emit(AdapterEvent.Diagnostic("audio_morse_hello_test_disarmed"))
    }

    suspend fun sendHelloTest() {
        if (!settingsProvider().enabled) throw IllegalStateException("Audio adapter is disabled")
        val settings = currentSettings()
        helloTestMode = true
        val sendJob = currentCoroutineContext()[Job]
        transmitMutex.withLock {
            activeFrameId = "HELLO-TEST"
            activeSendJob = sendJob
            try {
                withTimeout(60_000L) { transmitHelloHalfDuplex(settings) }
            } finally {
                activeFrameId = null
                activeSendJob = null
                activeTrack = null
            }
        }
    }

    override suspend fun startReceiving() = receiverLifecycleMutex.withLock {
        receiverStopping = false
        if (!settingsProvider().enabled) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_start_skipped", mapOf("reason" to "disabled")))
            return@withLock
        }
        if (!hasRecordPermission()) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_start_skipped", mapOf("reason" to "record_permission_missing")))
            return@withLock
        }
        val activeScope = checkNotNull(scope) { "AcousticMorseAudioAdapter is not initialized" }
        if (receiverJob?.isActive == true) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_already_running"))
            return@withLock
        }
        events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_start_requested"))
        receiverJob = activeScope.launch { receiveLoop() }
    }

    override suspend fun stopReceiving() = receiverLifecycleMutex.withLock {
        receiverStopping = true
        // Stop the blocking platform read before joining its coroutine.
        val job = receiverJob
        val input = recording
        runCatching { input?.stop() }
        job?.cancelAndJoin()
        if (receiverJob === job) receiverJob = null
        if (recording === input) recording = null
        runCatching { input?.release() }
        Unit
    }

    override suspend fun send(endpoint: AdapterEndpoint, frame: UtFrame): AdapterSendResult {
        if (!settingsProvider().enabled) {
            return rejected(TransportErrorCode.UNSUPPORTED, "Audio adapter is disabled")
        }
        if (!hasRecordPermission()) {
            return rejected(TransportErrorCode.PERMISSION_REQUIRED, "Microphone permission is required for peer receipts")
        }
        if (endpoint.adapterId != ADAPTER_ID || endpoint.endpointId != frame.recipientNodeId ||
            endpoint.opaqueAddress != frame.recipientNodeId || frame.senderNodeId != localNodeId
        ) {
            return rejected(TransportErrorCode.SECURITY_REJECTED, "Audio endpoint/frame identity mismatch")
        }
        if (frame.payload.size > MAX_FRAME_BYTES) {
            return rejected(TransportErrorCode.TOO_LARGE, "Audio UT frame exceeds adapter limit")
        }
        return try {
            val packet = encodeDataPacket(frame)
            val sendJob = currentCoroutineContext()[Job]
            transmitMutex.withLock {
                activeFrameId = frame.frameId
                activeSendJob = sendJob
                events.emit(AdapterEvent.Diagnostic("audio_morse_transmit_started", mapOf(
                    "transferId" to frame.transferId.value,
                    "frameId" to frame.frameId,
                    "bytes" to frame.payload.size.toString(),
                    "packetBytes" to packet.size.toString()
                )))
                try {
                    withTimeout(MAX_TRANSMISSION_TIME_MS) { transmitHalfDuplex(packet, currentSettings(), frame.frameId) }
                } finally {
                    activeFrameId = null
                    activeSendJob = null
                    activeTrack = null
                }
            }
            events.emit(AdapterEvent.Diagnostic("audio_morse_frame_transmitted", mapOf(
                "transferId" to frame.transferId.value,
                "frameId" to frame.frameId,
                "bytes" to frame.payload.size.toString(),
                "frequencyHz" to currentSettings().frequencyHz.toString()
            )))
            AdapterSendResult.Accepted(frame.frameId)
        } catch (timeout: TimeoutCancellationException) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_transmit_timeout", mapOf("frameId" to frame.frameId)))
            AdapterSendResult.Rejected(TransportError(TransportErrorCode.TEMPORARY, "Acoustic Morse transmission exceeded its time limit"))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_transmit_failed", mapOf("reason" to error.javaClass.simpleName)))
            AdapterSendResult.Rejected(TransportError(TransportErrorCode.TEMPORARY, "Acoustic Morse transmission failed"))
        }
    }

    /**
     * Last-resort stop used by the monitor control after cancelling tracked UT transfers.
     * It deliberately does not require the caller to know the current frame identifier.
     */
    suspend fun cancelActiveTransmission(reason: String): Boolean {
        val job = activeSendJob ?: return false
        val frameId = activeFrameId.orEmpty()
        runCatching { activeTrack?.pause() }
        runCatching { activeTrack?.flush() }
        runCatching { activeTrack?.stop() }
        job.cancel(CancellationException("Acoustic transmission cancelled: $reason"))
        events.emit(AdapterEvent.Diagnostic("audio_morse_transmit_cancelled", mapOf(
            "frameId" to frameId,
            "reason" to reason
        )))
        return true
    }

    override suspend fun cancel(frameId: String): Boolean {
        if (frameId.isBlank() || activeFrameId != frameId) return false
        val job = activeSendJob ?: return false
        runCatching { activeTrack?.pause() }
        runCatching { activeTrack?.flush() }
        runCatching { activeTrack?.stop() }
        job.cancel(CancellationException("Acoustic transmission cancelled by UT"))
        events.emit(AdapterEvent.Diagnostic("audio_morse_transmit_cancelled", mapOf("frameId" to frameId)))
        return true
    }

    override suspend fun onIncomingPersisted(endpoint: AdapterEndpoint, frame: UtFrame) {
        val message = AcousticHandshakeMessageCodec.decode(frame.payload, frame.senderNodeId, frame.recipientNodeId) ?: return
        if (message.type !in setOf(
                AcousticHandshakeMessage.Type.HELLO,
                AcousticHandshakeMessage.Type.HELLO_ACK
            )
        ) return
        if (message.recipientNodeId != localNodeId || message.senderNodeId != frame.senderNodeId) return
        applyNegotiatedProfile(
            message.sessionId,
            AcousticHandshakeProfileNegotiator.negotiate(
                local = currentSettings(),
                remoteAutomaticTuning = message.automaticTuning,
                remoteFrequencyHz = message.frequencyHz,
                remoteDotDurationMs = message.dotDurationMs,
                remoteInterPulseGapUnits = message.interPulseGapUnits,
                remoteInterByteGapUnits = message.interByteGapUnits,
                remoteEndOfFrameGapUnits = message.endOfFrameGapUnits
            )
        )
    }

    override suspend fun sendReceipt(
        endpoint: AdapterEndpoint,
        frameId: String,
        level: AdapterAcknowledgementLevel
    ): Boolean {
        if (!settingsProvider().enabled || !hasRecordPermission() ||
            endpoint.adapterId != ADAPTER_ID || endpoint.endpointId.isBlank() ||
            endpoint.opaqueAddress != endpoint.endpointId ||
            level != AdapterAcknowledgementLevel.PEER_UT_RECEIVED ||
            !frameId.matches(Regex("[A-Za-z0-9._:-]{1,256}"))
        ) return false
        return try {
            val packet = encodeReceiptPacket(frameId, localNodeId, endpoint.endpointId, level)
            val sendJob = currentCoroutineContext()[Job]
            transmitMutex.withLock {
                activeFrameId = frameId
                activeSendJob = sendJob
                try {
                    withTimeout(MAX_TRANSMISSION_TIME_MS) { transmitHalfDuplex(packet, currentSettings(), frameId) }
                } finally {
                    activeFrameId = null
                    activeSendJob = null
                    activeTrack = null
                }
            }
            true
        } catch (timeout: TimeoutCancellationException) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_receipt_timeout", mapOf("frameId" to frameId)))
            false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_receipt_failed", mapOf("reason" to error.javaClass.simpleName)))
            false
        }
    }

    override fun observeEvents(): Flow<AdapterEvent> = events

    override suspend fun shutdown() {
        stopReceiving()
        scope?.cancel()
        scope = null
        appContext = null
    }

    private suspend fun receiveLoop() = withContext(Dispatchers.IO) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val context = appContext ?: return@withContext
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            events.emit(AdapterEvent.AvailabilityChanged(getStatus()))
            return@withContext
        }
        val minimum = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minimum <= 0) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_input_unavailable", mapOf("minBufferBytes" to minimum.toString())))
            return@withContext
        }
        val bufferSize = max(minimum, BLOCK_SAMPLES * 8)
        val input = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )
        recording = input
        try {
            if (input.state != AudioRecord.STATE_INITIALIZED) {
                events.emit(AdapterEvent.Diagnostic("audio_morse_input_unavailable", mapOf(
                    "state" to input.state.toString(), "bufferBytes" to bufferSize.toString()
                )))
                return@withContext
            }
            input.startRecording()
            if (input.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_start_failed", mapOf(
                    "recordingState" to input.recordingState.toString()
                )))
                return@withContext
            }
            events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_started", mapOf(
                "sampleRate" to SAMPLE_RATE.toString(),
                "blockSamples" to BLOCK_SAMPLES.toString(),
                "bufferBytes" to bufferSize.toString(),
                "frequencyHz" to settingsProvider().frequencyHz.toString()
            )))
            val buffer = ShortArray(BLOCK_SAMPLES)
            val pulseDurations = ArrayList<Int>()
            val helloPulseDurations = ArrayList<Int>()
            val helloDecodedText = StringBuilder()
            var helloLetterCount = 0
            var inTone = false
            var toneDurationMs = 0
            var silenceDurationMs = 0
            var pendingSilenceMs = 0
            var carrierEverDetected = false
            var detectedPulseCount = 0
            var detectedFrequencyHz = currentSettings().frequencyHz
            var candidateFrequencyHz = 0
            var candidateFrequencyBlocks = 0
            while (scope?.isActive == true && settingsProvider().enabled) {
                val count = input.read(buffer, 0, buffer.size)
                if (count <= 0) {
                    // AudioRecord.stop() can unblock read() with a negative status during
                    // an intentional half-duplex transition. Do not report that as a device fault.
                    if (count < 0 && !receiverStopping && currentCoroutineContext().isActive && scope?.isActive == true) {
                        events.emit(AdapterEvent.Diagnostic("audio_morse_input_read_error", mapOf("readCode" to count.toString())))
                    }
                    delay(5)
                    continue
                }
                signalFrameCounter++
                if (signalMonitoringEnabled && signalFrameCounter % 3 == 0) {
                    val waveform = buildString {
                        for (point in 0 until 48) {
                            if (point > 0) append(',')
                            val index = (point * (count - 1) / 47).coerceIn(0, count - 1)
                            append((buffer[index].toFloat() / Short.MAX_VALUE).coerceIn(-1f, 1f))
                        }
                    }
                    var squareSum = 0.0
                    for (i in 0 until count) squareSum += buffer[i].toDouble() * buffer[i].toDouble()
                    val rms = kotlin.math.sqrt(squareSum / count)
                    val levelDb = if (rms <= 1.0) -90.0 else 20.0 * kotlin.math.log10(rms / Short.MAX_VALUE)
                    val spectrum = buildString {
                        for (bin in 1..32) {
                            if (bin > 1) append(',')
                            val frequency = bin * 100.0
                            val omega = 2.0 * Math.PI * frequency / SAMPLE_RATE
                            var real = 0.0
                            var imaginary = 0.0
                            for (i in 0 until count) {
                                val window = 0.5 - 0.5 * kotlin.math.cos(2.0 * Math.PI * i / (count - 1).coerceAtLeast(1))
                                val sample = buffer[i].toDouble() * window
                                real += sample * kotlin.math.cos(omega * i)
                                imaginary -= sample * kotlin.math.sin(omega * i)
                            }
                            val magnitude = (2.0 * kotlin.math.sqrt(real * real + imaginary * imaginary) / (count * Short.MAX_VALUE))
                                .coerceIn(0.0, 1.0)
                            append("%.3f".format(java.util.Locale.US, magnitude))
                        }
                    }
                    signalSnapshots.tryEmit(
                        AcousticSignalSnapshot(
                            waveform = waveform.split(',').mapNotNull { it.toFloatOrNull() },
                            spectrum = spectrum.split(',').mapNotNull { it.toFloatOrNull() },
                            levelDb = levelDb.toFloat(),
                            sampleRate = SAMPLE_RATE
                        )
                    )
                }
                val current = currentSettings()
                val blockMs = (count * 1000 / SAMPLE_RATE).coerceAtLeast(1)
                val isTone = if (current.automaticTuning && activeSessionSettings == null) {
                    val match = (AudioAdapterSettings.MIN_FREQUENCY_HZ..AudioAdapterSettings.MAX_FREQUENCY_HZ step 100)
                        .sortedBy { frequency -> kotlin.math.abs(frequency - current.frequencyHz) }
                        .firstOrNull { frequency ->
                            MorseAudioSignalCodec.detectCarrier(buffer, count, frequency, current.receiveThreshold, SAMPLE_RATE)
                        } ?: 0
                    if (match != 0 && match == candidateFrequencyHz) candidateFrequencyBlocks++
                    else {
                        candidateFrequencyHz = match
                        candidateFrequencyBlocks = if (match == 0) 0 else 1
                    }
                    if (candidateFrequencyBlocks >= 2) {
                        if (detectedFrequencyHz != candidateFrequencyHz) {
                            detectedFrequencyHz = candidateFrequencyHz
                            events.emit(AdapterEvent.Diagnostic("audio_morse_carrier_frequency_detected", mapOf(
                                "frequencyHz" to detectedFrequencyHz.toString()
                            )))
                        }
                        true
                    } else false
                } else {
                    MorseAudioSignalCodec.detectCarrier(buffer, count, detectedFrequencyHz, current.receiveThreshold, SAMPLE_RATE)
                }
                if (isTone) {
                    if (!inTone) {
                        inTone = true
                        toneDurationMs = 0
                        if (silenceDurationMs > 0) {
                            val gapDotMs = pulseDurations.minOrNull()?.coerceAtLeast(1) ?: current.dotDurationMs
                            val gapUnits = silenceDurationMs.toDouble() / gapDotMs
                            val gapKind = when {
                                gapUnits >= current.endOfFrameGapUnits - 1 -> "frame"
                                gapUnits >= current.interByteGapUnits - 1 -> "byte"
                                else -> "pulse"
                            }
                            events.emit(AdapterEvent.Diagnostic("audio_morse_gap_observed", mapOf(
                                "gapMs" to silenceDurationMs.toString(),
                                "gapKind" to gapKind,
                                "pulses" to detectedPulseCount.toString()
                            )))
                        }
                        if (!carrierEverDetected) {
                            carrierEverDetected = true
                            events.emit(AdapterEvent.Diagnostic("audio_morse_carrier_acquired", mapOf(
                                "frequencyHz" to detectedFrequencyHz.toString()
                            )))
                        }
                    } else if (pendingSilenceMs > 0) {
                        // Short detector dropouts inside a continuous tone are not new symbols.
                        toneDurationMs += pendingSilenceMs
                        pendingSilenceMs = 0
                    }
                    toneDurationMs += blockMs
                    silenceDurationMs = 0
                } else {
                    if (inTone) {
                        pendingSilenceMs += blockMs
                        // The audio detector works in 10 ms blocks. Require a real,
                        // sustained gap before splitting one pulse into two.
                        val pulseBoundaryMs = max(30, current.dotDurationMs / 2)
                        if (pendingSilenceMs >= pulseBoundaryMs) {
                            pulseDurations += toneDurationMs
                            if (helloTestMode) helloPulseDurations += toneDurationMs
                            detectedPulseCount++
                            if (detectedPulseCount % 32 == 0) {
                                events.emit(AdapterEvent.Diagnostic("audio_morse_receive_progress", mapOf(
                                    "pulses" to detectedPulseCount.toString(),
                                    "durationMs" to toneDurationMs.toString(),
                                    "frequencyHz" to detectedFrequencyHz.toString()
                                )))
                            }
                            inTone = false
                            toneDurationMs = 0
                            silenceDurationMs = pendingSilenceMs
                            pendingSilenceMs = 0
                            if (pulseDurations.size > MAX_PULSES) pulseDurations.clear()
                        }
                    } else {
                        silenceDurationMs += blockMs
                    }
                    if (helloTestMode) {
                        val dotMs = current.dotDurationMs.coerceAtLeast(40)
                        if (helloPulseDurations.isNotEmpty() && silenceDurationMs >= (dotMs * 2.2).toInt()) {
                            val letter = MorseTextCodec.decodeLetter(helloPulseDurations, dotMs)
                            if (letter != null) {
                                helloDecodedText.append(letter)
                                helloLetterCount++
                                events.emit(AdapterEvent.Diagnostic("audio_morse_hello_letter_decoded", mapOf(
                                    "letter" to letter.toString(), "letterIndex" to helloLetterCount.toString(),
                                    "pattern" to MorseTextCodec.patternFor(letter).orEmpty(),
                                    "toneCount" to helloPulseDurations.size.toString()
                                )))
                            } else {
                                events.emit(AdapterEvent.Diagnostic("audio_morse_hello_letter_rejected", mapOf(
                                    "toneCount" to helloPulseDurations.size.toString(),
                                    "durationsMs" to helloPulseDurations.joinToString(",")
                                )))
                            }
                            helloPulseDurations.clear()
                        }
                        if (helloDecodedText.isNotEmpty() && silenceDurationMs >= dotMs * 6) {
                            val decoded = helloDecodedText.toString()
                            events.emit(AdapterEvent.Diagnostic(
                                if (decoded == "HELLO") "audio_morse_hello_decoded" else "audio_morse_hello_unexpected_text",
                                mapOf("text" to decoded, "expected" to "HELLO", "letters" to helloLetterCount.toString(),
                                    "endSilenceMs" to silenceDurationMs.toString())
                            ))
                            helloDecodedText.clear()
                            helloLetterCount = 0
                            silenceDurationMs = 0
                            pulseDurations.clear()
                            helloPulseDurations.clear()
                        }
                    } else {
                    val receiveDotEstimate = if (current.automaticTuning) {
                        pulseDurations.minOrNull()?.coerceAtLeast(1) ?: current.dotDurationMs
                    } else current.dotDurationMs
                    if (pulseDurations.isNotEmpty() &&
                        silenceDurationMs >= receiveDotEstimate * current.endOfFrameGapUnits
                    ) {
                        val pulseCount = pulseDurations.size
                        val dotEstimate = receiveDotEstimate
                        val pulses = pulseDurations.map { duration -> duration >= dotEstimate * 2 }
                        val packet = MorsePulseCodec.decode(pulses)
                        events.emit(AdapterEvent.Diagnostic(
                            if (packet == null) "audio_morse_packet_decode_failed" else "audio_morse_packet_decoded",
                            mapOf(
                                "pulses" to pulseCount.toString(),
                                "reason" to if (packet == null) "sync_or_crc" else "none",
                                "packetBytes" to (packet?.size ?: 0).toString(),
                                "dotEstimateMs" to dotEstimate.toString(),
                                "endSilenceMs" to silenceDurationMs.toString(),
                                "frequencyHz" to detectedFrequencyHz.toString()
                            )
                        ))
                        if (packet != null) {
                            try {
                                handlePacket(packet)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                events.emit(AdapterEvent.Diagnostic("audio_morse_packet_rejected", mapOf(
                                    "reason" to error.javaClass.simpleName
                                )))
                            }
                        }
                        pulseDurations.clear()
                        silenceDurationMs = 0
                    }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_failed", mapOf(
                "reason" to error.javaClass.simpleName
            )))
        } finally {
            runCatching { input.stop() }
            runCatching { input.release() }
            if (recording === input) recording = null
            events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_stopped"))
        }
    }

    private suspend fun handlePacket(packet: ByteArray) {
        if (packet.isEmpty()) return
        when (packet[0].toInt() and 0xFF) {
            PACKET_DATA, PACKET_DATA_COMPACT -> {
                val frameBytes = packet.copyOfRange(1, packet.size)
                val frame = if ((packet[0].toInt() and 0xFF) == PACKET_DATA_COMPACT) {
                    AcousticUtFrameCodec.decode(frameBytes)
                } else {
                    UtFrameWireCodec.decode(frameBytes)
                }
                if (frame.recipientNodeId != localNodeId || frame.senderNodeId == localNodeId) return
                val endpoint = AdapterEndpoint(ADAPTER_ID, frame.senderNodeId, frame.senderNodeId)
                events.emit(AdapterEvent.IncomingFrame(endpoint, frame))
                events.emit(
                    AdapterEvent.Diagnostic(
                        "audio_morse_frame_received",
                        mapOf(
                            "transferId" to frame.transferId.value,
                            "frameId" to frame.frameId,
                            "bytes" to frame.payload.size.toString()
                        )
                    )
                )
            }
            PACKET_RECEIPT -> {
                val input = DataInputStream(ByteArrayInputStream(packet, 1, packet.size - 1))
                val frameId = input.readUTF()
                val senderNodeId = input.readUTF()
                val recipientNodeId = input.readUTF()
                val level = AdapterAcknowledgementLevel.valueOf(input.readUTF())
                if (senderNodeId == recipientNodeId || recipientNodeId != localNodeId) return
                events.emit(AdapterEvent.ReceiptObserved(frameId, level))
            }
            else -> events.emit(AdapterEvent.Diagnostic("audio_morse_unknown_packet_type"))
        }
    }

    private suspend fun transmitHelloHalfDuplex(settings: AudioAdapterSettings) {
        val resumeReceiver = receiverJob?.isActive == true
        if (resumeReceiver) {
            stopReceiving()
            events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_paused_for_tx", mapOf("frameId" to "HELLO-TEST")))
        }
        try {
            transmitHelloMorse(settings)
        } finally {
            if (resumeReceiver && settingsProvider().enabled) {
                withContext(NonCancellable + Dispatchers.IO) {
                    delay(250L)
                    startReceiving()
                    delay(200L)
                    events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_resumed_after_tx", mapOf("frameId" to "HELLO-TEST")))
                }
            }
        }
    }

    private suspend fun transmitHelloMorse(settings: AudioAdapterSettings) = withContext(Dispatchers.IO) {
        val minimum = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        require(minimum > 0) { "Audio output is unavailable" }
        val track = AudioTrack(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
            AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            max(minimum, SAMPLE_RATE / 2), AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE
        )
        try {
            activeTrack = track
            track.setVolume((settings.transmitVolumePercent / 100f).coerceIn(0.1f, 1f))
            track.play()
            val unit = settings.dotDurationMs.coerceAtLeast(40)
            val elements = MorseTextCodec.encode("HELLO")
            events.emit(AdapterEvent.Diagnostic("audio_morse_hello_transmit_started", mapOf(
                "text" to "HELLO", "elements" to elements.size.toString(), "dotMs" to unit.toString(),
                "frequencyHz" to settings.frequencyHz.toString(), "encoding" to "international-morse"
            )))
            elements.forEachIndexed { index, element ->
                currentCoroutineContext().ensureActive()
                val duration = if (element.dash) unit * 3 else unit
                writeFully(track, MorseAudioSignalCodec.toneSamples(settings.frequencyHz, duration,
                    settings.transmitVolumePercent, SAMPLE_RATE))
                if (element.gapUnits > 0) {
                    writeFully(track, ShortArray((SAMPLE_RATE * unit * element.gapUnits / 1000).coerceAtLeast(1)))
                }
                if ((index + 1) % 4 == 0) events.emit(AdapterEvent.Diagnostic("audio_morse_hello_transmit_progress",
                    mapOf("elements" to (index + 1).toString(), "totalElements" to elements.size.toString())))
            }
            writeFully(track, ShortArray((SAMPLE_RATE * unit * 7 / 1000).coerceAtLeast(1)))
            track.stop()
            events.emit(AdapterEvent.Diagnostic("audio_morse_hello_transmit_completed", mapOf("text" to "HELLO")))
        } finally {
            if (activeTrack === track) activeTrack = null
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    /** Prevents AudioRecord from capturing the local loudspeaker during half-duplex TX. */
    private suspend fun transmitHalfDuplex(packet: ByteArray, settings: AudioAdapterSettings, frameId: String) {
        val resumeReceiver = receiverJob?.isActive == true
        if (resumeReceiver) {
            stopReceiving()
            events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_paused_for_tx", mapOf("frameId" to frameId)))
        }
        try {
            transmit(packet, settings)
        } finally {
            if (resumeReceiver && settingsProvider().enabled) {
                withContext(NonCancellable + Dispatchers.IO) {
                    delay(250L)
                    startReceiving()
                    delay(200L)
                    events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_resumed_after_tx", mapOf("frameId" to frameId)))
                }
            }
        }
    }

    private suspend fun transmit(packet: ByteArray, settings: AudioAdapterSettings) = withContext(Dispatchers.IO) {
        val minimum = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        require(minimum > 0) { "Audio output is unavailable" }
        val track = AudioTrack(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
            AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
            max(minimum, SAMPLE_RATE / 2),
            AudioTrack.MODE_STREAM,
            AudioManager.AUDIO_SESSION_ID_GENERATE
        )
        try {
            activeTrack = track
            track.setVolume((settings.transmitVolumePercent / 100f).coerceIn(0.1f, 1f))
            track.play()
            val dot = settings.dotDurationMs
            val pulses = MorsePulseCodec.encode(packet)
            events.emit(AdapterEvent.Diagnostic("audio_morse_waveform_started", mapOf(
                "pulses" to pulses.size.toString(),
                "dotMs" to dot.toString(),
                "frequencyHz" to settings.frequencyHz.toString(),
                "interPulseGapUnits" to settings.interPulseGapUnits.toString(),
                "interByteGapUnits" to settings.interByteGapUnits.toString(),
                "endOfFrameGapUnits" to settings.endOfFrameGapUnits.toString()
            )))
            pulses.forEachIndexed { index, dash ->
                currentCoroutineContext().ensureActive()
                val durationMs = if (dash) dot * 3 else dot
                val samples = MorseAudioSignalCodec.toneSamples(settings.frequencyHz, durationMs, settings.transmitVolumePercent, SAMPLE_RATE)
                writeFully(track, samples)
                if (index < pulses.lastIndex) {
                    val gapUnits = if ((index + 1) % 8 == 0) settings.interByteGapUnits else settings.interPulseGapUnits
                    writeFully(track, ShortArray((SAMPLE_RATE * dot * gapUnits / 1000).coerceAtLeast(1)))
                }
                if (index > 0 && index % 512 == 0) {
                    events.emit(AdapterEvent.Diagnostic("audio_morse_transmit_progress", mapOf(
                        "pulses" to index.toString(), "totalPulses" to pulses.size.toString()
                    )))
                }
            }
            writeFully(track, ShortArray((SAMPLE_RATE * dot * settings.endOfFrameGapUnits / 1000).coerceAtLeast(1)))
            track.stop()
            events.emit(AdapterEvent.Diagnostic("audio_morse_waveform_completed", mapOf("pulses" to pulses.size.toString())))
        } finally {
            if (activeTrack === track) activeTrack = null
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    private suspend fun writeFully(track: AudioTrack, samples: ShortArray) {
        var offset = 0
        while (offset < samples.size) {
            currentCoroutineContext().ensureActive()
            val written = track.write(samples, offset, samples.size - offset, AudioTrack.WRITE_BLOCKING)
            if (written <= 0) {
                currentCoroutineContext().ensureActive()
                throw IllegalStateException("AudioTrack write failed: $written")
            }
            offset += written
        }
    }

    private fun encodeDataPacket(frame: UtFrame): ByteArray {
        val encoded = AcousticUtFrameCodec.encode(frame)
        return byteArrayOf(PACKET_DATA_COMPACT.toByte()) + encoded
    }

    private fun encodeReceiptPacket(
        frameId: String,
        senderNodeId: String,
        recipientNodeId: String,
        level: AdapterAcknowledgementLevel
    ): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeByte(PACKET_RECEIPT)
            output.writeUTF(frameId)
            output.writeUTF(senderNodeId)
            output.writeUTF(recipientNodeId)
            output.writeUTF(level.name)
        }
        return bytes.toByteArray()
    }

    private fun hasRecordPermission(): Boolean =
        appContext?.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun rejected(code: TransportErrorCode, message: String) =
        AdapterSendResult.Rejected(TransportError(code, message))

    companion object {
        const val ADAPTER_ID = "audio.acoustic.morse.single"
        const val MAX_FRAME_BYTES = 1_024
        const val MAX_TRANSFER_BYTES = 8L * 1024L * 1024L
        private const val SAMPLE_RATE = 48_000
        private const val BLOCK_SAMPLES = 240
        private const val MAX_PULSES = 600_000
        private const val MAX_TRANSMISSION_TIME_MS = 30L * 60L * 1_000L
        private const val PACKET_DATA = 1 // Legacy JSON/Base64 receive compatibility.
        private const val PACKET_RECEIPT = 2
        private const val PACKET_DATA_COMPACT = 3
    }
}
