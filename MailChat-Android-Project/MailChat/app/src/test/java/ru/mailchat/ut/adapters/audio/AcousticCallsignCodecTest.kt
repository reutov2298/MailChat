package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class AcousticCallsignCodecTest {
    private val x509Prefix = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    )

    private fun key(seed: Int): String =
        Base64.getEncoder().encodeToString(x509Prefix + ByteArray(32) { (it + seed).toByte() })

    @Test fun encodesCompleteEd25519PublicKeyAndStableNodeId() {
        val publicKey = key(1)
        val decoded = AcousticCallsignCodec.decode(AcousticCallsignCodec.encode(publicKey))
        assertEquals(publicKey, decoded?.publicKey)
        val expected = MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(publicKey))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        assertEquals("ed25519:$expected", decoded?.nodeId)
        assertEquals(49, AcousticCallsignCodec.encode(publicKey).size)
    }

    @Test fun rejectsWrongMagicVersionLengthAndKeyEncoding() {
        val valid = AcousticCallsignCodec.encode(key(2))
        assertNull(AcousticCallsignCodec.decode(valid.copyOf(valid.size - 1)))
        assertNull(AcousticCallsignCodec.decode(valid.copyOf().also { it[0] = 0 }))
        assertNull(AcousticCallsignCodec.decode(valid.copyOf().also { it[4] = 2 }))
        assertNull(AcousticCallsignCodec.decode(valid.copyOf().also { it[5] = 0 }))
    }

    @Test fun refusesNonEd25519X509Encoding() {
        val malformed = Base64.getEncoder().encodeToString(ByteArray(44))
        assertFalse(runCatching { AcousticCallsignCodec.encode(malformed) }.isSuccess)
    }

    @Test fun nodeIdMatchesExistingSha256IdentityConvention() {
        val publicKey = key(9)
        val encoded = Base64.getDecoder().decode(publicKey)
        val expected = MessageDigest.getInstance("SHA-256").digest(encoded)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        assertTrue(AcousticCallsignCodec.nodeId(publicKey).endsWith(expected))
    }
    @Test fun fullPublicKeyCallsignFitsOneSecondDmtBurstAndRoundTrips() {
        val publicKey = key(11)
        val marked = AcousticTurnMarkerCodec.wrap(6, AcousticCallsignCodec.encode(publicKey))
        val waveform = DmtOfdmCodec.modulate(marked)
        val durationMs = waveform.size * 1_000L / DmtOfdmCodec.SAMPLE_RATE
        assertTrue("Callsign DMT burst must fit the one-second target: ${durationMs}ms", durationMs < 1_000L)
        val decoded = DmtOfdmCodec.demodulate(waveform)
        val packet = decoded?.let(AcousticTurnMarkerCodec::unwrap)
        assertEquals(6, packet?.type)
        assertEquals(publicKey, packet?.payload?.let(AcousticCallsignCodec::decode)?.publicKey)
    }

}
