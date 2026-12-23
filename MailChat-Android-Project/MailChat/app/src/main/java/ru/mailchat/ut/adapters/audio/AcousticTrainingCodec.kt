package ru.mailchat.ut.adapters.audio

import kotlin.math.roundToInt

/**
 * Session-bound early channel-training control frames.
 *
 * Sequence 1 is the initiator -> responder probe; sequence 2 is the
 * responder -> initiator probe. Reports carry the receiver's measured
 * direction, never an inferred reverse-channel value.
 */
internal object AcousticTrainingCodec {
    enum class Type(val wire: Int) {
        PROBE(1), REPORT(2), ACK(3);

        companion object {
            fun fromWire(value: Int): Type? = entries.firstOrNull { it.wire == value }
        }
    }

    data class Metrics(
        val activeSubcarriers: Int,
        val totalSubcarriers: Int,
        val snrDb: Double,
        val medianGain: Double,
        val subcarrierGains: List<Double>
    )

    data class Message(
        val type: Type,
        val sequence: Int,
        val senderNodeId: String,
        val recipientNodeId: String,
        val sessionId: String,
        val metrics: Metrics? = null
    )

    private const val MAGIC = 0x4D435452 // MCTR
    private const val VERSION = 1
    private const val NODE_BYTES = 32
    private const val SESSION_BYTES = 16
    private const val HEADER_BYTES = 87
    private const val SUBCARRIER_COUNT = 32
    private const val REPORT_METRICS_BYTES = 8 + SUBCARRIER_COUNT * 2
    private const val REPORT_BYTES = HEADER_BYTES + REPORT_METRICS_BYTES
    private const val MAX_GAIN = 100.0
    private const val MAX_SUBCARRIER_GAIN = 65_535.0 / 4_096.0

    fun encode(message: Message): ByteArray {
        require(message.sequence in 1..2) { "Training sequence must be 1 or 2" }
        val sender = nodeBytes(message.senderNodeId)
        val recipient = nodeBytes(message.recipientNodeId)
        val session = sessionBytes(message.sessionId)
        require(message.senderNodeId != message.recipientNodeId) { "Training frame cannot target self" }
        require((message.type == Type.REPORT) == (message.metrics != null)) {
            "Only REPORT frames carry channel metrics"
        }
        val metrics = message.metrics?.let { source ->
            require(source.totalSubcarriers == SUBCARRIER_COUNT)
            require(source.activeSubcarriers in 0..source.totalSubcarriers)
            require(source.snrDb.isFinite() && source.snrDb in -300.0..300.0)
            require(source.medianGain.isFinite() && source.medianGain in 0.0..MAX_GAIN)
            require(source.subcarrierGains.size == SUBCARRIER_COUNT)
            require(source.subcarrierGains.all { it.isFinite() && it in 0.0..MAX_SUBCARRIER_GAIN })
            quantize(source)
        }
        val output = ByteArray(if (message.type == Type.REPORT) REPORT_BYTES else HEADER_BYTES)
        output[0] = (MAGIC ushr 24).toByte()
        output[1] = (MAGIC ushr 16).toByte()
        output[2] = (MAGIC ushr 8).toByte()
        output[3] = MAGIC.toByte()
        output[4] = VERSION.toByte()
        output[5] = message.type.wire.toByte()
        output[6] = message.sequence.toByte()
        sender.copyInto(output, 7)
        recipient.copyInto(output, 7 + NODE_BYTES)
        session.copyInto(output, 7 + NODE_BYTES * 2)
        metrics?.let { metrics ->
            output[HEADER_BYTES] = metrics.activeSubcarriers.toByte()
            output[HEADER_BYTES + 1] = metrics.totalSubcarriers.toByte()
            val snr = (metrics.snrDb * 10.0).roundToInt()
            output[HEADER_BYTES + 2] = (snr ushr 8).toByte()
            output[HEADER_BYTES + 3] = snr.toByte()
            val gain = (metrics.medianGain * 1_000_000.0).roundToInt()
            output[HEADER_BYTES + 4] = (gain ushr 24).toByte()
            output[HEADER_BYTES + 5] = (gain ushr 16).toByte()
            output[HEADER_BYTES + 6] = (gain ushr 8).toByte()
            output[HEADER_BYTES + 7] = gain.toByte()
            metrics.subcarrierGains.forEachIndexed { index, value ->
                val quantized = (value * 4_096.0).roundToInt().coerceIn(0, 65_535)
                val offset = HEADER_BYTES + 8 + index * 2
                output[offset] = (quantized ushr 8).toByte()
                output[offset + 1] = quantized.toByte()
            }
        }
        return output
    }

