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

/**
 * First Acoustic Direct adapter: one carrier frequency, dot/dash represented
 * exclusively by pulse duration. It uses the existing UT frame contract and
 * adds only adapter-local framing for data and peer receipts.
 *
 * This is an experimental half-duplex modem. Physical two-device validation
 * is required before treating it as a production transport.
 */
private class AcousticTransmissionCancelledException(message: String) : Exception(message)

class AcousticMorseAudioAdapter(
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
    private val transmitMutex = Mutex()
    private var appContext: Context? = null
    private var scope: CoroutineScope? = null
    private var receiverJob: Job? = null
    @Volatile private var recording: AudioRecord? = null
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var activeFrameId: String? = null
    @Volatile private var activeTransmissionCancelled = false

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

    override suspend fun startReceiving() {
        if (!settingsProvider().enabled) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_start_skipped", mapOf("reason" to "disabled")))
            return
        }
        if (!hasRecordPermission()) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_start_skipped", mapOf("reason" to "record_permission_missing")))
            return
        }
        val activeScope = checkNotNull(scope) { "AcousticMorseAudioAdapter is not initialized" }
        if (receiverJob?.isActive == true) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_already_running"))
            return
        }
        events.emit(AdapterEvent.Diagnostic("audio_morse_receiver_start_requested"))
        receiverJob = activeScope.launch { receiveLoop() }
    }

    override suspend fun stopReceiving() {
        // AudioRecord.read() is a blocking platform call. Stop the device before
        // joining the coroutine so cancellation cannot wait behind a blocked read.
        val input = recording
        runCatching { input?.stop() }
        receiverJob?.cancelAndJoin()
        receiverJob = null
        if (recording === input) recording = null
        runCatching { input?.release() }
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
        val transmissionStartedAtMs = android.os.SystemClock.elapsedRealtime()
        return try {
            val packet = encodeDataPacket(frame)
            transmitMutex.withLock {
                activeTransmissionCancelled = false
                activeFrameId = frame.frameId
                events.emit(AdapterEvent.Diagnostic("audio_morse_transmit_started", mapOf(
                    "transferId" to frame.transferId.value,
                    "frameId" to frame.frameId,
                    "bytes" to frame.payload.size.toString(),
                    "packetBytes" to packet.size.toString()
                )))
                try {
                    withTimeout(MAX_TRANSMISSION_TIME_MS) { transmit(packet, settingsProvider().normalized()) }
                } finally {
                    activeFrameId = null
                    activeTrack = null
                }
            }
            events.emit(AdapterEvent.Diagnostic("audio_morse_frame_transmitted", mapOf(
                "transferId" to frame.transferId.value,
                "frameId" to frame.frameId,
                "bytes" to frame.payload.size.toString(),
                "frequencyHz" to settingsProvider().frequencyHz.toString()
            )))
            AdapterSendResult.Accepted(frame.frameId)
        } catch (cancelled: AcousticTransmissionCancelledException) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_transmit_cancelled", mapOf(
                "frameId" to frame.frameId, "reason" to cancelled.message.orEmpty(),
                "elapsedMs" to (android.os.SystemClock.elapsedRealtime() - transmissionStartedAtMs).toString()
            )))
            rejected(TransportErrorCode.CANCELLED, "Acoustic transmission cancelled")
        } catch (timeout: TimeoutCancellationException) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_transmit_timeout", mapOf(
                "frameId" to frame.frameId, "timeoutMs" to MAX_TRANSMISSION_TIME_MS.toString(),
                "elapsedMs" to (android.os.SystemClock.elapsedRealtime() - transmissionStartedAtMs).toString()
            )))
            AdapterSendResult.Rejected(TransportError(TransportErrorCode.TEMPORARY, "Acoustic Morse transmission exceeded its time limit"))
        } catch (cancelled: CancellationException) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_transmit_coroutine_cancelled", mapOf(
                "frameId" to frame.frameId, "reason" to (cancelled.message ?: "cancelled").take(160),
                "elapsedMs" to (android.os.SystemClock.elapsedRealtime() - transmissionStartedAtMs).toString()
            )))
            throw cancelled
        } catch (error: Exception) {
            events.emit(AdapterEvent.Diagnostic("audio_morse_transmit_failed", mapOf(
                "frameId" to frame.frameId, "reason" to error.javaClass.simpleName,
                "detail" to (error.message ?: "no_message").take(160),
                "elapsedMs" to (android.os.SystemClock.elapsedRealtime() - transmissionStartedAtMs).toString()
            )))
            AdapterSendResult.Rejected(TransportError(TransportErrorCode.TEMPORARY, "Acoustic Morse transmission failed"))
        }
    }

    suspend fun cancelActiveTransmission(): Boolean = activeFrameId?.let { cancel(it) } ?: false

    override suspend fun cancel(frameId: String): Boolean {
        if (frameId.isBlank() || activeFrameId != frameId) return false
        activeTransmissionCancelled = true
        runCatching { activeTrack?.pause() }
        runCatching { activeTrack?.flush() }
        runCatching { activeTrack?.stop() }
        events.emit(AdapterEvent.Diagnostic("audio_morse_transmit_cancel_requested", mapOf("frameId" to frameId)))
        return true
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
            transmitMutex.withLock {
                activeTransmissionCancelled = false
                activeFrameId = frameId
                try {
                    withTimeout(MAX_TRANSMISSION_TIME_MS) { transmit(packet, settingsProvider().normalized()) }
                } finally {
                    activeFrameId = null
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
        activeFrameId?.let { cancel(it) }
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
            val pulses = ArrayList<Boolean>()
            var inTone = false
            var toneDurationMs = 0
            var silenceDurationMs = 0
            var carrierEverDetected = false
            var detectedPulseCount = 0
            while (scope?.isActive == true && settingsProvider().enabled) {
                val count = input.read(buffer, 0, buffer.size)
                if (count <= 0) {
                    if (count < 0) events.emit(AdapterEvent.Diagnostic("audio_morse_input_read_error"))
                    delay(5)
                    continue
                }
                val current = settingsProvider().normalized()
                val blockMs = count * 1000 / SAMPLE_RATE
                val isTone = MorseAudioSignalCodec.detectCarrier(buffer, count, current.frequencyHz, current.receiveThreshold, SAMPLE_RATE)
                if (isTone) {
                    if (!inTone) {
                        inTone = true
                        toneDurationMs = 0
                        if (!carrierEverDetected) {
                            carrierEverDetected = true
                            events.emit(AdapterEvent.Diagnostic("audio_morse_carrier_acquired", mapOf(
                                "frequencyHz" to current.frequencyHz.toString()
                            )))
                        }
                    }
                    toneDurationMs += blockMs
                    silenceDurationMs = 0
                } else {
                    if (inTone) {
                        val isDash = toneDurationMs >= current.dotDurationMs * 2
                        pulses += isDash
                        detectedPulseCount++
                        if (detectedPulseCount % 64 == 0) {
                            events.emit(AdapterEvent.Diagnostic("audio_morse_receive_progress", mapOf(
                                "pulses" to detectedPulseCount.toString(),
                                "durationMs" to toneDurationMs.toString(),
                                "pulseKind" to if (isDash) "dash" else "dot"
                            )))
                        }
                        inTone = false
                        toneDurationMs = 0
                        silenceDurationMs = 0
                        if (pulses.size > MAX_PULSES) pulses.clear()
                    } else {
                        silenceDurationMs += blockMs
                    }
                    if (pulses.isNotEmpty() && silenceDurationMs >= current.dotDurationMs * 4) {
                        val pulseCount = pulses.size
                        val packet = MorsePulseCodec.decode(pulses)
                        if (packet == null) {
                            events.emit(AdapterEvent.Diagnostic("audio_morse_packet_decode_failed", mapOf(
                                "pulses" to pulseCount.toString(), "reason" to "sync_or_crc"
                            )))
                        } else {
                            events.emit(AdapterEvent.Diagnostic("audio_morse_packet_decoded", mapOf(
                                "pulses" to pulseCount.toString(), "packetBytes" to packet.size.toString()
                            )))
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
                        pulses.clear()
                        silenceDurationMs = 0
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

    private suspend fun transmit(packet: ByteArray, settings: AudioAdapterSettings) = withContext(Dispatchers.IO) {
        val startedAtMs = android.os.SystemClock.elapsedRealtime()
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
            val gap = ShortArray((SAMPLE_RATE * dot / 2000).coerceAtLeast(1))
            val estimatedDurationMs = pulses.sumOf { if (it) dot * 3L else dot.toLong() } + pulses.size * (dot / 2L)
            events.emit(AdapterEvent.Diagnostic("audio_morse_waveform_started", mapOf(
                "pulses" to pulses.size.toString(), "dotMs" to dot.toString(),
                "estimatedDurationMs" to estimatedDurationMs.toString(), "packetBytes" to packet.size.toString()
            )))
            var samplesWritten = 0L
            pulses.forEachIndexed { index, dash ->
                currentCoroutineContext().ensureActive()
                val durationMs = if (dash) dot * 3 else dot
                val samples = MorseAudioSignalCodec.toneSamples(settings.frequencyHz, durationMs, settings.transmitVolumePercent, SAMPLE_RATE)
                samplesWritten += writeFully(track, samples)
                samplesWritten += writeFully(track, gap)
                if (index > 0 && index % 512 == 0) {
                    events.emit(AdapterEvent.Diagnostic("audio_morse_transmit_progress", mapOf(
                        "pulses" to (index + 1).toString(), "totalPulses" to pulses.size.toString(),
                        "samplesWritten" to samplesWritten.toString(),
                        "playbackHead" to Integer.toUnsignedLong(track.playbackHeadPosition).toString(),
                        "playState" to track.playState.toString()
                    )))
                }
            }
            samplesWritten += writeFully(track, ShortArray(SAMPLE_RATE * dot * 5 / 1000))
            // WRITE_BLOCKING only queues PCM into AudioTrack's buffer. Wait until
            // the hardware playback head consumes every submitted sample.
            events.emit(AdapterEvent.Diagnostic("audio_morse_playback_drain_started", mapOf(
                "samplesWritten" to samplesWritten.toString(),
                "estimatedDurationMs" to (samplesWritten * 1_000L / SAMPLE_RATE).toString()
            )))
            awaitPlaybackDrain(track, samplesWritten)
            val playedSamples = Integer.toUnsignedLong(track.playbackHeadPosition)
            track.stop()
            events.emit(AdapterEvent.Diagnostic("audio_morse_waveform_completed", mapOf(
                "pulses" to pulses.size.toString(), "samplesWritten" to samplesWritten.toString(),
                "playbackHead" to playedSamples.toString(),
                "elapsedMs" to (android.os.SystemClock.elapsedRealtime() - startedAtMs).toString()
            )))
        } finally {
            if (activeTrack === track) activeTrack = null
            runCatching { track.stop() }
            track.release()
        }
    }

    private suspend fun writeFully(track: AudioTrack, samples: ShortArray): Long {
        var offset = 0
        while (offset < samples.size) {
            ensureTransmissionActive()
            val written = track.write(samples, offset, samples.size - offset, AudioTrack.WRITE_BLOCKING)
            ensureTransmissionActive()
            check(written > 0) { "AudioTrack write failed: $written" }
            offset += written
        }
        return offset.toLong()
    }

    private suspend fun awaitPlaybackDrain(track: AudioTrack, samplesWritten: Long) {
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val drainTimeoutMs = max(5_000L, samplesWritten * 1_000L / SAMPLE_RATE + 10_000L)
        while (!AudioPlaybackProgress.hasDrained(samplesWritten, track.playbackHeadPosition)) {
            ensureTransmissionActive()
            check(track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                "AudioTrack stopped before playback drain completed"
            }
            check(android.os.SystemClock.elapsedRealtime() - startedAt < drainTimeoutMs) {
                "AudioTrack playback drain timeout: played=${Integer.toUnsignedLong(track.playbackHeadPosition)} written=$samplesWritten"
            }
            delay(10)
        }
        ensureTransmissionActive()
    }

    private suspend fun ensureTransmissionActive() {
        if (activeTransmissionCancelled) throw AcousticTransmissionCancelledException("cancelled_by_ut")
        currentCoroutineContext().ensureActive()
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
