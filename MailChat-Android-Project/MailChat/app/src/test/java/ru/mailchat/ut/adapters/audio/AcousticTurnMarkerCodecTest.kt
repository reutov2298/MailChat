package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AcousticTurnMarkerCodecTest {
    @Test fun wrapsAndUnwrapsDataAndRogerPackets() {
        val payload = ByteArray(257) { (it * 31).toByte() }
        val wrapped = AcousticTurnMarkerCodec.wrap(3, payload)
        val decoded = AcousticTurnMarkerCodec.unwrap(wrapped)
        assertEquals(3, decoded?.type)
        assertArrayEquals(payload, decoded?.payload)

        val roger = AcousticTurnMarkerCodec.unwrap(
            AcousticTurnMarkerCodec.wrap(2, byteArrayOf(1, 2, 3))
        )
        assertEquals(2, roger?.type)
        assertArrayEquals(byteArrayOf(1, 2, 3), roger?.payload)
    }

    @Test fun carriesRogerBeepRequirementInTurnMarker() {
        val packet = AcousticTurnMarkerCodec.wrap(3, byteArrayOf(4, 5), rogerBeepRequired = true)
        val decoded = AcousticTurnMarkerCodec.unwrap(packet)
        assertEquals(3, decoded?.type)
        assertEquals(true, decoded?.rogerBeepRequired)
        assertArrayEquals(byteArrayOf(4, 5), decoded?.payload)
        val legacy = AcousticTurnMarkerCodec.unwrap(AcousticTurnMarkerCodec.wrap(3, byteArrayOf(4, 5)))
        assertEquals(false, legacy?.rogerBeepRequired)
    }

    @Test fun rejectsMissingOrCorruptedStartAndEndMarkers() {
        val wrapped = AcousticTurnMarkerCodec.wrap(3, byteArrayOf(7, 8, 9))
        assertNull(AcousticTurnMarkerCodec.unwrap(wrapped.copyOfRange(1, wrapped.size)))
        assertNull(AcousticTurnMarkerCodec.unwrap(wrapped.copyOf(wrapped.size - 1)))
        assertNull(AcousticTurnMarkerCodec.unwrap(wrapped.copyOf().also { it[it.lastIndex] = 0 }))
        assertNull(AcousticTurnMarkerCodec.unwrap(byteArrayOf(1, 2, 3, 4)))
    }
}
