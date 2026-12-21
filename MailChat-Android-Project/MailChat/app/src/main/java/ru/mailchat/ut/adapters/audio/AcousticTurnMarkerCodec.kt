package ru.mailchat.ut.adapters.audio

/**
 * UT turn framing inside each DMT modem packet.
 *
 * UTS1 identifies the start of a transport turn; UTR1 terminates it.
 * The markers are protected by the enclosing DMT frame's PHY CRC and do not
 * replace UT transfer authentication or the peer Roger receipt.
 */
object AcousticTurnMarkerCodec {
    data class Packet(val type: Int, val payload: ByteArray, val rogerBeepRequired: Boolean = false)

    private val start = byteArrayOf(0x55, 0x54, 0x53, 0x31) // UTS1
    private val end = byteArrayOf(0x55, 0x54, 0x52, 0x31)   // UTR1

    fun wrap(type: Int, payload: ByteArray, rogerBeepRequired: Boolean = false): ByteArray {
        require(type in 0..127)
        require(payload.isNotEmpty())
        return ByteArray(start.size + 1 + payload.size + end.size).also { result ->
            start.copyInto(result, 0)
            result[start.size] = (type or if (rogerBeepRequired) 0x80 else 0).toByte()
            payload.copyInto(result, start.size + 1)
            end.copyInto(result, start.size + 1 + payload.size)
        }
    }

    fun unwrap(packet: ByteArray): Packet? {
        if (packet.size <= start.size + 1 + end.size) return null
        if (!packet.copyOfRange(0, start.size).contentEquals(start)) return null
        val endOffset = packet.size - end.size
        if (!packet.copyOfRange(endOffset, packet.size).contentEquals(end)) return null
        return Packet(
            type = packet[start.size].toInt() and 0x7F,
            payload = packet.copyOfRange(start.size + 1, endOffset),
            rogerBeepRequired = (packet[start.size].toInt() and 0x80) != 0
        )
    }
}
