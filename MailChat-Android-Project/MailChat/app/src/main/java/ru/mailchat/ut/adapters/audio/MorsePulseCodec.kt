package ru.mailchat.ut.adapters.audio

import java.nio.ByteBuffer
import java.util.zip.CRC32

/**
 * Binary pulse framing for the first Morse modem.
 *
 * A zero bit is a short tone (dot), a one bit is a long tone (dash).
 * Every pulse is separated by one dot-length silence. This preserves the
 * one-carrier Morse timing model while allowing UT to carry opaque bytes.
 */
object MorsePulseCodec {
    private val sync = byteArrayOf(0xA5.toByte(), 0x5A, 0xC3.toByte(), 0x3C)
    private const val MAX_PAYLOAD_BYTES = 64 * 1024

    fun encode(payload: ByteArray): BooleanArray {
        require(payload.size <= MAX_PAYLOAD_BYTES) { "Morse packet exceeds the codec limit" }
        val body = ByteBuffer.allocate(2 + payload.size)
            .putShort(payload.size.toShort())
            .put(payload)
            .array()
        val crc = CRC32().apply { update(body) }.value
        val packet = ByteBuffer.allocate(sync.size + body.size + 4)
            .put(sync)
            .put(body)
            .putInt(crc.toInt())
            .array()
        return BooleanArray(packet.size * 8) { bitIndex ->
            val byte = packet[bitIndex / 8].toInt() and 0xFF
            ((byte ushr (7 - (bitIndex % 8))) and 1) == 1
        }
    }

    fun decode(pulses: List<Boolean>): ByteArray? {
        if (pulses.size < (sync.size + 2 + 4) * 8) return null
        val syncBits = BooleanArray(sync.size * 8) { index ->
            val value = sync[index / 8].toInt() and 0xFF
            ((value ushr (7 - (index % 8))) and 1) == 1
        }
        val lastStart = pulses.size - syncBits.size - 48
        for (start in 0..lastStart.coerceAtLeast(-1)) {
            var matches = true
            for (index in syncBits.indices) {
                if (pulses[start + index] != syncBits[index]) {
                    matches = false
                    break
                }
            }
            if (!matches) continue

            val length = readUnsignedShort(pulses, start + syncBits.size) ?: continue
            if (length > MAX_PAYLOAD_BYTES) continue
            val bodyStart = start + syncBits.size
            val bodyBitCount = (2 + length) * 8
            val crcStart = bodyStart + bodyBitCount
            if (crcStart + 32 > pulses.size) continue

            val body = readBytes(pulses, bodyStart, 2 + length) ?: continue
            val receivedCrc = readInt(pulses, crcStart) ?: continue
            val expectedCrc = CRC32().apply { update(body) }.value.toInt()
            if (receivedCrc != expectedCrc) continue
            return body.copyOfRange(2, body.size)
        }
        return null
    }

    private fun readUnsignedShort(bits: List<Boolean>, offset: Int): Int? {
        val bytes = readBytes(bits, offset, 2) ?: return null
        return ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
    }

    private fun readInt(bits: List<Boolean>, offset: Int): Int? {
        val bytes = readBytes(bits, offset, 4) ?: return null
        return ByteBuffer.wrap(bytes).int
    }

    private fun readBytes(bits: List<Boolean>, offset: Int, count: Int): ByteArray? {
        if (offset < 0 || count < 0 || offset + count * 8 > bits.size) return null
        return ByteArray(count) { byteIndex ->
            var value = 0
            repeat(8) { bitIndex ->
                if (bits[offset + byteIndex * 8 + bitIndex]) value = value or (1 shl (7 - bitIndex))
            }
            value.toByte()
        }
    }
}
