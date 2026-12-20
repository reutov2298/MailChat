package ru.mailchat.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.mailchat.ut.adapters.audio.AcousticFirstContactMessageCodec

class McUtInboundAuthenticatorTest {
    private val localEmail = "receiver@example.com"
    private val localNodeId = "node-local-0001"
    private val senderNodeId = "node-peer-0001"
    private val bootstrapNodeId = McUtNodeIdentity.forGmailAddress(localEmail)

    private fun message(
        type: AcousticFirstContactMessageCodec.Type,
        recipientEmail: String = localEmail,
        recipientNodeId: String = localNodeId
    ) = AcousticFirstContactMessageCodec.Message(
        type = type,
        sessionId = "00000000-0000-0000-0000-000000000001",
        senderEmail = "sender@example.com",
        recipientEmail = recipientEmail,
        senderNodeId = senderNodeId,
        recipientNodeId = recipientNodeId,
        ed25519PublicKey = "ed25519",
        x25519PublicKey = "x25519",
        senderNonce = "0123456789abcdef",
        peerNonce = if (type == AcousticFirstContactMessageCodec.Type.KEY_OFFER) "" else "fedcba9876543210",
        verificationCode = if (type == AcousticFirstContactMessageCodec.Type.KEY_CONFIRM) "123456" else ""
    )

    @Test
    fun acceptsDirectedOfferAfterUtNormalizesBootstrapAliasToLocalNode() {
        assertTrue(
            isAcousticFirstContactRecipientValid(
                message(AcousticFirstContactMessageCodec.Type.KEY_OFFER, recipientNodeId = bootstrapNodeId),
                frameRecipientNodeId = localNodeId,
                localEmail = localEmail,
                localNodeId = localNodeId
            )
        )
    }

    @Test
    fun acceptsSignedBroadcastOfferAfterUtNormalizesRecipientToLocalNode() {
        assertTrue(
            isAcousticFirstContactRecipientValid(
                message(AcousticFirstContactMessageCodec.Type.KEY_OFFER, "*", AcousticFirstContactMessageCodec.BROADCAST_NODE_ID),
                frameRecipientNodeId = localNodeId,
                localEmail = localEmail,
                localNodeId = localNodeId
            )
        )
    }

    @Test
    fun acceptsKeyAckAddressedToLocalNode() {
        assertTrue(
            isAcousticFirstContactRecipientValid(
                message(AcousticFirstContactMessageCodec.Type.KEY_ACK),
                frameRecipientNodeId = localNodeId,
                localEmail = localEmail,
                localNodeId = localNodeId
            )
        )
    }

    @Test
    fun acceptsKeyConfirmAddressedToLocalNode() {
        assertTrue(
            isAcousticFirstContactRecipientValid(
                message(AcousticFirstContactMessageCodec.Type.KEY_CONFIRM),
                frameRecipientNodeId = localNodeId,
                localEmail = localEmail,
                localNodeId = localNodeId
            )
        )
    }

    @Test
    fun rejectsDirectedOfferForAnotherAddressOrBootstrapNode() {
        val directed = message(AcousticFirstContactMessageCodec.Type.KEY_OFFER, recipientNodeId = bootstrapNodeId)
        assertFalse(
            isAcousticFirstContactRecipientValid(
                directed.copy(recipientEmail = "other@example.com"),
                localNodeId, localEmail, localNodeId
            )
        )
        assertFalse(
            isAcousticFirstContactRecipientValid(
                directed.copy(recipientNodeId = "mail:wrong-bootstrap"),
                localNodeId, localEmail, localNodeId
            )
        )
    }

    @Test
    fun rejectsAckOrConfirmWithWrongMessageOrFrameRecipient() {
        for (type in listOf(
            AcousticFirstContactMessageCodec.Type.KEY_ACK,
            AcousticFirstContactMessageCodec.Type.KEY_CONFIRM
        )) {
            assertFalse(isAcousticFirstContactRecipientValid(
                message(type, recipientNodeId = "node-other-0001"),
                localNodeId, localEmail, localNodeId
            ))
            assertFalse(isAcousticFirstContactRecipientValid(
                message(type), "node-other-0001", localEmail, localNodeId
            ))
            assertFalse(isAcousticFirstContactRecipientValid(
                message(type, recipientEmail = "other@example.com"),
                localNodeId, localEmail, localNodeId
            ))
        }
    }

    @Test
    fun rejectsBroadcastOfferDeliveredToAnotherNode() {
        assertFalse(
            isAcousticFirstContactRecipientValid(
                message(AcousticFirstContactMessageCodec.Type.KEY_OFFER, "*", AcousticFirstContactMessageCodec.BROADCAST_NODE_ID),
                "node-other-0001", localEmail, localNodeId
            )
        )
    }

    @Test
    fun rejectsMalformedBroadcastMarker() {
        assertFalse(
            isAcousticFirstContactRecipientValid(
                message(AcousticFirstContactMessageCodec.Type.KEY_OFFER, localEmail, AcousticFirstContactMessageCodec.BROADCAST_NODE_ID),
                localNodeId, localEmail, localNodeId
            )
        )
        assertFalse(
            isAcousticFirstContactRecipientValid(
                message(AcousticFirstContactMessageCodec.Type.KEY_OFFER, "*", "mail:forged-broadcast"),
                localNodeId, localEmail, localNodeId
            )
        )
    }
}
