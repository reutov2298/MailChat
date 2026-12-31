package ru.mailchat.ut.adapters.audio

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class AcousticSessionKeyDerivationTest {
    @Test fun derivesDeterministicThirtyTwoByteSessionKey() {
        val secret = ByteArray(32) { (it + 1).toByte() }
        val transcript = "session-and-both-identities".toByteArray()
        val first = AcousticSessionKeyDerivation.derive(secret, transcript)
        val second = AcousticSessionKeyDerivation.derive(secret, transcript)
        assertArrayEquals(first, second)
        assertEquals(32, first.size)
        assertEquals(16, AcousticSessionKeyDerivation.fingerprint(first).length)
    }

    @Test fun keyAndProofAreBoundToTranscriptAndDirectionLabel() {
        val secret = ByteArray(32) { (it * 3).toByte() }
        val transcript = "canonical-transcript".toByteArray()
        val key = AcousticSessionKeyDerivation.derive(secret, transcript)
        val proof = AcousticSessionKeyDerivation.proof(key, "KEY_ACK", transcript)
        assertTrue(AcousticSessionKeyDerivation.verify(key, "KEY_ACK", transcript, proof))
        assertFalse(AcousticSessionKeyDerivation.verify(key, "KEY_CONFIRM", transcript, proof))
        assertFalse(AcousticSessionKeyDerivation.verify(key, "KEY_ACK", "other".toByteArray(), proof))
        val otherKey = AcousticSessionKeyDerivation.derive(ByteArray(32) { 7 }, transcript)
        assertFalse(AcousticSessionKeyDerivation.verify(otherKey, "KEY_ACK", transcript, proof))
    }

    @Test fun encryptsAndAuthenticatesChannelValidationPayloads() {
        val key = ByteArray(32) { (it + 3).toByte() }
        val transcript = "canonical-channel-transcript".toByteArray()
        val plaintext = "MC-UT-CHANNEL-PROBE-v2".toByteArray()
        val encrypted = AcousticSessionKeyDerivation.encrypt(key, "CHANNEL_PROBE", transcript, plaintext)
        assertArrayEquals(plaintext, AcousticSessionKeyDerivation.decrypt(
            key, "CHANNEL_PROBE", transcript, encrypted
        ))
        assertNull(AcousticSessionKeyDerivation.decrypt(key, "CHANNEL_ACK", transcript, encrypted))
        assertNull(AcousticSessionKeyDerivation.decrypt(key, "CHANNEL_PROBE", "other".toByteArray(), encrypted))
        val tampered = Base64.getDecoder().decode(encrypted).also {
            it[it.lastIndex] = (it.last().toInt() xor 1).toByte()
        }
        assertNull(AcousticSessionKeyDerivation.decrypt(
            key, "CHANNEL_PROBE", transcript, Base64.getEncoder().encodeToString(tampered)
        ))
    }

    @Test fun rejectsMalformedSecretsProofsAndOversizedTranscripts() {
        assertFalse(runCatching {
            AcousticSessionKeyDerivation.derive(ByteArray(31), byteArrayOf(1))
        }.isSuccess)
        assertFalse(runCatching {
            AcousticSessionKeyDerivation.derive(ByteArray(32), byteArrayOf(1))
        }.isSuccess)
        val key = ByteArray(32)
        assertFalse(AcousticSessionKeyDerivation.verify(key, "KEY_ACK", byteArrayOf(1), "bad"))
        assertFalse(runCatching {
            AcousticSessionKeyDerivation.derive(key, ByteArray(4_097))
        }.isSuccess)
    }
}
