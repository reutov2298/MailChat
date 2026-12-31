package ru.mailchat.ut

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.mailchat.ut.api.*
import ru.mailchat.ut.core.*

class UtInboundPipelineTest {
    @get:Rule val temporaryFolder = TemporaryFolder()
    private val now = 1_800_000_000_000L

    private fun outbound(payload: ByteArray = ByteArray(1500) { (it % 127).toByte() }) =
        OutboundTransfer(
            transferId = TransferId("incoming-0001"),
            recipientNodeId = "node-local-0001",
            payload = payload,
            createdAtMs = now,
            expiresAtMs = now + 60_000
        )

    private fun frames(payload: ByteArray = outbound().payload) =
        FrameFragmenter().fragment(outbound(payload), "node-peer-0001", 700)

    @Test fun inboxPersistsCompleteOpaquePayloadAcrossInstances() {
        val dir = temporaryFolder.newFolder("inbox")
        val item = IncomingTransfer(TransferId("incoming-0001"), "node-peer-0001",
            byteArrayOf(0, -1, 4, 8), now, "adapter.a")
        assertEquals(InboxPersistResult.INSERTED, FileUtInboxStore(dir).persist(item))
        val restored = FileUtInboxStore(dir).get(item.senderNodeId, item.transferId)!!
        assertArrayEquals(item.payload, restored.payload)
        assertEquals(item.adapterId, restored.adapterId)
        assertEquals(1, FileUtInboxStore(dir).countPending())
        assertTrue(FileUtInboxStore(dir).markDelivered(item.senderNodeId, item.transferId))
        assertEquals(0, FileUtInboxStore(dir).countPending())
    }

    @Test fun inboxIdempotencyIsAcrossAdaptersAndRejectsPayloadCollision() {
        val store = FileUtInboxStore(temporaryFolder.newFolder("inbox-idempotent"))
        val first = IncomingTransfer(TransferId("incoming-0001"), "node-peer-0001",
            byteArrayOf(1, 2, 3), now, "adapter.a")
        assertEquals(InboxPersistResult.INSERTED, store.persist(first))
        assertEquals(InboxPersistResult.ALREADY_EXISTS, store.persist(first.copy(adapterId = "adapter.b")))
        var rejected = false
        try { store.persist(first.copy(payload = byteArrayOf(9))) }
        catch (_: IllegalStateException) { rejected = true }
        assertTrue(rejected)
    }

    @Test fun fragmenterAndReassemblerHandleOutOfOrderAndDuplicates() {
        val parts = frames()
        assertTrue(parts.size > 1)
        val reassembler = FrameReassembler()
        assertNull(reassembler.accept(parts[1], "adapter.a", now))
        assertNull(reassembler.accept(parts[1], "adapter.a", now)) // identical duplicate
        var completed: IncomingTransfer? = null
        parts.filter { it.chunkIndex != 1 }.reversed().forEach {
            val result = reassembler.accept(it, "adapter.a", now)
            if (result != null) completed = result
        }
        assertNotNull(completed)
        assertArrayEquals(outbound().payload, completed!!.payload)
    }

    @Test fun inboundProcessorDoesNotExposeOrAckPartialTransfer() {
        val inbox = FileUtInboxStore(temporaryFolder.newFolder("inbox-partial"))
        val dedup = FileDeduplicationStore(temporaryFolder.newFolder("dedup-partial"))
        val processor = UtInboundProcessor("node-local-0001", FrameReassembler(), inbox, dedup, clock = { now })
        val parts = frames()
        assertEquals(InboundResult.Incomplete, processor.accept(parts.first(), "adapter.a"))
        assertEquals(0, inbox.countPending())
        assertFalse(dedup.contains("node-peer-0001", TransferId("incoming-0001"), now))
    }

