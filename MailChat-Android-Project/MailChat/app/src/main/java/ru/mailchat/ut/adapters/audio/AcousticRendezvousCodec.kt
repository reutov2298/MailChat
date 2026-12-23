package ru.mailchat.ut.adapters.audio

import java.security.SecureRandom

/**
 * Bounded, address-specific rendezvous control envelope.
 *
 * The session ID is a fresh 128-bit initiator nonce. It is echoed unchanged
 * by ACCEPT, CONFIRM and CONFIRM_ACK, making duplicate/lost control frames
 * idempotently identifiable. This envelope is not authenticated; identity proof follows
 * channel training.
 */
internal object AcousticRendezvousCodec {
    enum class Type(val wire: Int) {
        CONNECT_REQUEST(1),
        CONNECT_ACCEPT(2),
        CONNECT_CONFIRM(3),
        CONNECT_CONFIRM_ACK(4);

        companion object {
            fun fromWire(value: Int): Type? = entries.firstOrNull { it.wire == value }
        }
    }

    data class Message(
        val type: Type,
        val senderNodeId: String,
        val recipientNodeId: String,
        val sessionId: String
    )

    private const val MAGIC = 0x4D435256 // MCRV
    private const val VERSION = 1
    private const val NODE_BYTES = 32
    private const val SESSION_BYTES = 16
    private const val HEADER_BYTES = 6
    const val ENCODED_BYTES = HEADER_BYTES + NODE_BYTES + NODE_BYTES + SESSION_BYTES
    private val random = SecureRandom()

    fun newSessionId(): String = ByteArray(SESSION_BYTES).also(random::nextBytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun encode(message: Message): ByteArray {
        val sender = nodeBytes(message.senderNodeId)
        val recipient = nodeBytes(message.recipientNodeId)
        val session = sessionBytes(message.sessionId)
        require(message.senderNodeId != message.recipientNodeId) { "Rendezvous cannot target self" }
        return ByteArray(ENCODED_BYTES).also { out ->
            out[0] = (MAGIC ushr 24).toByte()
            out[1] = (MAGIC ushr 16).toByte()
            out[2] = (MAGIC ushr 8).toByte()
            out[3] = MAGIC.toByte()
            out[4] = VERSION.toByte()
            out[5] = message.type.wire.toByte()
            sender.copyInto(out, HEADER_BYTES)
            recipient.copyInto(out, HEADER_BYTES + NODE_BYTES)
            session.copyInto(out, HEADER_BYTES + NODE_BYTES * 2)
        }
    }

    fun decode(bytes: ByteArray): Message? {
        if (bytes.size != ENCODED_BYTES) return null
        val magic = ((bytes[0].toInt() and 0xff) shl 24) or
            ((bytes[1].toInt() and 0xff) shl 16) or
            ((bytes[2].toInt() and 0xff) shl 8) or (bytes[3].toInt() and 0xff)
        if (magic != MAGIC || (bytes[4].toInt() and 0xff) != VERSION) return null
        val type = Type.fromWire(bytes[5].toInt() and 0xff) ?: return null
        val sender = nodeId(bytes.copyOfRange(HEADER_BYTES, HEADER_BYTES + NODE_BYTES))
        val recipient = nodeId(bytes.copyOfRange(HEADER_BYTES + NODE_BYTES, HEADER_BYTES + NODE_BYTES * 2))
        if (sender == recipient) return null
        val session = bytes.copyOfRange(HEADER_BYTES + NODE_BYTES * 2, bytes.size)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        if (session.all { it == '0' }) return null
        return Message(type, sender, recipient, session)
    }

    private fun nodeBytes(value: String): ByteArray {
        require(value.matches(Regex("ed25519:[0-9a-f]{64}"))) { "Invalid Ed25519 Node ID" }
        return value.removePrefix("ed25519:").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }

    private fun nodeId(bytes: ByteArray): String =
        "ed25519:" + bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun sessionBytes(value: String): ByteArray {
        require(value.matches(Regex("[0-9a-f]{32}"))) { "Session ID must be 128-bit lowercase hex" }
        return value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
