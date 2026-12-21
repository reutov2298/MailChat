package ru.mailchat.ut.adapters.audio

/**
 * Unauthenticated diagnostic control frames for the two-phone acoustic channel survey.
 * The DMT PHY envelope still supplies its normal CRC32; no identity, signature or
 * encryption material is present in these messages.
 */
object AcousticChannelSurveyCodec {
    private val MAGIC = byteArrayOf(0x4D, 0x43, 0x53, 0x31) // MCS1
    const val TOKEN_LENGTH = 12

    /** Five overlapping 32-carrier windows cover 1.5–19.875 kHz at 187.5 Hz spacing. */
    val FIRST_BINS = listOf(16, 50, 84, 118, 150)

    enum class Type(val wire: Int) {
        READY(1), READY_ACK(2), START(3), START_ACK(4),
        PROBE(5), PROBE_ACK(6), SWITCH_DIRECTION(7), DONE(8), CANCEL(9), DONE_ACK(10);

        companion object {
            fun fromWire(value: Int): Type? = values().firstOrNull { it.wire == value }
        }
    }

    data class Message(
        val type: Type,
        val senderToken: String,
        val recipientToken: String,
        val windowIndex: Int = 0,
        val firstBin: Int = 16
    ) {
        init {
            require(senderToken.matches(Regex("[0-9a-f]{12}")))
            require(recipientToken.matches(Regex("[0-9a-f]{12}")))
            require(windowIndex in 0..255)
            require(firstBin in 1..255)
        }

        val testId: String
            get() = listOf(senderToken, recipientToken).sorted().joinToString("-")
    }

    fun encode(message: Message): ByteArray {
        val sender = message.senderToken.toByteArray(Charsets.US_ASCII)
        val recipient = message.recipientToken.toByteArray(Charsets.US_ASCII)
        return ByteArray(MAGIC.size + 1 + TOKEN_LENGTH * 2 + 1 + 2).also { out ->
            MAGIC.copyInto(out, 0)
            var offset = MAGIC.size
            out[offset++] = message.type.wire.toByte()
            sender.copyInto(out, offset); offset += TOKEN_LENGTH
            recipient.copyInto(out, offset); offset += TOKEN_LENGTH
            out[offset++] = message.windowIndex.toByte()
            out[offset++] = (message.firstBin ushr 8).toByte()
            out[offset] = message.firstBin.toByte()
        }
    }

    fun decode(payload: ByteArray): Message? {
        if (payload.size != MAGIC.size + 1 + TOKEN_LENGTH * 2 + 1 + 2) return null
        if (!MAGIC.indices.all { payload[it] == MAGIC[it] }) return null
        var offset = MAGIC.size
        val type = Type.fromWire(payload[offset++].toInt() and 0xFF) ?: return null
        val sender = payload.copyOfRange(offset, offset + TOKEN_LENGTH).toString(Charsets.US_ASCII)
        offset += TOKEN_LENGTH
        val recipient = payload.copyOfRange(offset, offset + TOKEN_LENGTH).toString(Charsets.US_ASCII)
        offset += TOKEN_LENGTH
        val window = payload[offset++].toInt() and 0xFF
        val firstBin = ((payload[offset++].toInt() and 0xFF) shl 8) or
            (payload[offset].toInt() and 0xFF)
        if (!sender.matches(Regex("[0-9a-f]{12}")) ||
            !recipient.matches(Regex("[0-9a-f]{12}")) ||
            firstBin !in FIRST_BINS
        ) return null
        return runCatching { Message(type, sender, recipient, window, firstBin) }.getOrNull()
    }
}