    @Test fun inboundProcessorPersistsBeforeReturningAckEligibleResultAndDeduplicates() {
        val inboxDir = temporaryFolder.newFolder("inbox-complete")
        val dedupDir = temporaryFolder.newFolder("dedup-complete")
        val inbox = FileUtInboxStore(inboxDir)
        val dedup = FileDeduplicationStore(dedupDir)
        val processor = UtInboundProcessor("node-local-0001", FrameReassembler(), inbox, dedup, clock = { now })
        val parts = frames()
        var result: InboundResult = InboundResult.Incomplete
        parts.reversed().forEach { result = processor.accept(it, "adapter.a") }
        assertTrue(result is InboundResult.Persisted)
        assertEquals(1, FileUtInboxStore(inboxDir).countPending())
        assertTrue(FileDeduplicationStore(dedupDir).contains("node-peer-0001", TransferId("incoming-0001"), now))
        var duplicate: InboundResult = InboundResult.Incomplete
        parts.forEach { duplicate = processor.accept(it, "adapter.b") }
        assertTrue(duplicate is InboundResult.Persisted && duplicate.duplicate)
    }


    @Test fun authenticationRunsOnceOnlyAfterAllFragmentsAreReassembled() {
        val inbox = FileUtInboxStore(temporaryFolder.newFolder("inbox-auth-after-assembly"))
        val dedup = FileDeduplicationStore(temporaryFolder.newFolder("dedup-auth-after-assembly"))
        val processor = UtInboundProcessor("node-local-0001", FrameReassembler(), inbox, dedup, clock = { now })
        val parts = frames()
        var authenticationCalls = 0

        parts.dropLast(1).forEach { part ->
            val result = processor.accept(part, "adapter.a") { _, _ ->
                authenticationCalls++
                true
            }
            assertEquals(InboundResult.Incomplete, result)
        }
        assertEquals(0, authenticationCalls)
        assertEquals(0, inbox.countPending())

        val result = processor.accept(parts.last(), "adapter.a") { complete, metadata ->
            authenticationCalls++
            assertArrayEquals(outbound().payload, complete.payload)
            assertEquals(parts.first().senderNodeId, metadata.senderNodeId)
            assertEquals(parts.first().recipientNodeId, metadata.recipientNodeId)
            assertEquals(parts.first().transferId, metadata.transferId)
            assertEquals(0, metadata.chunkIndex)
            assertEquals(1, metadata.chunkCount)
            assertEquals("${parts.first().transferId.value}-0000", metadata.frameId)
            true
        }
        assertTrue(result is InboundResult.Persisted)
        assertEquals(1, authenticationCalls)
        assertEquals(1, inbox.countPending())
    }

    @Test fun rejectedCompletePayloadNeverReachesInboxOrDedup() {
        val inbox = FileUtInboxStore(temporaryFolder.newFolder("inbox-auth-rejected"))
        val dedup = FileDeduplicationStore(temporaryFolder.newFolder("dedup-auth-rejected"))
        val processor = UtInboundProcessor("node-local-0001", FrameReassembler(), inbox, dedup, clock = { now })
        val parts = frames()
        var result: InboundResult = InboundResult.Incomplete
        var calls = 0
        parts.forEach { part ->
            result = processor.accept(part, "adapter.a") { complete, _ ->
                calls++
                assertArrayEquals(outbound().payload, complete.payload)
                false
            }
        }
        assertEquals(InboundResult.AuthenticationRejected, result)
        assertEquals(1, calls)
        assertEquals(0, inbox.countPending())
        assertFalse(dedup.contains("node-peer-0001", TransferId("incoming-0001"), now))
    }

