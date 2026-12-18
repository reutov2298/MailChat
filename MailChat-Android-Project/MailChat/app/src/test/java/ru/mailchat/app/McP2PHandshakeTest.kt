package ru.mailchat.app

import org.junit.Assert.assertThrows
import org.junit.Test

class McP2PHandshakeTest {
    private fun identity() = McCrypto.generate()

    @Test
    fun pinnedPersistentIdentitiesAuthenticateHandshakeWithoutDerivingSessionKey() {
        val alice=identity(); val bob=identity()
        val state=McP2PHandshake.createOffer(alice,"session-123456789","alice@example.com","bob@example.com")
        val response=McP2PHandshake.acceptOffer(state.offer,McCrypto.publicKey(alice),bob)
        McP2PHandshake.finishInitiator(state,response.response,McCrypto.publicKey(bob))
    }

    @Test
    fun rejectsUnpinnedInitiatorAndResponder() {
        val alice=identity(); val bob=identity(); val attacker=identity()
        val state=McP2PHandshake.createOffer(alice,"session-123456789","alice@example.com","bob@example.com")
        assertThrows(IllegalArgumentException::class.java) {
            McP2PHandshake.acceptOffer(state.offer,McCrypto.publicKey(attacker),bob)
        }
        val response=McP2PHandshake.acceptOffer(state.offer,McCrypto.publicKey(alice),bob)
        assertThrows(IllegalArgumentException::class.java) {
            McP2PHandshake.finishInitiator(state,response.response,McCrypto.publicKey(attacker))
        }
    }

    @Test
    fun rejectsTamperedOfferAndResponse() {
        val alice=identity(); val bob=identity()
        val state=McP2PHandshake.createOffer(alice,"session-123456789","alice@example.com","bob@example.com")
        assertThrows(IllegalArgumentException::class.java) {
            McP2PHandshake.acceptOffer(state.offer.copy(responder="mallory@example.com"),McCrypto.publicKey(alice),bob)
        }
        val response=McP2PHandshake.acceptOffer(state.offer,McCrypto.publicKey(alice),bob)
        assertThrows(IllegalArgumentException::class.java) {
            McP2PHandshake.finishInitiator(state,response.response.copy(offerHash="0".repeat(64)),McCrypto.publicKey(bob))
        }
        assertThrows(IllegalArgumentException::class.java) {
            McP2PHandshake.finishInitiator(state,response.response.copy(nonce="invalid"),McCrypto.publicKey(bob))
        }
    }
}
