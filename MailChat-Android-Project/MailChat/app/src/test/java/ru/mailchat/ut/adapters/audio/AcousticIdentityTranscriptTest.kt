package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class AcousticIdentityTranscriptTest {
    private fun key(seed: Int): String = Base64.getEncoder().encodeToString(ByteArray(44) { (it + seed).toByte() })

    private fun transcript() = AcousticIdentityTranscript.Transcript(
        sessionId = "11111111-2222-3333-4444-555555555555",
        initiator = AcousticIdentityTranscript.Identity("alice@example.com", key(1), key(2)),
        responder = AcousticIdentityTranscript.Identity("bob@example.com", key(3), key(4)),
        initiatorNonce = "initiator-random-nonce",
        responderNonce = "responder-random-nonce"
    )

    @Test fun identicalTranscriptProducesSameSixDigitCode() {
        val first = AcousticIdentityTranscript.verificationCode(transcript())
        val second = AcousticIdentityTranscript.verificationCode(transcript())
        assertEquals(6, first.length)
        assertTrue(first.all(Char::isDigit))
        assertEquals(first, second)
    }

    @Test fun anyIdentityOrNonceChangeChangesTranscriptCode() {
        val original = transcript()
        val changedKey = original.copy(
            responder = original.responder.copy(ed25519PublicKey = key(9))
        )
        val changedNonce = original.copy(responderNonce = "different-nonce")
        assertNotEquals(
            AcousticIdentityTranscript.verificationCode(original),
            AcousticIdentityTranscript.verificationCode(changedKey)
        )
        assertNotEquals(
            AcousticIdentityTranscript.verificationCode(original),
            AcousticIdentityTranscript.verificationCode(changedNonce)
        )
    }

    @Test fun emailNormalizationIsStable() {
        assertEquals("alice@example.com", AcousticIdentityTranscript.normalizeEmail(" Alice@Example.COM "))
    }

    @Test fun rejectsMalformedEmail() {
        val rejected = runCatching { AcousticIdentityTranscript.normalizeEmail("not-an-email") }.isFailure
        assertTrue(rejected)
    }
}
