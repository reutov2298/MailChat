package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class AcousticRendezvousPolicyTest {
    private val prefix = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    )

    private fun key(seed: Int) =
        Base64.getEncoder().encodeToString(prefix + ByteArray(32) { (it + seed).toByte() })

    @Test fun bothPeersSelectOppositeRolesFromSameIdentityPair() {
        val a = key(1)
        val b = key(2)
        val fromA = AcousticRendezvousPolicy.select(a, b)
        val fromB = AcousticRendezvousPolicy.select(b, a)
        assertEquals(fromA.localNodeId, fromB.peerNodeId)
        assertEquals(fromA.peerNodeId, fromB.localNodeId)
        assertNotEquals(fromA.localRole, fromB.localRole)
    }

    @Test fun simultaneousRequestTieBreakIsStableForTheSameNodePair() {
        val a = key(3)
        val b = key(4)
        val first = AcousticRendezvousPolicy.select(a, b)
        repeat(10) {
            assertEquals(first, AcousticRendezvousPolicy.select(a, b))
        }
    }

    @Test fun simultaneousRequestsKeepTheLowerNodeIdAsInitiator() {
        val pair = AcousticRendezvousPolicy.select(key(6), key(7))
        val ids = listOf(pair.localNodeId, pair.peerNodeId).sorted()
        assertEquals(false, AcousticRendezvousPolicy.shouldYieldToIncomingRequest(ids[0], ids[1]))
        assertEquals(true, AcousticRendezvousPolicy.shouldYieldToIncomingRequest(ids[1], ids[0]))
    }

    @Test fun higherNodeIdDefersItsFirstRequestForDeterministicArbitration() {
        val pair = AcousticRendezvousPolicy.select(key(8), key(9))
        val ids = listOf(pair.localNodeId, pair.peerNodeId).sorted()
        assertEquals(0L, AcousticRendezvousPolicy.initialRequestArbitrationDelayMs(ids[0], ids[1]))
        assertEquals(
            AcousticRendezvousPolicy.SIMULTANEOUS_REQUEST_ARBITRATION_DELAY_MS,
            AcousticRendezvousPolicy.initialRequestArbitrationDelayMs(ids[1], ids[0])
        )
    }

    @Test fun initiatorWaitsForAFullResponseWindowBeforeRetrying() {
        assertEquals(3, AcousticRendezvousPolicy.MAX_ATTEMPTS)
        assertTrue(AcousticRendezvousPolicy.ACCEPT_RESPONSE_TIMEOUT_MS >= 7_000L)
        assertTrue(AcousticRendezvousPolicy.RETRY_DELAY_MS < AcousticRendezvousPolicy.ACCEPT_RESPONSE_TIMEOUT_MS)
    }

    @Test fun responderDeadlineCoversAcceptAndConfirmTurns() {
        // Each addressed DMT control turn can take several seconds on the
        // half-duplex audio channel, including its Roger Beep marker.
        val minimumRoundTripBudget = 2L * 5_000L + 2L * 250L
        assertTrue(AcousticRendezvousPolicy.RESPONDER_TIMEOUT_MS > minimumRoundTripBudget)
    }

    @Test fun equalIdentityIsRejectedRatherThanCreatingAmbiguousRoles() {
        val same = key(5)
        val rejected = runCatching { AcousticRendezvousPolicy.select(same, same) }.isFailure
        assertTrue(rejected)
    }

    @Test fun malformedNodeIdsAreRejected() {
        assertTrue(runCatching {
            AcousticRendezvousPolicy.selectNodeIds("mail:abc", "ed25519:" + "a".repeat(64))
        }.isFailure)
    }
}
