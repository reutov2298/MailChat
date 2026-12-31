package ru.mailchat.ut.adapters.audio

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticated, addressed TDD turn-control frames.
 *
 * POLL and ACK are bound to the current acoustic session and authenticated with
 * the session key established by the v2 identity exchange. The payload is fixed
 * size, so unauthenticated audio cannot forge a turn grant or replay one across
 * sessions.
 */
internal object AcousticTddPollCodec {
    const val PACKET_TYPE = 4
    const val ACK_PACKET_TYPE = 5

    data class Poll(
        val senderNodeId: String,
        val recipientNodeId: String,
        val sequence: Long,
        val sessionId: String = ""
    )

    private const val MAGIC = 0x4D435444 // MCTD
    private const val VERSION = 2
    private const val POLL_KIND = 1
    private const val ACK_KIND = 2
    private const val NODE_BYTES = 32
    private const val SESSION_BYTES = 16
    private const val TAG_BYTES = 16
    private const val AUTH_BYTES = 4 + 1 + 1 + NODE_BYTES + NODE_BYTES + SESSION_BYTES + 8
    private const val PAYLOAD_BYTES = AUTH_BYTES + TAG_BYTES

    fun encode(
        senderNodeId: String,
        recipientNodeId: String,
        sessionId: String,
        sequence: Long,
        sessionKey: ByteArray
    ): ByteArray = AcousticTurnMarkerCodec.wrap(
        PACKET_TYPE,
        encodePayload(POLL_KIND, senderNodeId, recipientNodeId, sessionId, sequence, sessionKey)
    )

    fun encodeAck(
        senderNodeId: String,
        recipientNodeId: String,
        sessionId: String,
        sequence: Long,
        sessionKey: ByteArray
    ): ByteArray = AcousticTurnMarkerCodec.wrap(
        ACK_PACKET_TYPE,
        encodePayload(ACK_KIND, senderNodeId, recipientNodeId, sessionId, sequence, sessionKey)
    )

    fun decodePayload(payload: ByteArray, expectedSessionId: String, sessionKey: ByteArray): Poll? =
        decode(POLL_KIND, payload, expectedSessionId, sessionKey)

    fun decodeAckPayload(payload: ByteArray, expectedSessionId: String, sessionKey: ByteArray): Poll? =
        decode(ACK_KIND, payload, expectedSessionId, sessionKey)

    private fun encodePayload(
        kind: Int,
        senderNodeId: String,
        recipientNodeId: String,
        sessionId: String,
        sequence: Long,
        sessionKey: ByteArray
    ): ByteArray {
        require(senderNodeId != recipientNodeId) { "TDD frame cannot target self" }
        require(sequence > 0) { "TDD sequence must be positive" }
        require(sessionKey.size == 32) { "TDD session key must be 256-bit" }
        val sender = nodeBytes(senderNodeId)
        val recipient = nodeBytes(recipientNodeId)
        val session = sessionBytes(sessionId)
        val authenticated = ByteArrayOutputStream(AUTH_BYTES).also { bytes ->
            DataOutputStream(bytes).use { out ->
                out.writeInt(MAGIC)
                out.writeByte(VERSION)
                out.writeByte(kind)
                out.write(sender)
                out.write(recipient)
                out.write(session)
                out.writeLong(sequence)
            }
        }.toByteArray()
        require(authenticated.size == AUTH_BYTES)
        val tag = hmac(sessionKey, authenticated).copyOf(TAG_BYTES)
        return authenticated + tag
    }

    private fun decode(
        expectedKind: Int,
        payload: ByteArray,
        expectedSessionId: String,
        sessionKey: ByteArray
    ): Poll? = runCatching {
        require(payload.size == PAYLOAD_BYTES)
        require(sessionKey.size == 32)
        sessionBytes(expectedSessionId)
        val authenticated = payload.copyOfRange(0, AUTH_BYTES)
        val suppliedTag = payload.copyOfRange(AUTH_BYTES, PAYLOAD_BYTES)
        val expectedTag = hmac(sessionKey, authenticated).copyOf(TAG_BYTES)
        require(MessageDigest.isEqual(suppliedTag, expectedTag))

        DataInputStream(ByteArrayInputStream(authenticated)).use { input ->
            require(input.readInt() == MAGIC)
            require(input.readUnsignedByte() == VERSION)
            require(input.readUnsignedByte() == expectedKind)
            val sender = nodeId(ByteArray(NODE_BYTES).also(input::readFully))
            val recipient = nodeId(ByteArray(NODE_BYTES).also(input::readFully))
            val sessionId = hex(ByteArray(SESSION_BYTES).also(input::readFully))
            val sequence = input.readLong()
            require(input.available() == 0)
            require(sender != recipient)
            require(sequence > 0)
            require(sessionId == expectedSessionId)
            Poll(sender, recipient, sequence, sessionId)
        }
    }.getOrNull()

    private fun hmac(key: ByteArray, bytes: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(bytes)
        }

    private fun nodeBytes(value: String): ByteArray {
        require(value.matches(Regex("ed25519:[0-9a-f]{64}"))) { "Invalid Ed25519 Node ID" }
        return bytes(value.removePrefix("ed25519:"))
    }

    private fun nodeId(value: ByteArray): String = "ed25519:" + hex(value)

    private fun sessionBytes(value: String): ByteArray {
        require(value.matches(Regex("[0-9a-f]{32}"))) { "Invalid acoustic session ID" }
        return bytes(value)
    }

    private fun bytes(value: String): ByteArray =
        value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun hex(value: ByteArray): String =
        value.joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
