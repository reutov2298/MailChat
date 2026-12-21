package ru.mailchat.ut.adapters.audio

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class AcousticIdentityExchangeCodecTest {
    private val edPrefix = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    )
    private val xPrefix = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x03, 0x21, 0x00
    )
    private fun key(prefix: ByteArray, seed: Int) =
        Base64.getEncoder().encodeToString(prefix + ByteArray(32) { (it + seed).toByte() })
    private val edA = key(edPrefix, 1)
    private val edB = key(edPrefix, 2)
    private val xA = key(xPrefix, 3)
    private val xB = key(xPrefix, 4)
    private val a = AcousticCallsignCodec.nodeId(edA)
    private val b = AcousticCallsignCodec.nodeId(edB)
    private val session = "12".repeat(16)
    private val nonceA = "34".repeat(16)
    private val nonceB = "56".repeat(16)
    private val signature = Base64.getEncoder().encodeToString(ByteArray(64) { 7 })
    private val proof = Base64.getEncoder().encodeToString(ByteArray(32) { 9 })
    private val encryptedProof = Base64.getEncoder().encodeToString(ByteArray(48) { 11 })

    private fun message(type: AcousticIdentityExchangeCodec.Type) = when (type) {
        AcousticIdentityExchangeCodec.Type.KEY_OFFER -> AcousticIdentityExchangeCodec.Message(
            type, session, a, b, "a@example.com", edA, xA, nonceA, signature = signature
        )
        AcousticIdentityExchangeCodec.Type.KEY_ACK -> AcousticIdentityExchangeCodec.Message(
            type, session, b, a, "b@example.com", edB, xB, nonceB, nonceA, proof, signature
        )
        AcousticIdentityExchangeCodec.Type.KEY_CONFIRM -> AcousticIdentityExchangeCodec.Message(
            type, session, a, b, senderNonce = nonceA, peerNonce = nonceB, proof = proof, signature = signature
        )
        else -> AcousticIdentityExchangeCodec.Message(
            type, session, if (type.wire % 2 == 0) b else a,
            if (type.wire % 2 == 0) a else b,
            proof = if (type == AcousticIdentityExchangeCodec.Type.KEY_CONFIRM_ACK) proof else encryptedProof,
            signature = signature
        )
    }

    @Test fun allIdentityAndChannelControlTypesRoundTrip() {
        for (type in AcousticIdentityExchangeCodec.Type.entries) {
            val original = message(type)
            val encoded = AcousticIdentityExchangeCodec.encode(original)
            assertTrue(encoded.size <= AcousticIdentityExchangeCodec.MAX_ENCODED_BYTES)
            assertEquals(original, AcousticIdentityExchangeCodec.decode(encoded))
        }
    }

    @Test fun canonicalBytesBindTypeAddressSessionAndProof() {
        val original = message(AcousticIdentityExchangeCodec.Type.CHANNEL_PROBE)
        val changed = original.copy(proof = Base64.getEncoder().encodeToString(ByteArray(48) { 8 }))
        assertFalse(AcousticIdentityExchangeCodec.canonicalBytes(original)
            .contentEquals(AcousticIdentityExchangeCodec.canonicalBytes(changed)))
        assertFalse(AcousticIdentityExchangeCodec.canonicalBytes(original)
            .contentEquals(AcousticIdentityExchangeCodec.canonicalBytes(original.copy(recipientNodeId = "ed25519:" + "aa".repeat(32)))))
    }

    @Test fun rejectsBadMagicVersionTypeLengthAndKeyBinding() {
        val valid = AcousticIdentityExchangeCodec.encode(message(AcousticIdentityExchangeCodec.Type.KEY_OFFER))
        assertNull(AcousticIdentityExchangeCodec.decode(valid.copyOf(valid.size - 1)))
        assertNull(AcousticIdentityExchangeCodec.decode(valid.copyOf().also { it[0] = 0 }))
        assertNull(AcousticIdentityExchangeCodec.decode(valid.copyOf().also { it[4] = 2 }))
        assertNull(AcousticIdentityExchangeCodec.decode(valid.copyOf().also { it[5] = 99 }))
        val badKey = message(AcousticIdentityExchangeCodec.Type.KEY_OFFER).copy(ed25519PublicKey = edB)
        assertFalse(runCatching { AcousticIdentityExchangeCodec.encode(badKey) }.isSuccess)
    }

    @Test fun rejectsMissingOrMalformedProofAndNonce() {
        val ack = message(AcousticIdentityExchangeCodec.Type.KEY_ACK)
        assertFalse(runCatching { AcousticIdentityExchangeCodec.encode(ack.copy(proof = "")) }.isSuccess)
        val confirm = message(AcousticIdentityExchangeCodec.Type.KEY_CONFIRM)
        assertFalse(runCatching { AcousticIdentityExchangeCodec.encode(confirm.copy(peerNonce = "bad")) }.isSuccess)
        val control = message(AcousticIdentityExchangeCodec.Type.CHANNEL_ACK)
        assertFalse(runCatching { AcousticIdentityExchangeCodec.encode(control.copy(proof = "bad")) }.isSuccess)
        for (type in listOf(
                AcousticIdentityExchangeCodec.Type.RETRAIN_REQUEST,
                AcousticIdentityExchangeCodec.Type.RETRAIN_ACCEPT,
                AcousticIdentityExchangeCodec.Type.CHANNEL_READY,
                AcousticIdentityExchangeCodec.Type.CHANNEL_READY_ACK
            )
        ) {
            val retrain = message(type)
            assertEquals(retrain, AcousticIdentityExchangeCodec.decode(AcousticIdentityExchangeCodec.encode(retrain)))
            assertFalse(runCatching { AcousticIdentityExchangeCodec.encode(retrain.copy(proof = "")) }.isSuccess)
        }
    }
}
