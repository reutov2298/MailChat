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
        sessionId = "00000000-0000-0000-0000-000000000001",
        senderEmail = "sender@example.com",
        recipientEmail = recipientEmail,
        senderNodeId = senderNodeId,
        recipientNodeId = recipientNodeId,
        ed25519PublicKey = "ed25519",
        x25519PublicKey = "x25519",
        senderNonce = "0123456789abcdef"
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
    fun acceptsKeyAckOnlyWhenBothRecipientsAreLocalNode() {
        val ack = offer(recipientEmail = localEmail, recipientNodeId = localNodeId)
            .copy(type = AcousticFirstContactMessageCodec.Type.KEY_ACK)
        assertTrue(isAcousticFirstContactRecipientValid(ack, localNodeId, localEmail, localNodeId))
        assertFalse(isAcousticFirstContactRecipientValid(ack, "node-other-0001", localEmail, localNodeId))
        assertFalse(isAcousticFirstContactRecipientValid(ack.copy(recipientNodeId = "node-forged-0001"), localNodeId, localEmail, localNodeId))
    }

    @Test
    fun rejectsDirectedOfferWhenRecipientAddressOrBootstrapNodeDoesNotMatch() {
        val directed = offer(recipientEmail = localEmail, recipientNodeId = McUtNodeIdentity.forGmailAddress(localEmail))
        assertFalse(isAcousticFirstContactRecipientValid(directed.copy(recipientEmail = "attacker@example.net"),
            McUtNodeIdentity.forGmailAddress(localEmail), localEmail, localNodeId))
        assertFalse(isAcousticFirstContactRecipientValid(directed.copy(recipientNodeId = "mail:wrong-bootstrap-node"),
            McUtNodeIdentity.forGmailAddress(localEmail), localEmail, localNodeId))
    }

    @Test
    fun directedBootstrapAliasIsAcceptedAfterUtNormalizesFrameRecipient() {
        val directed = offer(recipientEmail = localEmail, recipientNodeId = McUtNodeIdentity.forGmailAddress(localEmail))
        assertTrue(isAcousticFirstContactRecipientValid(directed, localNodeId, localEmail, localNodeId))
        assertFalse(isAcousticFirstContactRecipientValid(directed.copy(recipientEmail = "attacker@example.net"), localNodeId, localEmail, localNodeId))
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
        assertFalse(
            isAcousticFirstContactRecipientValid(
                directed,
                frameRecipientNodeId = McUtNodeIdentity.forGmailAddress(localEmail),
                localEmail = localEmail,
                localNodeId = localNodeId
            )
        )
        assertTrue(
            isAcousticFirstContactRecipientValid(
                directed,
                frameRecipientNodeId = localNodeId,
                localEmail = localEmail,
                localNodeId = localNodeId
            )
        )
    }
}