    @Test fun inboundProcessorAcceptsOnlyAdapterApprovedBroadcastAlias() {
        val inbox = FileUtInboxStore(temporaryFolder.newFolder("inbox-broadcast"))
        val dedup = FileDeduplicationStore(temporaryFolder.newFolder("dedup-broadcast"))
        val processor = UtInboundProcessor("node-local-0001", FrameReassembler(), inbox, dedup, clock = { now })
        val broadcastFrame = frames(byteArrayOf(1, 2, 3, 4)).single()
            .copy(recipientNodeId = "audio-broadcast-node")
        val accepted = processor.accept(
            broadcastFrame,
            "audio.adapter",
            acceptedRecipientNodeIds = setOf("audio-broadcast-node")
        )
        assertTrue(accepted is InboundResult.Persisted)
        assertEquals(1, inbox.countPending())

        val rejectingProcessor = UtInboundProcessor(
            "node-local-0001",
            FrameReassembler(),
            FileUtInboxStore(temporaryFolder.newFolder("inbox-broadcast-rejected")),
            FileDeduplicationStore(temporaryFolder.newFolder("dedup-broadcast-rejected")),
            clock = { now }
        )
        var rejected = false
        try {
            rejectingProcessor.accept(broadcastFrame, "other.adapter")
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @Test fun authenticatorReceivesNormalizedRecipientForApprovedBroadcastAlias() {
        val inbox = FileUtInboxStore(temporaryFolder.newFolder("inbox-broadcast-auth"))
        val dedup = FileDeduplicationStore(temporaryFolder.newFolder("dedup-broadcast-auth"))
        val processor = UtInboundProcessor("node-local-0001", FrameReassembler(), inbox, dedup, clock = { now })
        val original = frames(byteArrayOf(1, 2, 3, 4)).single()
            .copy(recipientNodeId = "audio-broadcast-node")
        var authenticatedRecipient: String? = null

        val result = processor.accept(
            original,
            "audio.adapter",
            acceptedRecipientNodeIds = setOf("audio-broadcast-node")
        ) { complete, canonicalFrame ->
            authenticatedRecipient = canonicalFrame.recipientNodeId
            assertEquals("node-peer-0001", complete.senderNodeId)
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), complete.payload)
            true
        }

        assertEquals(InboundResult.Persisted::class.java, result::class.java)
        assertEquals("audio-broadcast-node", original.recipientNodeId)
        assertEquals("node-local-0001", authenticatedRecipient)
        assertEquals(1, inbox.countPending())
    }

    @Test fun processorRejectsWrongRecipientAndReassemblerRejectsMalformedFrames() {
        val processor = UtInboundProcessor(
            "node-local-0001", FrameReassembler(),
            FileUtInboxStore(temporaryFolder.newFolder("inbox-invalid")),
            FileDeduplicationStore(temporaryFolder.newFolder("dedup-invalid"))
        , clock = { now })
        var wrongRecipient = false
        try { processor.accept(frames().first().copy(recipientNodeId = "other-node-0001"), "adapter.a") }
        catch (_: IllegalArgumentException) { wrongRecipient = true }
        assertTrue(wrongRecipient)

        val badVersion = frames().first().copy(protocolVersion = 2)
        var unsupported = false
        try { FrameReassembler().accept(badVersion, "adapter.a", now) }
        catch (_: IllegalArgumentException) { unsupported = true }
        assertTrue(unsupported)

        val badFrameId = frames().first().copy(frameId = "forged-frame-id")
        var rejectedId = false
        try { FrameReassembler().accept(badFrameId, "adapter.a", now) }
        catch (_: IllegalArgumentException) { rejectedId = true }
        assertTrue(rejectedId)
    }

    @Test fun reassemblerRejectsConflictingDuplicateAndExpiresAssemblies() {
        val parts = frames()
        val reassembler = FrameReassembler()
        reassembler.accept(parts.first(), "adapter.a", now)
        var conflict = false
        try { reassembler.accept(parts.first().copy(payload = byteArrayOf(99)), "adapter.a", now) }
        catch (_: IllegalArgumentException) { conflict = true }
        assertTrue(conflict)
        assertEquals(1, reassembler.pruneExpired(now + 60_001))
    }

    @Test fun deduplicationSurvivesRestartAndExpires() {
        val dir = temporaryFolder.newFolder("dedup")
        val id = TransferId("incoming-0001")
        FileDeduplicationStore(dir).record("node-peer-0001", id, now + 1000)
        assertTrue(FileDeduplicationStore(dir).contains("node-peer-0001", id, now))
        assertFalse(FileDeduplicationStore(dir).contains("node-peer-0001", id, now + 1001))
    }
}
