package ru.mailchat.ut.adapters.audio

import org.junit.Assert.*
import org.junit.Test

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

    @Test fun rejectsMalformedSecretsProofsAndOversizedTranscripts() {
        assertFalse(runCatching {
            AcousticSessionKeyDerivation.derive(ByteArray(31), byteArrayOf(1))
        }.isSuccess)
        val key = ByteArray(32)
        assertFalse(AcousticSessionKeyDerivation.verify(key, "KEY_ACK", byteArrayOf(1), "bad"))
        assertFalse(runCatching {
            AcousticSessionKeyDerivation.derive(key, ByteArray(4_097))
        }.isSuccess)
    }
}
