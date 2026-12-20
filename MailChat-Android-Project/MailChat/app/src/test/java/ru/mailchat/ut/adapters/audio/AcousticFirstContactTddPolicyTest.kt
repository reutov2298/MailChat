package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticFirstContactTddPolicyTest {
    private val broadcast = AcousticFirstContactMessageCodec.BROADCAST_NODE_ID
    private val local = "mail:local"
    private val peer = "ed25519:peer"

    private fun offer(recipientEmail: String = "*", recipientNodeId: String = broadcast) =
        AcousticFirstContactMessageCodec.Message(
            type = AcousticFirstContactMessageCodec.Type.KEY_OFFER,
            sessionId = "00000000-0000-0000-0000-000000000001",
            senderEmail = "peer@example.com",
            recipientEmail = recipientEmail,
            senderNodeId = peer,
            recipientNodeId = recipientNodeId,
            ed25519PublicKey = "ed25519",
            x25519PublicKey = "x25519",
            senderNonce = "0123456789abcdef"
        )

    @Test fun broadcastDiscoveryOfferDoesNotBindTddOrGrantReply() {
        val message = offer()
        assertTrue(AcousticFirstContactTddPolicy.isBroadcastDiscoveryOffer(message, broadcast, broadcast))
        assertFalse(AcousticFirstContactTddPolicy.shouldGrantBootstrapReply(
            message, broadcast, broadcast, local, peer, 0L, 10_000L, 60_000L
        ))
    }

    @Test fun directedOfferGrantsOneBootstrapTurnOnlyToSlave() {
        val message = offer("local@example.com", "mail:local-bootstrap")
        assertTrue(AcousticFirstContactTddPolicy.shouldGrantBootstrapReply(
            message, "mail:local-bootstrap", broadcast, local, peer, 0L, 10_000L, 60_000L
        ))
        assertFalse(AcousticFirstContactTddPolicy.shouldGrantBootstrapReply(
            message, "mail:local-bootstrap", broadcast, "aaa-master", peer, 0L, 10_000L, 60_000L
        ))
    }

    @Test fun simultaneousDirectedOffersDoNotGrantAndMasterRemainsPollOwner() {
        val message = offer("local@example.com", "mail:local-bootstrap")
        assertFalse(AcousticFirstContactTddPolicy.shouldGrantBootstrapReply(
            message, "mail:local-bootstrap", broadcast, local, peer, 9_500L, 10_000L, 60_000L
        ))
    }

    @Test fun bootstrapOfferDoesNotBindEmailAliasAsTddPeer() {
        val broadcastOffer = offer()
        val directedOffer = offer("local@example.com", "mail:local-bootstrap")
        val ack = directedOffer.copy(
            type = AcousticFirstContactMessageCodec.Type.KEY_ACK,
            peerNonce = "fedcba9876543210"
        )
        assertFalse(AcousticFirstContactTddPolicy.shouldBindPeerForOutbound(
            broadcastOffer, broadcast, broadcast
        ))
        assertFalse(AcousticFirstContactTddPolicy.shouldBindPeerForOutbound(
            directedOffer, "mail:local-bootstrap", broadcast
        ))
        val confirmedPeer = "ed25519:" + "b".repeat(64)
        assertTrue(AcousticFirstContactTddPolicy.shouldBindPeerForOutbound(
            ack, confirmedPeer, broadcast
        ))
        assertTrue(AcousticFirstContactTddPolicy.shouldBindPeerForOutbound(
            null, confirmedPeer, broadcast
        ))
    }

    @Test fun onlyConfirmedEd25519NodeIdsMayBecomeTddPeers() {
        assertTrue(AcousticFirstContactTddPolicy.isConfirmedEd25519NodeId("ed25519:" + "a".repeat(64)))
        assertFalse(AcousticFirstContactTddPolicy.isConfirmedEd25519NodeId("mail:" + "a".repeat(64)))
        assertFalse(AcousticFirstContactTddPolicy.isConfirmedEd25519NodeId("ed25519:short"))
        assertFalse(AcousticFirstContactTddPolicy.isConfirmedEd25519NodeId("ed25519:" + "A".repeat(64)))
    }

    @Test fun outboundBindingRejectsEmailAliasEvenWhenPayloadCannotBeDecoded() {
        assertFalse(AcousticFirstContactTddPolicy.shouldBindPeerForOutbound(null, "mail:" + "a".repeat(64), broadcast))
    }
    @Test fun discoveryInitiatorUsesEmailAndNodeIdTieBreak() {
        assertTrue(AcousticFirstContactTddPolicy.shouldInitiateDiscovery(
            "a@example.com", "B@example.com", "z-node", "a-node"
        ))
        assertFalse(AcousticFirstContactTddPolicy.shouldInitiateDiscovery(
            "b@example.com", "a@example.com", "a-node", "z-node"
        ))
        assertTrue(AcousticFirstContactTddPolicy.shouldInitiateDiscovery(
            "same@example.com", "SAME@example.com", "ed25519:a", "ed25519:b"
        ))
        assertFalse(AcousticFirstContactTddPolicy.shouldInitiateDiscovery(
            "same@example.com", "same@example.com", "ed25519:b", "ed25519:a"
        ))
    }

    @Test fun masterHandsOffAfterEveryAddressedFrameIncludingControlFrames() {
        assertTrue(AcousticFirstContactTddPolicy.shouldMasterPollAfterFrame(
            coordinated = true, slave = false, explicitPoll = false
        ))
        assertFalse(AcousticFirstContactTddPolicy.shouldMasterPollAfterFrame(
            coordinated = true, slave = true, explicitPoll = false
        ))
        assertFalse(AcousticFirstContactTddPolicy.shouldMasterPollAfterFrame(
            coordinated = false, slave = false, explicitPoll = false
        ))
        assertFalse(AcousticFirstContactTddPolicy.shouldMasterPollAfterFrame(
            coordinated = true, slave = false, explicitPoll = true
        ))
    }

    @Test fun ackAndConfirmNeverReceiveBootstrapGrant() {
        val message = offer("local@example.com", "mail:local-bootstrap").copy(
            type = AcousticFirstContactMessageCodec.Type.KEY_ACK,
            peerNonce = "fedcba9876543210"
        )
        assertFalse(AcousticFirstContactTddPolicy.shouldGrantBootstrapReply(
            message, "mail:local-bootstrap", broadcast, local, peer, 0L, 10_000L, 60_000L
        ))
    }
}
