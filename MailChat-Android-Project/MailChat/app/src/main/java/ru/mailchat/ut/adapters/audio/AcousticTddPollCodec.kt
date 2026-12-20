package ru.mailchat.ut.adapters.audio

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** Small addressed control packet used by the acoustic master to grant one slave TX turn. */
internal object AcousticTddPollCodec {
    const val PACKET_TYPE = 4
    const val ACK_PACKET_TYPE = 5

    data class Poll(val senderNodeId: String, val recipientNodeId: String, val sequence: Long)

    fun encode(senderNodeId: String, recipientNodeId: String, sequence: Long): ByteArray {
        require(senderNodeId.isNotBlank() && recipientNodeId.isNotBlank())
        require(senderNodeId != recipientNodeId && sequence > 0)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use {
            it.writeUTF(senderNodeId)
            it.writeUTF(recipientNodeId)
            it.writeLong(sequence)
        }
        return AcousticTurnMarkerCodec.wrap(PACKET_TYPE, bytes.toByteArray())
    }

    fun encodeAck(senderNodeId: String, recipientNodeId: String, sequence: Long): ByteArray {
        val poll = encode(senderNodeId, recipientNodeId, sequence)
        val marker = AcousticTurnMarkerCodec.unwrap(poll)!!
        return AcousticTurnMarkerCodec.wrap(ACK_PACKET_TYPE, marker.payload)
    }

    fun decodeAckPayload(payload: ByteArray): Poll? = decodePayload(payload)

    fun decodePayload(payload: ByteArray): Poll? = runCatching {
        DataInputStream(ByteArrayInputStream(payload)).use {
            val sender = it.readUTF()
            val recipient = it.readUTF()
            val sequence = it.readLong()
            require(sender.isNotBlank() && recipient.isNotBlank() && sender != recipient)
            require(sequence > 0 && it.available() == 0)
            Poll(sender, recipient, sequence)
        }
    }.getOrNull()
}
