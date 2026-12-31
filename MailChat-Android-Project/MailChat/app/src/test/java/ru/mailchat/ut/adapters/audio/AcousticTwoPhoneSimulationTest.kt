package ru.mailchat.ut.adapters.audio

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.mailchat.ut.api.AdapterContext
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.AdapterEvent
import ru.mailchat.ut.api.AdapterAcknowledgementLevel
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.UtFrame
import ru.mailchat.ut.core.*
import java.io.File
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.UUID
import javax.crypto.KeyAgreement

/**
 * End-to-end two-phone simulation. Both sides run the production DMT adapter;
 * only the Android PCM hardware boundary is replaced by a deterministic
 * point-to-point sample pipe. This exercises the real discovery, rendezvous,
 * survey, training, identity/key exchange, validation, UT framing and Roger
 * receipt path without relying on a host microphone/speaker.
 */
class AcousticTwoPhoneSimulationTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private class SimulationContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }

    private class VirtualPcmBus {
        private val inbound = ConcurrentHashMap<String, LinkedBlockingQueue<ShortArray>>()
        private val transmitting = linkedSetOf<String>()
        private val phases = ConcurrentHashMap<String, String>()
        private val activeFrames = ConcurrentHashMap<String, String>()
        private val collisionsByPhase = linkedMapOf<String, Int>()
        @Volatile var collisionCount: Int = 0
            private set
        @Volatile var maxConcurrentTransmitters: Int = 0
            private set

        fun queue(nodeId: String) = inbound.computeIfAbsent(nodeId) { LinkedBlockingQueue() }

        @Synchronized
        fun setPhase(nodeId: String, phase: String) {
            phases[nodeId] = phase
        }

        @Synchronized
        fun setActiveFrame(nodeId: String, frameId: String) {
            activeFrames[nodeId] = frameId
        }

        private fun recordCollision() {
            val involved = transmitting.toList().sorted()
            if (involved.size >= 2) {
                val key = involved.joinToString(" + ") { nodeId ->
                    "${nodeId.takeLast(8)}:${phases[nodeId] ?: "UNKNOWN"}:${activeFrames[nodeId] ?: "NO_FRAME"}"
                }
                collisionsByPhase[key] = (collisionsByPhase[key] ?: 0) + 1
            }
        }

        @Synchronized
        fun collisionBreakdown(): Map<String, Int> = collisionsByPhase.toMap()

        @Synchronized
        fun beginTransmission(nodeId: String) {
            transmitting += nodeId
            maxConcurrentTransmitters = maxOf(maxConcurrentTransmitters, transmitting.size)
            if (transmitting.size > 1) {
                collisionCount += 1
                recordCollision()
            }
        }

        @Synchronized
        fun deliver(from: String, to: String, samples: ShortArray) {
            require(from != to)
            if (transmitting.any { it != from }) {
                collisionCount += 1
                recordCollision()
                return // half-duplex collision: the receiving phone gets no valid PCM
            }
            queue(to).put(samples.copyOf())
        }

        @Synchronized
        fun isTransmitting(nodeId: String): Boolean = nodeId in transmitting

        @Synchronized
        fun isIdle(): Boolean = transmitting.isEmpty()

        @Synchronized
        fun resetCollisionMetrics(): Pair<Int, Int> {
            check(transmitting.isEmpty()) { "cannot reset half-duplex metrics while a phone is transmitting" }
            val previous = collisionCount to maxConcurrentTransmitters
            collisionCount = 0
            maxConcurrentTransmitters = 0
            collisionsByPhase.clear()
            return previous
        }

        @Synchronized
        fun endTransmission(nodeId: String) {
            transmitting.remove(nodeId)
            activeFrames.remove(nodeId)
        }
    }

    private class VirtualAudioIo(
        private val localNodeId: String,
        private val peerNodeId: String,
        private val bus: VirtualPcmBus
    ) : AcousticAudioIo {
        override fun hasRecordPermission(context: Context) = true
        override fun minInputBufferSize(sampleRate: Int) = 8_192
        override fun minOutputBufferSize(sampleRate: Int) = 8_192
        override fun outputDiagnostics(context: Context, output: AcousticAudioOutput) = emptyMap<String, String>()

        override fun createInput(
            context: Context,
            sampleRate: Int,
            bufferBytes: Int
        ): AcousticAudioInput = VirtualInput(bus.queue(localNodeId), peerNodeId, sampleRate, bus)

        override fun createOutput(
            context: Context,
            sampleRate: Int,
            bufferBytes: Int
        ): AcousticAudioOutput = VirtualOutput(localNodeId, peerNodeId, sampleRate, bus)

        private class VirtualInput(
            private val queue: LinkedBlockingQueue<ShortArray>,
            private val peerNodeId: String,
            override val sampleRate: Int,
            private val bus: VirtualPcmBus
        ) : AcousticAudioInput {
            @Volatile private var recording = false
            private var pending: ShortArray? = null
            private var pendingOffset = 0
            override val initialized = true
            override val isRecording: Boolean get() = recording

            override fun startRecording() { recording = true }

            override fun read(buffer: ShortArray, offset: Int, size: Int): Int {
                var copied = 0
                while (copied < size && recording) {
                    if (pending == null || pendingOffset >= pending!!.size) {
                        val readSilenceMs = ((size - copied).toLong() * 1_000L / sampleRate).coerceAtLeast(1L)
                        pending = try {
                            queue.poll(readSilenceMs, TimeUnit.MILLISECONDS)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            return copied
                        }
                        pendingOffset = 0
                        if (pending == null || pending!!.isEmpty()) {
                            if (bus.isTransmitting(peerNodeId)) {
                                // The peer is still playing this waveform; its
                                // next paced PCM block is due shortly. Do not
                                // invent a silence gap between adjacent blocks.
                                continue
                            }
                            // The peer is idle, so the real microphone would
                            // deliver room silence. Return zeros at the current
                            // AudioRecord block cadence to close the DMT frame.
                            buffer.fill(0, offset + copied, offset + size)
                            return size
                        }
                    }
                    val current = pending ?: continue
                    val count = minOf(size - copied, current.size - pendingOffset)
                    current.copyInto(buffer, offset + copied, pendingOffset, pendingOffset + count)
                    copied += count
                    pendingOffset += count
                }
                return copied
            }

            override fun stop() { recording = false }
            override fun release() { recording = false }
        }

        private class VirtualOutput(
            private val from: String,
            private val to: String,
            override val sampleRate: Int,
            private val bus: VirtualPcmBus
        ) : AcousticAudioOutput {
            override val initialized = true
            @Volatile private var playing = false
            @Volatile private var head = 0
            override val isPlaying: Boolean get() = playing
            override val playbackHeadPosition: Int get() = head
            override val routedDeviceName: String? = "virtual-pcm:$to"

            override fun setVolume(volume: Float) = Unit
            override fun play() { playing = true; bus.beginTransmission(from) }
            override fun write(buffer: ShortArray, offset: Int, size: Int): Int {
                if (!playing) return -1
                // Stream PCM at the same 240-sample / 5 ms cadence as the
                // virtual AudioRecord reader. Delivering a whole 2048-sample
                // AudioTrack chunk in one burst creates artificial gaps and
                // hides the real trailing-quiet boundary between transmissions.
                var written = 0
                while (written < size) {
                    val count = minOf(240, size - written)
                    val airtimeMs = (count.toLong() * 1_000L / sampleRate).coerceAtLeast(1L)
                    try {
                        Thread.sleep(airtimeMs)
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return -1
                    }
                    if (!playing) return -1
                    bus.deliver(from, to, buffer.copyOfRange(offset + written, offset + written + count))
                    head += count
                    written += count
                }
                return written
            }
            override fun pause() { playing = false; bus.endTransmission(from) }
            override fun flush() = Unit
            override fun stop() { playing = false; bus.endTransmission(from) }
            override fun release() { playing = false; bus.endTransmission(from) }
        }
    }

    private data class RuntimeFixture(
        val runtime: UtRuntime,
        val inbox: FileUtInboxStore
    )

    private data class IncomingFrameSnapshot(
        val endpoint: AdapterEndpoint,
        val frame: UtFrame
    )

    private data class Phone(
        val nodeId: String,
        val adapter: DmtOfdmAudioAdapter,
        val events: Channel<AdapterEvent>,
        val observed: MutableList<AdapterEvent>,
        val collector: Job,
        val storageRoot: File,
        var runtime: UtRuntime,
        var inbox: FileUtInboxStore,
        val runtimeDiagnostics: MutableList<UtRuntimeDiagnostic> = CopyOnWriteArrayList(),
        val inboundResults: MutableMap<String, InboundResult> = ConcurrentHashMap(),
        val inboundFrames: MutableMap<String, IncomingFrameSnapshot> = ConcurrentHashMap(),
        var runtimeCollector: Job? = null
    )

    private fun createUtRuntime(
        localNodeId: String,
        adapter: DmtOfdmAudioAdapter,
        storageRoot: File
    ): RuntimeFixture {
        val outbox = FileUtOutboxStore(File(storageRoot, "outbox"))
        val inbox = FileUtInboxStore(File(storageRoot, "inbox"))
        val dedup = FileDeduplicationStore(File(storageRoot, "dedup"))
        val registry = UtAdapterRegistry().also { it.register(adapter) }
        val endpoints = InMemoryUtEndpointDirectory()
        val planner = RoutePlanner(registry, endpoints)
        val coordinator = TransferCoordinator(outbox, registry, planner, localNodeId)
        val runtime = UtRuntime(
            DefaultUtClient(outbox),
            coordinator,
            registry,
            inbox,
            UtInboundProcessor(localNodeId, FrameReassembler(), inbox, dedup),
            UtInboundAuthenticator { adapterId, endpoint, transfer, frame ->
                adapterId == DmtOfdmAudioAdapter.ADAPTER_ID &&
                    endpoint.adapterId == adapterId &&
                    endpoint.endpointId == transfer.senderNodeId &&
                    frame.senderNodeId == transfer.senderNodeId &&
                    frame.recipientNodeId == localNodeId
            }
        )
        return RuntimeFixture(runtime, inbox)
    }

    private fun observeRuntimeDiagnostics(phone: Phone, scope: CoroutineScope) {
        phone.runtimeCollector?.cancel()
        phone.runtimeCollector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            phone.runtime.diagnostics().collect { phone.runtimeDiagnostics += it }
        }
    }

    private fun restartUtRuntime(phone: Phone, scope: CoroutineScope) {
        val reopened = createUtRuntime(phone.nodeId, phone.adapter, phone.storageRoot)
        phone.runtime = reopened.runtime
        phone.inbox = reopened.inbox
        phone.runtimeDiagnostics.clear()
        observeRuntimeDiagnostics(phone, scope)
    }

    private fun identity(email: String): AcousticLocalIdentity {
        val ed = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val x = KeyPairGenerator.getInstance("X25519").generateKeyPair()
        val edPublic = Base64.getEncoder().encodeToString(ed.public.encoded)
        val xPublic = Base64.getEncoder().encodeToString(x.public.encoded)
        return AcousticLocalIdentity(
            email = email,
            nodeId = AcousticCallsignCodec.nodeId(edPublic),
            ed25519PublicKey = edPublic,
            x25519PublicKey = xPublic,
            sign = { payload -> sign(ed, payload) },
            verify = { encodedKey, payload, signature ->
                verifyEd25519(encodedKey, payload, signature)
            },
            deriveSharedSecret = { encodedKey -> deriveX25519(x, encodedKey) },
            validateX25519PublicKey = { encodedKey ->
                runCatching {
                    KeyFactory.getInstance("X25519").generatePublic(
                        X509EncodedKeySpec(Base64.getDecoder().decode(encodedKey))
                    )
                }.isSuccess
            },
            trustedPeerEd25519PublicKey = { null },
            trustedPeerX25519PublicKey = { null },
            trustedPeerIdentityForNodeId = { null },
            pinPeerKeysAfterConfirmation = { _, _, _ -> true },
            ensurePeerChat = { true }
        )
    }

    private fun sign(pair: KeyPair, payload: ByteArray): String {
        val signer = Signature.getInstance("Ed25519")
        signer.initSign(pair.private)
        signer.update(payload)
        return Base64.getEncoder().encodeToString(signer.sign())
    }

    private fun verifyEd25519(encodedKey: String, payload: ByteArray, encodedSignature: String): Boolean =
        runCatching {
            val publicKey = KeyFactory.getInstance("Ed25519").generatePublic(
                X509EncodedKeySpec(Base64.getDecoder().decode(encodedKey))
            )
            val verifier = Signature.getInstance("Ed25519")
            verifier.initVerify(publicKey)
            verifier.update(payload)
            verifier.verify(Base64.getDecoder().decode(encodedSignature))
        }.getOrDefault(false)

    private fun deriveX25519(pair: KeyPair, encodedKey: String): ByteArray {
        val peerKey = KeyFactory.getInstance("X25519").generatePublic(
            X509EncodedKeySpec(Base64.getDecoder().decode(encodedKey))
        )
        return KeyAgreement.getInstance("X25519").run {
            init(pair.private)
            doPhase(peerKey, true)
            generateSecret()
        }
    }

    private suspend fun nextMatching(
        channel: Channel<AdapterEvent>,
        predicate: (AdapterEvent) -> Boolean,
        timeoutMs: Long = 30_000L
    ): AdapterEvent = withTimeout(timeoutMs) {
        while (true) {
            val event = channel.receive()
            if (predicate(event)) return@withTimeout event
        }
        error("unreachable")
    }

    private fun connectedEvent(event: AdapterEvent): Boolean =
        event is AdapterEvent.Diagnostic &&
            event.code == "acoustic_state_changed" &&
            event.attributes["state"] == AcousticProtocolV2StateMachine.State.CONNECTED.name

    private fun protocolTrace(events: List<AdapterEvent>): List<String> =
        events.filterIsInstance<AdapterEvent.Diagnostic>()
            .filter { event ->
                val code = event.code.lowercase()
                code == "acoustic_state_changed" ||
                    code.contains("rendezvous") ||
                    code.contains("callsign") ||
                    code.contains("roger_beep") ||
                    code.contains("turn_boundary") ||
                    code.contains("peer_turn_end") ||
                    code.contains("turn_end_received") ||
                    code.contains("turn_marker_rejected") ||
                    code.contains("frame_decode") ||
                    code.contains("capture_buffer_overflow") ||
                    code.contains("receiver_paused_for_tx") ||
                    code.contains("receiver_resumed_after_tx") ||
                    code.contains("waveform_started") ||
                    code.contains("waveform_completed") ||
                    code.contains("control_tone") ||
                    code.contains("channel_survey") ||
                    code.contains("survey") ||
                    code.contains("probe") ||
                    code.contains("training") ||
                    code.startsWith("acoustic_connect_")
            }
            .takeLast(180)
            .map { event ->
                event.code + event.attributes.entries.joinToString(prefix = "[", postfix = "]") {
                    entry -> entry.key + "=" + entry.value
                }
            }

    private fun surveyBoundaryCompleted(event: AdapterEvent): Boolean =
        event is AdapterEvent.Diagnostic &&
            event.code == "audio_dmt_channel_survey_peer_turn_boundary_completed"

    private fun surveyStartedEvent(event: AdapterEvent): Boolean =
        event is AdapterEvent.Diagnostic &&
            event.code == "audio_dmt_channel_survey_started"

    private fun surveyTestGateStoppedEvent(event: AdapterEvent): Boolean =
        event is AdapterEvent.Diagnostic &&
            event.code == "audio_dmt_channel_survey_test_gate_stopped"

    private fun assertFirstFourStages(
        phoneName: String,
        events: List<AdapterEvent>,
        expectRogerBeep: Boolean,
        fullLifecycle: Boolean
    ) {
        val diagnostics = events.filterIsInstance<AdapterEvent.Diagnostic>()
        val states = diagnostics.filter { it.code == "acoustic_state_changed" }
            .mapNotNull { it.attributes["state"] }
        val required = listOf(
            AcousticProtocolV2StateMachine.State.DISCOVERY.name,
            AcousticProtocolV2StateMachine.State.RENDEZVOUS.name,
            AcousticProtocolV2StateMachine.State.CHANNEL_SURVEY.name
        )
        var matched = 0
        states.forEach { state ->
            if (matched < required.size && state == required[matched]) matched += 1
        }
        assertEquals(
            "phone $phoneName did not complete stages 1-4; states=$states",
            required.size,
            matched
        )
        val surveyStateIndex = diagnostics.indexOfFirst {
            it.code == "acoustic_state_changed" &&
                it.attributes["state"] == AcousticProtocolV2StateMachine.State.CHANNEL_SURVEY.name
        }
        val boundaryIndex = diagnostics.indexOfFirst {
            it.code == "audio_dmt_channel_survey_peer_turn_boundary_completed"
        }
        assertTrue(
            "phone $phoneName did not complete the previous TX boundary after entering CHANNEL_SURVEY; state=$surveyStateIndex boundary=$boundaryIndex",
            surveyStateIndex >= 0 && boundaryIndex > surveyStateIndex
        )
        assertTrue(
            "phone $phoneName did not observe a rendezvous confirm ACK",
            diagnostics.any {
                it.code == "audio_dmt_rendezvous_confirm_ack_sent" ||
                    it.code == "audio_dmt_rendezvous_confirm_ack_received" ||
                    it.code == "audio_dmt_rendezvous_confirm_acknowledged"
            }
        )
        assertTrue(
            "phone $phoneName did not detect any physical end-of-turn frequency",
            diagnostics.any {
                (it.code == "audio_dmt_control_tone_rx_detected" && it.attributes["command"] == "END") ||
                    it.code == "audio_dmt_roger_beep_audio_detected"
            }
        )
        assertEquals(
            "phone $phoneName emitted unexpected Roger Beep frames",
            expectRogerBeep,
            diagnostics.any { it.code == "audio_dmt_roger_beep_sent" }
        )
        assertEquals(
            "phone $phoneName started the survey boundary more than once",
            1,
            diagnostics.count { it.code == "audio_dmt_channel_survey_peer_turn_boundary_wait_started" }
        )
        assertEquals(
            "phone $phoneName completed the survey boundary an unexpected number of times",
            1,
            diagnostics.count { it.code == "audio_dmt_channel_survey_peer_turn_boundary_completed" }
        )
        assertEquals(
            "phone $phoneName did not enter CHANNEL_SURVEY exactly once",
            1,
            diagnostics.count { it.code == "audio_dmt_channel_survey_started" }
        )
        assertEquals(
            "phone $phoneName stopped at the test handoff gate unexpectedly",
            if (fullLifecycle) 0 else 1,
            diagnostics.count { it.code == "audio_dmt_channel_survey_test_gate_stopped" }
        )
        if (!fullLifecycle) {
            assertEquals(
                "phone $phoneName started a stage-5 survey exchange in first-four-stage mode",
                0,
                diagnostics.count { it.code == "audio_dmt_channel_survey_tx" } +
                    diagnostics.count { it.code == "audio_dmt_channel_survey_waiting_peer" } +
                    diagnostics.count { it.code == "audio_dmt_channel_survey_phase_started" }
            )
        }
    }

    private fun assertFullLifecycle(phoneName: String, events: List<AdapterEvent>) {
        val states = events.filterIsInstance<AdapterEvent.Diagnostic>()
            .filter { it.code == "acoustic_state_changed" }
            .mapNotNull { it.attributes["state"] }
        val required = listOf(
            AcousticProtocolV2StateMachine.State.DISCOVERY.name,
            AcousticProtocolV2StateMachine.State.RENDEZVOUS.name,
            AcousticProtocolV2StateMachine.State.CHANNEL_SURVEY.name,
            AcousticProtocolV2StateMachine.State.CHANNEL_TRAINING.name,
            AcousticProtocolV2StateMachine.State.IDENTIFICATION.name,
            AcousticProtocolV2StateMachine.State.KEY_ESTABLISHMENT.name,
            AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION.name,
            AcousticProtocolV2StateMachine.State.CONNECTED.name
        )
        var matched = 0
        states.forEach { state ->
            if (matched < required.size && state == required[matched]) matched += 1
        }
        assertEquals(
            "phone $phoneName did not traverse full Acoustic v2 lifecycle; states=$states",
            required.size,
            matched
        )
    }

    private suspend fun awaitObserved(
        phone: Phone,
        timeoutMs: Long,
        predicate: (AdapterEvent) -> Boolean
    ): AdapterEvent = withTimeout(timeoutMs) {
        while (true) {
            phone.observed.firstOrNull(predicate)?.let { return@withTimeout it }
            delay(10L)
        }
        throw IllegalStateException("unreachable")
    }

    private suspend fun sendAndVerify(
        sender: Phone,
        receiver: Phone,
        senderName: String,
        receiverName: String,
        sequence: Int,
        expectRogerBeep: Boolean,
        setStage: (String) -> Unit
    ): String {
        val text = "SIM-$senderName-to-$receiverName-$sequence"
        setStage("$senderName->$receiverName #$sequence: encode/send")
        val payload = text.toByteArray(Charsets.UTF_8)
        // AcousticUtFrameCodec requires a canonical UUID transfer ID and
        // derives every frame ID from that UUID plus the zero-padded chunk index.
        val transferId = TransferId(
            UUID.nameUUIDFromBytes(
                "two-phone-transfer-$senderName-$receiverName-$sequence".toByteArray(Charsets.UTF_8)
            ).toString()
        )
        val frameId = "${transferId.value}-0000"
        val now = System.currentTimeMillis()
        val frame = UtFrame(
            protocolVersion = 1,
            transferId = transferId,
            frameId = frameId,
            senderNodeId = sender.nodeId,
            recipientNodeId = receiver.nodeId,
            createdAtMs = now,
            expiresAtMs = now + 300_000L,
            chunkIndex = 0,
            chunkCount = 1,
            payload = payload,
            presentationText = text
        )
        val endpoint = AdapterEndpoint(DmtOfdmAudioAdapter.ADAPTER_ID, receiver.nodeId, receiver.nodeId)
        val sent = sender.adapter.send(endpoint, frame)
        check(sent is ru.mailchat.ut.api.AdapterSendResult.Accepted) {
            "send rejected $frameId: $sent"
        }
        val emittedRogerBeep = sender.observed.filterIsInstance<AdapterEvent.Diagnostic>().any {
            it.code == "audio_dmt_roger_beep_sent" && it.attributes["frameId"] == frameId
        }
        assertEquals(
            "$senderName Roger Beep emission mismatch for $frameId",
            expectRogerBeep,
            emittedRogerBeep
        )

        setStage("$senderName->$receiverName #$sequence: wait incoming frame")
        // Poll the shared event history instead of consuming the Channel. During
        // simultaneous A/B sends, multiple test coroutines can otherwise steal
        // each other's IncomingFrame or ReceiptObserved events from one Channel.
        val incoming = awaitObserved(receiver, 45_000L) {
            it is AdapterEvent.IncomingFrame && it.frame.frameId == frameId
        } as AdapterEvent.IncomingFrame
        // UT processing is asynchronous so the adapter event collector remains free
        // to route both peers' receipts while the test checks durable persistence.
        withTimeout(45_000L) {
            while (receiver.inboundResults[frameId] == null) delay(10L)
        }
        assertEquals(text, String(incoming.frame.payload, Charsets.UTF_8))
        assertEquals(sender.nodeId, incoming.frame.senderNodeId)
        assertEquals(receiver.nodeId, incoming.frame.recipientNodeId)

        // The asynchronous event collector has now completed the real UT Runtime
        // authentication, durable FileUtInboxStore commit and peer receipt.
        setStage("$senderName->$receiverName #$sequence: verify durable UT Inbox")
        val inboundResult = receiver.inboundResults[frameId]
        assertTrue("$receiverName UT Runtime did not persist $frameId: $inboundResult",
            inboundResult is InboundResult.Persisted && !inboundResult.duplicate)
        val persisted = receiver.inbox.get(sender.nodeId, transferId)
        assertNotNull("$receiverName durable Inbox record missing for $frameId", persisted)
        assertTrue("durable Inbox payload mismatch for $frameId",
            persisted!!.payload.contentEquals(payload))
        withTimeout(5_000L) {
            while (receiver.runtimeDiagnostics.none {
                it.code == "peer_receipt_sent" && it.transferId == transferId
            }) delay(10L)
        }
        val committedIndex = receiver.runtimeDiagnostics.indexOfFirst {
            it.code == "inbox_committed" && it.transferId == transferId
        }
        val receiptIndex = receiver.runtimeDiagnostics.indexOfFirst {
            it.code == "peer_receipt_sent" && it.transferId == transferId
        }
        assertTrue(
            "UT peer receipt must follow durable Inbox commit for $frameId; commit=$committedIndex receipt=$receiptIndex",
            committedIndex >= 0 && receiptIndex > committedIndex
        )
        assertTrue(
            "$receiverName did not emit acoustic Roger Beep for receipt $frameId",
            receiver.observed.filterIsInstance<AdapterEvent.Diagnostic>().any {
                it.code == "audio_dmt_roger_beep_sent" && it.attributes["frameId"] == frameId
            }
        )

        setStage("$senderName->$receiverName #$sequence: wait peer delivery receipt")
        awaitObserved(sender, 45_000L) {
            it is AdapterEvent.ReceiptObserved && it.frameId == frameId &&
                it.level == AdapterAcknowledgementLevel.PEER_UT_RECEIVED
        }
        assertTrue(
            "$senderName did not return to RX after $frameId",
            sender.observed.filterIsInstance<AdapterEvent.Diagnostic>().any {
                it.code == "audio_dmt_receiver_resumed_after_tx" && it.attributes["frameId"] == frameId
            }
        )
        assertTrue(
            "$receiverName did not return to RX after receipt $frameId",
            receiver.observed.filterIsInstance<AdapterEvent.Diagnostic>().any {
                it.code == "audio_dmt_receiver_resumed_after_tx" && it.attributes["frameId"] == frameId
            }
        )
        return text
    }

    @Test
    fun twoVirtualPhonesCompleteAcousticV2AndExchangeSixMessagesEachWithoutFixedSendOrder() = runBlocking {
        val fullLifecycle = System.getProperty("mc.acoustic.fullLifecycle") == "true" ||
            System.getenv("MC_ACOUSTIC_FULL_LIFECYCLE") == "true"
        val bus = VirtualPcmBus()
        val context = SimulationContext()
        val identityA = identity("phone-a@simulation.invalid")
        val identityB = identity("phone-b@simulation.invalid")
        // Use realistic discovery intervals instead of sub-second intervals shorter
        // than the 474 ms callsign waveform. Different windows reduce repeated
        // overlap while retaining independent, randomized discovery schedules.
        val settingsA = AudioAdapterSettings(
            enabled = true,
            automaticTuning = true,
            // Keep the next beacon outside the rendezvous arbitration window:
            // 3.0-3.2 s exceeds the 650 ms tie-break plus a callsign/request turn.
            beaconIntervalFromSeconds = 3.0,
            beaconIntervalToSeconds = 3.2,
            rogerBeepEnabled = true
        )
        val settingsB = AudioAdapterSettings(
            enabled = true,
            automaticTuning = true,
            beaconIntervalFromSeconds = 20.0,
            beaconIntervalToSeconds = 21.0,
            rogerBeepEnabled = false
        )
        val adapterA = DmtOfdmAudioAdapter(
            localNodeId = identityA.nodeId,
            settingsProvider = { settingsA },
            discoveryBeaconProvider = { AcousticCallsignCodec.encode(identityA.ed25519PublicKey) },
            localIdentityProvider = { identityA },
            audioIo = VirtualAudioIo(identityA.nodeId, identityB.nodeId, bus),
            stopAfterSurveyHandoffForTest = !fullLifecycle
        )
        val adapterB = DmtOfdmAudioAdapter(
            localNodeId = identityB.nodeId,
            settingsProvider = { settingsB },
            discoveryBeaconProvider = { AcousticCallsignCodec.encode(identityB.ed25519PublicKey) },
            localIdentityProvider = { identityB },
            audioIo = VirtualAudioIo(identityB.nodeId, identityA.nodeId, bus),
            stopAfterSurveyHandoffForTest = !fullLifecycle
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val observedA = CopyOnWriteArrayList<AdapterEvent>()
        val observedB = CopyOnWriteArrayList<AdapterEvent>()
        val channelA = Channel<AdapterEvent>(Channel.UNLIMITED)
        val channelB = Channel<AdapterEvent>(Channel.UNLIMITED)
        val report = mutableListOf<String>()
        val startedAtMs = System.currentTimeMillis()
        var stage = "adapter initialization"
        try {
            adapterA.initialize(AdapterContext(context))
            adapterB.initialize(AdapterContext(context))
            lateinit var phoneA: Phone
            lateinit var phoneB: Phone
            val collectorA = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                adapterA.observeEvents().collect {
                    if (it is AdapterEvent.Diagnostic) {
                        when (it.code) {
                            "acoustic_state_changed" ->
                                bus.setPhase(identityA.nodeId, it.attributes["state"] ?: "UNKNOWN")
                            "audio_dmt_turn_started", "audio_dmt_control_tone_tx_started" ->
                                it.attributes["frameId"]?.let { frameId -> bus.setActiveFrame(identityA.nodeId, frameId) }
                            "acoustic_peer_state_observed", "acoustic_peer_state_confirmed" -> {
                                val peer = it.attributes["peerNodeId"]
                                if (!peer.isNullOrBlank()) bus.setPhase(peer, it.attributes["state"] ?: "UNKNOWN")
                            }
                        }
                    }
                    if (it is AdapterEvent.IncomingFrame) {
                        val incomingFrame = it
                        observedA += incomingFrame
                        // Publish immediately so simultaneous senders cannot steal each
                        // other's receipt while both are still waiting for IncomingFrame.
                        channelA.send(incomingFrame)
                        scope.launch {
                            phoneA.inboundFrames[incomingFrame.frame.frameId] =
                                IncomingFrameSnapshot(incomingFrame.endpoint, incomingFrame.frame)
                            phoneA.inboundResults[incomingFrame.frame.frameId] = runCatching {
                                phoneA.runtime.handleIncomingFrame(
                                    incomingFrame.endpoint.adapterId,
                                    incomingFrame.endpoint,
                                    incomingFrame.frame
                                )
                            }.getOrElse { error ->
                                phoneA.observed += AdapterEvent.Diagnostic(
                                    "simulation_ut_inbound_failed",
                                    mapOf(
                                        "frameId" to incomingFrame.frame.frameId,
                                        "error" to error.javaClass.simpleName
                                    )
                                )
                                InboundResult.Incomplete
                            }
                        }
                    } else {
                        observedA += it
                        channelA.send(it)
                    }
                }
            }
            val collectorB = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                adapterB.observeEvents().collect {
                    if (it is AdapterEvent.Diagnostic) {
                        when (it.code) {
                            "acoustic_state_changed" ->
                                bus.setPhase(identityB.nodeId, it.attributes["state"] ?: "UNKNOWN")
                            "audio_dmt_turn_started", "audio_dmt_control_tone_tx_started" ->
                                it.attributes["frameId"]?.let { frameId -> bus.setActiveFrame(identityB.nodeId, frameId) }
                            "acoustic_peer_state_observed", "acoustic_peer_state_confirmed" -> {
                                val peer = it.attributes["peerNodeId"]
                                if (!peer.isNullOrBlank()) bus.setPhase(peer, it.attributes["state"] ?: "UNKNOWN")
                            }
                        }
                    }
                    if (it is AdapterEvent.IncomingFrame) {
                        val incomingFrame = it
                        observedB += incomingFrame
                        // Publish immediately so simultaneous senders cannot steal each
                        // other's receipt while both are still waiting for IncomingFrame.
                        channelB.send(incomingFrame)
                        scope.launch {
                            phoneB.inboundFrames[incomingFrame.frame.frameId] =
                                IncomingFrameSnapshot(incomingFrame.endpoint, incomingFrame.frame)
                            phoneB.inboundResults[incomingFrame.frame.frameId] = runCatching {
                                phoneB.runtime.handleIncomingFrame(
                                    incomingFrame.endpoint.adapterId,
                                    incomingFrame.endpoint,
                                    incomingFrame.frame
                                )
                            }.getOrElse { error ->
                                phoneB.observed += AdapterEvent.Diagnostic(
                                    "simulation_ut_inbound_failed",
                                    mapOf(
                                        "frameId" to incomingFrame.frame.frameId,
                                        "error" to error.javaClass.simpleName
                                    )
                                )
                                InboundResult.Incomplete
                            }
                        }
                    } else {
                        observedB += it
                        channelB.send(it)
                    }
                }
            }
            val storageA = temporaryFolder.newFolder("phone-a")
            val storageB = temporaryFolder.newFolder("phone-b")
            val runtimeA = createUtRuntime(identityA.nodeId, adapterA, storageA)
            val runtimeB = createUtRuntime(identityB.nodeId, adapterB, storageB)
            phoneA = Phone(identityA.nodeId, adapterA, channelA, observedA, collectorA, storageA, runtimeA.runtime, runtimeA.inbox)
            phoneB = Phone(identityB.nodeId, adapterB, channelB, observedB, collectorB, storageB, runtimeB.runtime, runtimeB.inbox)
            observeRuntimeDiagnostics(phoneA, scope)
            observeRuntimeDiagnostics(phoneB, scope)

            stage = "start receiver A"
            adapterA.startReceiving()
            stage = "wait for phone A's first completed callsign"
            nextMatching(channelA, {
                it is AdapterEvent.Diagnostic && it.code == "audio_dmt_callsign_transmitted"
            }, 20_000L)

            // Start B only after A has completed its first physical beacon and
            // returned to RX. A's 1.0–1.2 s interval is longer than the 474 ms
            // callsign burst, so the next A beacon remains separated from B startup.
            stage = "start receiver B after A beacon"
            adapterB.startReceiving()

            // The test gate stops after the CHANNEL_SURVEY handoff, before any stage-5 READY frame.
            stage = "wait phone A completes first four stages"
            nextMatching(channelA, ::surveyBoundaryCompleted, 45_000L)
            nextMatching(channelA, ::surveyStartedEvent, 5_000L)
            if (!fullLifecycle) nextMatching(channelA, ::surveyTestGateStoppedEvent, 5_000L)
            stage = "wait phone B completes first four stages"
            nextMatching(channelB, ::surveyBoundaryCompleted, 45_000L)
            nextMatching(channelB, ::surveyStartedEvent, 5_000L)
            if (!fullLifecycle) nextMatching(channelB, ::surveyTestGateStoppedEvent, 5_000L)
            stage = "assert first four stages on A and B"
            assertFirstFourStages("A", observedA, expectRogerBeep = true, fullLifecycle = fullLifecycle)
            assertFirstFourStages("B", observedB, expectRogerBeep = false, fullLifecycle = fullLifecycle)
            withTimeout(5_000L) {
                while (!bus.isIdle()) delay(10L)
            }
            val firstFourCollisionBreakdown = bus.collisionBreakdown()
            val firstFourCollisionMetrics = bus.resetCollisionMetrics()
            report += "STAGES: DISCOVERY -> RENDEZVOUS -> CHANNEL_SURVEY handoff completed on both virtual phones"
            report += "FIRST-FOUR PCM COLLISIONS: ${firstFourCollisionMetrics.first}; peak simultaneous transmitters: ${firstFourCollisionMetrics.second}"
            report += "FIRST-FOUR COLLISION PHASE BREAKDOWN: " + firstFourCollisionBreakdown.entries
                .sortedByDescending { it.value }
                .joinToString("; ") { "${it.key}=${it.value}" }.ifBlank { "none" }
            assertEquals("first-four-stage half-duplex collisions", 0, firstFourCollisionMetrics.first)
            assertTrue("first-four-stage simultaneous transmitters exceeded one", firstFourCollisionMetrics.second <= 1)
            if (!fullLifecycle) {
                report += "DURATION: ${System.currentTimeMillis() - startedAtMs} ms"
                report += "RESULT: PASS (first four stages only)"
                println("ACOUSTIC_TWO_PHONE_SIMULATION_REPORT\\n" + report.joinToString("\\n"))
                return@runBlocking
            }

            stage = "wait phone A CONNECTED (extended full-lifecycle mode)"
            nextMatching(channelA, ::connectedEvent, 120_000L)
            stage = "wait phone B CONNECTED (extended full-lifecycle mode)"
            nextMatching(channelB, ::connectedEvent, 120_000L)
            stage = "assert full lifecycle A"
            assertFullLifecycle("A", observedA)
            stage = "assert full lifecycle B"
            assertFullLifecycle("B", observedB)
            stage = "assert survey boundary reset before training A and B"
            fun assertSurveyBoundaryReset(phone: String, observed: List<AdapterEvent>) {
                val diagnostics = observed.filterIsInstance<AdapterEvent.Diagnostic>()
                val resetIndex = diagnostics.indexOfFirst {
                    it.code == "audio_dmt_peer_turn_boundary_reset" &&
                        it.attributes["reason"] == "channel_survey_completed"
                }
                val firstTrainingIndex = diagnostics.indexOfFirst {
                    it.code == "TRAINING_TURN_STARTED" || it.code == "TRAINING_RX_WINDOW_STARTED"
                }
                assertTrue(
                    "phone $phone must reset the pre-survey turn boundary before channel training; reset=$resetIndex training=$firstTrainingIndex",
                    resetIndex >= 0 && firstTrainingIndex > resetIndex
                )
            }
            fun assertSurveyWaitsForPeerTurnBoundary(phone: String, observed: List<AdapterEvent>) {
                val diagnostics = observed.filterIsInstance<AdapterEvent.Diagnostic>()
                val waitCompleted = diagnostics.indexOfFirst {
                    it.code == "audio_dmt_channel_survey_peer_turn_boundary_completed"
                }
                val firstSurveyTx = diagnostics.indexOfFirst {
                    it.code == "audio_dmt_channel_survey_tx"
                }
                assertTrue(
                    "phone $phone must finish the previous peer TX turn before its first survey frame; boundary=$waitCompleted firstSurveyTx=$firstSurveyTx",
                    waitCompleted >= 0 && firstSurveyTx > waitCompleted
                )
            }
            assertSurveyBoundaryReset("A", observedA)
            assertSurveyBoundaryReset("B", observedB)
            assertSurveyWaitsForPeerTurnBoundary("A", observedA)
            assertSurveyWaitsForPeerTurnBoundary("B", observedB)
            stage = "verify digital Roger marker is routed during channel survey"
            val surveyRogerRoutes = (observedA + observedB).filterIsInstance<AdapterEvent.Diagnostic>()
                .count { it.code == "audio_dmt_channel_survey_roger_beep_routed" }
            val surveyRogerReceipts = (observedA + observedB).filterIsInstance<AdapterEvent.Diagnostic>()
                .count {
                    it.code == "audio_dmt_roger_beep_received" &&
                        it.attributes["protocolState"] == "CHANNEL_SURVEY"
                }
            assertTrue(
                "at least one digital Roger marker must be routed and handled during CHANNEL_SURVEY; routes=$surveyRogerRoutes received=$surveyRogerReceipts",
                surveyRogerRoutes >= 1 && surveyRogerReceipts >= 1
            )
            stage = "wait for both phones to return to RX after CONNECTED"
            withTimeout(5_000L) {
                while (!bus.isIdle()) delay(10L)
            }
            val preConnectedCollisionBreakdown = bus.collisionBreakdown()
            val preConnectedCollisionMetrics = bus.resetCollisionMetrics()
            stage = "connection established"
            report += "CONNECTION: both virtual phones reached CONNECTED; full lifecycle verified on A and B"
            report += "PRE-CONNECT DISCOVERY/BOOTSTRAP COLLISIONS: ${preConnectedCollisionMetrics.first}; peak transmitters: ${preConnectedCollisionMetrics.second}"
            report += "PRE-CONNECT COLLISION PHASE BREAKDOWN: " + preConnectedCollisionBreakdown
                .entries.sortedByDescending { it.value }
                .joinToString("; ") { "${it.key}=${it.value}" }.ifBlank { "none" }
            assertEquals("pre-CONNECTED half-duplex collisions", 0, preConnectedCollisionMetrics.first)
            assertTrue(
                "pre-CONNECTED simultaneous transmitters exceeded one",
                preConnectedCollisionMetrics.second <= 1
            )
            report += "PHONE A phases: " + observedA.filterIsInstance<AdapterEvent.Diagnostic>()
                .filter { it.code == "acoustic_state_changed" }
                .mapNotNull { it.attributes["state"] }.distinct().joinToString(" -> ")
            report += "PHONE B phases: " + observedB.filterIsInstance<AdapterEvent.Diagnostic>()
                .filter { it.code == "acoustic_state_changed" }
                .mapNotNull { it.attributes["state"] }.distinct().joinToString(" -> ")

            val successfulMessages = mutableListOf<String>()

            // Both peers may initiate immediately after CONNECTED. The TDD
            // arbiter, not a test-imposed A/B queue, must serialize the medium.
            stage = "simultaneous independent sends A->B #1 and B->A #1"
            val firstPair = coroutineScope {
                val fromA = async {
                    sendAndVerify(phoneA, phoneB, "A", "B", 1, expectRogerBeep = true) { stage = it }
                }
                val fromB = async {
                    sendAndVerify(phoneB, phoneA, "B", "A", 1, expectRogerBeep = false) { stage = it }
                }
                listOf(fromA.await(), fromB.await())
            }
            successfulMessages += firstPair

            // Re-submit the exact same authenticated transfer to UT. The durable
            // Inbox and dedup stores must return the existing record, not create
            // a second pending entry. Reopen both stores through a fresh runtime
            // to model a UT Runtime restart over the same durable storage, then replay it once more.
            stage = "verify duplicate transfer deduplication on phone B"
            val firstIncoming = phoneB.inboundFrames.values.first {
                String(it.frame.payload, Charsets.UTF_8) == "SIM-A-to-B-1"
            }
            val firstTransferId = firstIncoming.frame.transferId
            val pendingBeforeDuplicate = phoneB.inbox.countPending()
            val duplicateBeforeRestart = phoneB.runtime.handleIncomingFrame(
                firstIncoming.endpoint.adapterId, firstIncoming.endpoint, firstIncoming.frame
            )
            assertTrue("duplicate transfer was not recognized before restart: $duplicateBeforeRestart",
                duplicateBeforeRestart is InboundResult.Persisted && duplicateBeforeRestart.duplicate)
            assertEquals("duplicate created a second Inbox entry", pendingBeforeDuplicate, phoneB.inbox.countPending())

            stage = "reopen phone B durable UT Inbox and dedup after restart"
            restartUtRuntime(phoneB, scope)
            val restored = phoneB.inbox.get(phoneA.nodeId, firstTransferId)
            assertNotNull("phone B lost its committed Inbox record after restart", restored)
            assertTrue("phone B restored a different payload after restart",
                restored!!.payload.contentEquals(firstIncoming.frame.payload))
            val duplicateAfterRestart = phoneB.runtime.handleIncomingFrame(
                firstIncoming.endpoint.adapterId, firstIncoming.endpoint, firstIncoming.frame
            )
            assertTrue("replayed transfer was not deduplicated after restart: $duplicateAfterRestart",
                duplicateAfterRestart is InboundResult.Persisted && duplicateAfterRestart.duplicate)
            assertEquals("restart replay created a duplicate Inbox entry", pendingBeforeDuplicate, phoneB.inbox.countPending())

            // The remaining messages deliberately use a non-alternating order.
            val remaining = listOf(
                Triple(phoneB, phoneA, Triple("B", "A", 2)),
                Triple(phoneA, phoneB, Triple("A", "B", 3)),
                Triple(phoneB, phoneA, Triple("B", "A", 3)),
                Triple(phoneA, phoneB, Triple("A", "B", 2)),
                Triple(phoneA, phoneB, Triple("A", "B", 4)),
                Triple(phoneB, phoneA, Triple("B", "A", 4)),
                Triple(phoneB, phoneA, Triple("B", "A", 5)),
                Triple(phoneA, phoneB, Triple("A", "B", 5)),
                Triple(phoneA, phoneB, Triple("A", "B", 6)),
                Triple(phoneB, phoneA, Triple("B", "A", 6))
            )
            remaining.forEach { (sender, receiver, metadata) ->
                val (senderName, receiverName, sequence) = metadata
                stage = "$senderName->$receiverName #$sequence"
                successfulMessages += sendAndVerify(
                    sender, receiver, senderName, receiverName, sequence,
                    expectRogerBeep = senderName == "A"
                ) { stage = it }
            }
            report += "MESSAGES: " + successfulMessages.joinToString(", ")
            assertEquals("phone A durable Inbox count", 6, phoneA.inbox.countPending())
            assertEquals("phone B durable Inbox count", 6, phoneB.inbox.countPending())
            report += "DELIVERY RECEIPTS: 12/12"
            report += "DURABLE UT INBOX: A=6, B=6; duplicate replay before/after UT Runtime restart: PASS"
            report += "PCM COLLISIONS: ${bus.collisionCount}; peak simultaneous transmitters: ${bus.maxConcurrentTransmitters}"
            report += "DURATION: ${System.currentTimeMillis() - startedAtMs} ms"
            assertEquals("virtual half-duplex channel collision count", 0, bus.collisionCount)
            assertTrue("more than one virtual phone transmitted at once", bus.maxConcurrentTransmitters <= 1)
            report += "RESULT: PASS"
            println("ACOUSTIC_TWO_PHONE_SIMULATION_REPORT\n" + report.joinToString("\n"))
            assertEquals(12, successfulMessages.size)
        } catch (error: Throwable) {
            report += "FAILED STAGE: $stage"
            report += "DURATION: ${System.currentTimeMillis() - startedAtMs} ms"
            report += "PCM COLLISIONS: ${bus.collisionCount}; peak simultaneous transmitters: ${bus.maxConcurrentTransmitters}"
            report += "COLLISION PHASE BREAKDOWN: " + bus.collisionBreakdown().entries.joinToString(" | ") { "${it.key}=${it.value}" }
            report += "RESULT: FAIL"
            report += "ERROR: ${error.javaClass.simpleName}: ${error.message}"
            report += "PHONE A last states: " + observedA.filterIsInstance<AdapterEvent.Diagnostic>()
                .filter { it.code == "acoustic_state_changed" }.takeLast(12)
                .joinToString(" | ") { it.attributes["state"] ?: "?" }
            report += "PHONE B last states: " + observedB.filterIsInstance<AdapterEvent.Diagnostic>()
                .filter { it.code == "acoustic_state_changed" }.takeLast(12)
                .joinToString(" | ") { it.attributes["state"] ?: "?" }
            report += "PHONE A rendezvous/callsign trace:"
            report += protocolTrace(observedA).map { "A $it" }
            report += "PHONE B rendezvous/callsign trace:"
            report += protocolTrace(observedB).map { "B $it" }
            report += "PHONE A observed receipts: " + observedA.filterIsInstance<AdapterEvent.ReceiptObserved>()
                .joinToString(" | ") { it.frameId + ":" + it.level.name }
            report += "PHONE B observed receipts: " + observedB.filterIsInstance<AdapterEvent.ReceiptObserved>()
                .joinToString(" | ") { it.frameId + ":" + it.level.name }
            report += "PHONE A receipt diagnostics: " + observedA.filterIsInstance<AdapterEvent.Diagnostic>()
                .filter { it.code.contains("roger") || it.code.contains("receipt") }.takeLast(30)
                .joinToString(" | ") { it.code + it.attributes.entries.joinToString(prefix = "[", postfix = "]") { e -> e.key + "=" + e.value } }
            report += "PHONE B receipt diagnostics: " + observedB.filterIsInstance<AdapterEvent.Diagnostic>()
                .filter { it.code.contains("roger") || it.code.contains("receipt") }.takeLast(30)
                .joinToString(" | ") { it.code + it.attributes.entries.joinToString(prefix = "[", postfix = "]") { e -> e.key + "=" + e.value } }
            report += "PHONE A recent diagnostics: " + observedA.filterIsInstance<AdapterEvent.Diagnostic>()
                .takeLast(20).joinToString(" | ") { it.code + it.attributes.entries.joinToString(prefix = "[", postfix = "]") { e -> e.key + "=" + e.value } }
            report += "PHONE B recent diagnostics: " + observedB.filterIsInstance<AdapterEvent.Diagnostic>()
                .takeLast(20).joinToString(" | ") { it.code + it.attributes.entries.joinToString(prefix = "[", postfix = "]") { e -> e.key + "=" + e.value } }
            println("ACOUSTIC_TWO_PHONE_SIMULATION_REPORT\n" + report.joinToString("\n"))
            throw AssertionError("Two-phone simulation failed; machine-readable diagnostic follows:\n" + report.joinToString("\n"), error)
        } finally {
            runCatching { adapterA.shutdown() }
            runCatching { adapterB.shutdown() }
            scope.cancel()
            channelA.close()
            channelB.close()
        }
    }
}