    fun decode(bytes: ByteArray): Message? {
        if (bytes.size != HEADER_BYTES && bytes.size != REPORT_BYTES) return null
        val magic = ((bytes[0].toInt() and 0xff) shl 24) or
            ((bytes[1].toInt() and 0xff) shl 16) or
            ((bytes[2].toInt() and 0xff) shl 8) or (bytes[3].toInt() and 0xff)
        if (magic != MAGIC || (bytes[4].toInt() and 0xff) != VERSION) return null
        val type = Type.fromWire(bytes[5].toInt() and 0xff) ?: return null
        val sequence = bytes[6].toInt() and 0xff
        if (sequence !in 1..2) return null
        if ((type == Type.REPORT) != (bytes.size == REPORT_BYTES)) return null
        val sender = nodeId(bytes.copyOfRange(7, 7 + NODE_BYTES))
        val recipient = nodeId(bytes.copyOfRange(7 + NODE_BYTES, 7 + NODE_BYTES * 2))
        if (sender == recipient) return null
        val sessionBytes = bytes.copyOfRange(7 + NODE_BYTES * 2, HEADER_BYTES)
        if (sessionBytes.all { it == 0.toByte() }) return null
        val session = sessionBytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val metrics = if (type == Type.REPORT) {
            val active = bytes[HEADER_BYTES].toInt() and 0xff
            val total = bytes[HEADER_BYTES + 1].toInt() and 0xff
            val snrRaw = ((bytes[HEADER_BYTES + 2].toInt() and 0xff) shl 8) or
                (bytes[HEADER_BYTES + 3].toInt() and 0xff)
            val snr = if (snrRaw and 0x8000 != 0) snrRaw - 0x1_0000 else snrRaw
            val gainRaw = ((bytes[HEADER_BYTES + 4].toLong() and 0xff) shl 24) or
                ((bytes[HEADER_BYTES + 5].toLong() and 0xff) shl 16) or
                ((bytes[HEADER_BYTES + 6].toLong() and 0xff) shl 8) or
                (bytes[HEADER_BYTES + 7].toLong() and 0xff)
            if (total != SUBCARRIER_COUNT || active > total ||
                snr !in -3_000..3_000 || gainRaw > 100_000_000L
            ) return null
            val subcarrierGains = List(SUBCARRIER_COUNT) { index ->
                val offset = HEADER_BYTES + 8 + index * 2
                val raw = ((bytes[offset].toInt() and 0xff) shl 8) or
                    (bytes[offset + 1].toInt() and 0xff)
                raw / 4_096.0
            }
            val medianGain = gainRaw / 1_000_000.0
            val measuredMedian = subcarrierGains.sorted()[SUBCARRIER_COUNT / 2]
            if (kotlin.math.abs(measuredMedian - medianGain) > 0.0000011) return null
            val measuredActive = subcarrierGains.count {
                it > 1e-7 && it >= medianGain * 0.15
            }
            if (measuredActive != active) return null
            Metrics(active, total, snr / 10.0, medianGain, subcarrierGains)
        } else null
        return Message(type, sequence, sender, recipient, session, metrics)
    }

    /** Wire-safe finite SNR: noiseless links saturate at the protocol's +300 dB ceiling. */
    fun boundedSnrDb(value: Double): Double = when {
        value.isNaN() -> 0.0
        value == Double.POSITIVE_INFINITY -> 300.0
        value == Double.NEGATIVE_INFINITY -> -300.0
        else -> value.coerceIn(-300.0, 300.0)
    }

    /** Quantize local measurements before state storage so both peers select an identical profile. */
    fun quantize(metrics: Metrics): Metrics {
        val gains = metrics.subcarrierGains.map {
            (it * 4_096.0).roundToInt().coerceIn(0, 65_535) / 4_096.0
        }
        val median = (gains.sorted()[gains.size / 2] * 1_000_000.0).roundToInt() / 1_000_000.0
        val active = gains.count { it > 1e-7 && it >= median * 0.15 }
        return metrics.copy(
            activeSubcarriers = active,
            snrDb = (metrics.snrDb * 10.0).roundToInt() / 10.0,
            medianGain = median,
            subcarrierGains = gains
        )
    }

    private fun nodeBytes(value: String): ByteArray {
        require(value.matches(Regex("ed25519:[0-9a-f]{64}"))) { "Invalid Ed25519 Node ID" }
        return value.removePrefix("ed25519:").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }

    private fun nodeId(bytes: ByteArray): String =
        "ed25519:" + bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun sessionBytes(value: String): ByteArray {
        require(value.matches(Regex("[0-9a-f]{32}")) && value.any { it != '0' }) {
            "Session ID must be a non-zero 128-bit lowercase hex value"
        }
        return value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
