package ru.mailchat.ut.adapters

import org.junit.Assert.*
import org.junit.Test
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.UtFrame

class UtFrameWireCodecTest {
    private fun frame() = UtFrame(
        protocolVersion = 1,
        transferId = TransferId("wire-codec-001"),
        frameId = "wire-codec-001-0000",
        senderNodeId = "ed25519:" + "a".repeat(64),
        recipientNodeId = "ed25519:" + "b".repeat(64),
        createdAtMs = 1_800_000_000_000L,
        expiresAtMs = 1_800_000_060_000L,
        chunkIndex = 0,
        chunkCount = 1,
        payload = byteArrayOf(0, 1, -1, 42, 0, -128)
    )

    @Test fun preservesAllFrameMetadataAndOpaqueBinaryPayload() {
        val original = frame()
        val restored = UtFrameWireCodec.decode(UtFrameWireCodec.encode(original))
        assertEquals(original.protocolVersion, restored.protocolVersion)
        assertEquals(original.transferId, restored.transferId)
        assertEquals(original.frameId, restored.frameId)
        assertEquals(original.senderNodeId, restored.senderNodeId)
        assertEquals(original.recipientNodeId, restored.recipientNodeId)
        assertEquals(original.createdAtMs, restored.createdAtMs)
        assertEquals(original.expiresAtMs, restored.expiresAtMs)
        assertEquals(original.chunkIndex, restored.chunkIndex)
        assertEquals(original.chunkCount, restored.chunkCount)
        assertArrayEquals(original.payload, restored.payload)
    }

    @Test fun rejectsUnsupportedVersionAndOversizedEnvelope() {
        val valid = String(UtFrameWireCodec.encode(frame()), Charsets.UTF_8)
        assertThrows(IllegalArgumentException::class.java) {
            UtFrameWireCodec.decode(valid.replace("\"version\":1", "\"version\":2").toByteArray())
        }
        assertThrows(IllegalArgumentException::class.java) {
            UtFrameWireCodec.decode(ByteArray(12 * 1024 * 1024 + 1))
        }
    }
}
