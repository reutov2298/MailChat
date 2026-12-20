package ru.mailchat.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.mailchat.ut.adapters.audio.AcousticFirstContactMessageCodec

class McUtInboundAuthenticatorTest {
    private val localEmail = "receiver@example.com"
    private val localNodeId = "node-local-0001"
    private val senderNodeId = "node-peer-0001"

    private fun offer(
        recipientEmail: String = "*",
        recipientNodeId: String = AcousticFirstContactMessageCodec.BROADCAST_NODE_ID
    ) = AcousticFirstContactMessageCodec.Message(
        type = AcousticFirstContactMessageCodec.Type.KEY_OFFER,
        sessionId = "session-1",
        senderEmail = "sender@example.com",
        recipientEmail = recipientEmail,
        senderNodeId = senderNodeId,
        recipientNodeId = recipientNodeId,
        ed25519PublicKey = "ed25519",
        x25519PublicKey = "x25519",
        senderNonce = "nonce"
    )

    @Test
    fun acceptsSignedBroadcastOfferAfterUtNormalizesRecipientToLocalNode() {
        assertTrue(
            isAcousticFirstContactRecipientValid(
                offer(),
                frameRecipientNodeId = localNodeId,
                localEmail = localEmail,
                localNodeId = localNodeId
            )
        )
    }

    @Test
    fun rejectsBroadcastOfferDeliveredToAnotherNode() {
        assertFalse(
            isAcousticFirstContactRecipientValid(
                offer(),
                frameRecipientNodeId = "node-other-0001",
                localEmail = localEmail,
                localNodeId = localNodeId
            )
        )
    }

    @Test
    fun rejectsBroadcastMarkerWithNonBroadcastEmailOrNodeId() {
        assertFalse(
            isAcousticFirstContactRecipientValid(
                offer(recipientEmail = localEmail),
                frameRecipientNodeId = localNodeId,
                localEmail = localEmail,
                localNodeId = localNodeId
            )
        )
        assertFalse(
            isAcousticFirstContactRecipientValid(
                offer(recipientNodeId = "node-forged-broadcast"),
                frameRecipientNodeId = localNodeId,
                localEmail = localEmail,
                localNodeId = localNodeId
            )
        )
    }

    @Test
    fun directedOfferStillRequiresItsExactBootstrapRecipient() {
        val directed = offer(
            recipientEmail = localEmail,
            recipientNodeId = McUtNodeIdentity.forGmailAddress(localEmail)
        )
        assertTrue(
            isAcousticFirstContactRecipientValid(
                directed,
                frameRecipientNodeId = McUtNodeIdentity.forGmailAddress(localEmail),
                localEmail = localEmail,
                localNodeId = localNodeId
            )
        )
        assertFalse(
            isAcousticFirstContactRecipientValid(
                directed,
                frameRecipientNodeId = localNodeId,
                localEmail = localEmail,
                localNodeId = localNodeId
            )
        )
    }
}
