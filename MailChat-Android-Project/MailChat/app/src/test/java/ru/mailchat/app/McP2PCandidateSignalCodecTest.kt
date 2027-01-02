package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class McP2PCandidateSignalCodecTest {
    private val senderKeys = McCrypto.generate()
    private val candidates = McP2PDiagnostics.Candidates(
        ipv4 = "198.51.100.10",
        ipv6 = "",
        tcp4 = 0,
        udp4 = 42000,
        tcp6 = 0,
        udp6 = 0,
        hostIpv4 = "192.168.1.20",
        hostUdp4 = 42001
    )
    private val sessionId = UUID.randomUUID().toString()

    private fun encoded(now: Long = 1_800_000_000_000L) =
        McP2PCandidateSignalCodec.encode(
            sessionId, "a@example.com", "b@example.com", candidates, now, senderKeys
        )

    @Test
    fun signedCandidatesRoundTripWithPeerAndSessionBinding() {
        val now = 1_800_000_000_000L
        val decoded = McP2PCandidateSignalCodec.verify(
            encoded(now), sessionId, "a@example.com", "b@example.com",
            McCrypto.publicKey(senderKeys), now
        )
        assertEquals(candidates, decoded.candidates)
        assertEquals(sessionId, decoded.sessionId)
        assertEquals("a@example.com", decoded.sender)
    }

    @Test
    fun rejectsWrongSessionOrPeer() {
        val now = 1_800_000_000_000L
        val wire = encoded(now)
        assertThrows(IllegalArgumentException::class.java) {
            McP2PCandidateSignalCodec.verify(
                wire, UUID.randomUUID().toString(), "a@example.com", "b@example.com",
                McCrypto.publicKey(senderKeys), now
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            McP2PCandidateSignalCodec.verify(
                wire, sessionId, "other@example.com", "b@example.com",
                McCrypto.publicKey(senderKeys), now
            )
        }
    }

    @Test
    fun rejectsTamperingAndWrongPinnedKey() {
        val now = 1_800_000_000_000L
        val wire = encoded(now)
        val encoded = wire.substringAfter("MC-P2P-CANDIDATES|")
        val json = String(java.util.Base64.getDecoder().decode(encoded), Charsets.UTF_8)
        val changedJson = json.replace("\"hostUdp4\":42001", "\"hostUdp4\":42002")
        val changed = "MC-P2P-CANDIDATES|" + java.util.Base64.getEncoder()
            .encodeToString(changedJson.toByteArray(Charsets.UTF_8))
        assertThrows(IllegalArgumentException::class.java) {
            McP2PCandidateSignalCodec.verify(
                changed, sessionId, "a@example.com", "b@example.com",
                McCrypto.publicKey(senderKeys), now
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            McP2PCandidateSignalCodec.verify(
                wire, sessionId, "a@example.com", "b@example.com",
                McCrypto.publicKey(McCrypto.generate()), now
            )
        }
    }

    @Test
    fun rejectsExpiredAndFutureSignals() {
        val now = 1_800_000_000_000L
        val wire = encoded(now - 300_001L)
        assertThrows(IllegalArgumentException::class.java) {
            McP2PCandidateSignalCodec.verify(
                wire, sessionId, "a@example.com", "b@example.com",
                McCrypto.publicKey(senderKeys), now
            )
        }
        val future = encoded(now + 30_001L)
        assertThrows(IllegalArgumentException::class.java) {
            McP2PCandidateSignalCodec.verify(
                future, sessionId, "a@example.com", "b@example.com",
                McCrypto.publicKey(senderKeys), now
            )
        }
    }
}
