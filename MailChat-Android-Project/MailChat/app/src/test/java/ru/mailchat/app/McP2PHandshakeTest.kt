package ru.mailchat.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class McP2PHandshakeTest {
    private fun identity() = McCrypto.generate()

    @Test
    fun pinnedIdentitiesAuthenticateHandshakeAndDeriveSameKey() {
        val alice = identity()
        val bob = identity()
        val state = McP2PHandshake.createOffer(alice, "session-123456789", "alice@example.com", "bob@example.com")
        val response = McP2PHandshake.acceptOffer(state.offer, McCrypto.publicKey(alice), bob)
        val initiatorKey = McP2PHandshake.finishInitiator(state, response.response, McCrypto.publicKey(bob))
        assertArrayEquals(initiatorKey, response.sessionKey)
    }

    @Test
    fun rejectsUnpinnedInitiatorAndResponderKeys() {
        val alice = identity()
        val bob = identity()
        val attacker = identity()
        val state = McP2PHandshake.createOffer(alice, "session-123456789", "alice@example.com", "bob@example.com")
        assertThrows(IllegalArgumentException::class.java) {
            McP2PHandshake.acceptOffer(state.offer, McCrypto.publicKey(attacker), bob)
        }
        val response = McP2PHandshake.acceptOffer(state.offer, McCrypto.publicKey(alice), bob)
        assertThrows(IllegalArgumentException::class.java) {
            McP2PHandshake.finishInitiator(state, response.response, McCrypto.publicKey(attacker))
        }
    }

    @Test
    fun rejectsTamperedOfferAndResponse() {
        val alice = identity()
        val bob = identity()
        val state = McP2PHandshake.createOffer(alice, "session-123456789", "alice@example.com", "bob@example.com")
        val tamperedOffer = state.offer.copy(responder = "mallory@example.com")
        assertThrows(IllegalArgumentException::class.java) {
            McP2PHandshake.acceptOffer(tamperedOffer, McCrypto.publicKey(alice), bob)
        }
        val response = McP2PHandshake.acceptOffer(state.offer, McCrypto.publicKey(alice), bob)
        val tamperedResponse = response.response.copy(offerHash = "0".repeat(64))
        assertThrows(IllegalArgumentException::class.java) {
            McP2PHandshake.finishInitiator(state, tamperedResponse, McCrypto.publicKey(bob))
        }
        val invalidNonce = response.response.copy(nonce = "not-a-valid-nonce")
        assertThrows(IllegalArgumentException::class.java) {
            McP2PHandshake.finishInitiator(state, invalidNonce, McCrypto.publicKey(bob))
        }
    }

    @Test
    fun transcriptIsBoundToEphemeralKeysAndSession() {
        val alice = identity()
        val bob = identity()
        val state = McP2PHandshake.createOffer(alice, "session-123456789", "alice@example.com", "bob@example.com")
        val response = McP2PHandshake.acceptOffer(state.offer, McCrypto.publicKey(alice), bob)
        val key = McP2PHandshake.finishInitiator(state, response.response, McCrypto.publicKey(bob))
        val otherState = McP2PHandshake.createOffer(alice, "session-987654321", "alice@example.com", "bob@example.com")
        val otherResponse = McP2PHandshake.acceptOffer(otherState.offer, McCrypto.publicKey(alice), bob)
        val otherKey = McP2PHandshake.finishInitiator(otherState, otherResponse.response, McCrypto.publicKey(bob))
        assertNotEquals(key.toList(), otherKey.toList())
    }
}
