package ru.mailchat.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import ru.mailchat.ut.api.TransferState

class McUtDeliveryStatePolicyTest {
    @Test fun completedP2pMeansPeerUtInboxReceivedNotMcDelivered() {
        assertEquals(DeliveryState.PEER_UT_RECEIVED,
            McUtDeliveryStatePolicy.toDeliveryState(TransferState.COMPLETED, McUtDeliveryStatePolicy.P2P_ADAPTER_ID))
    }

    @Test fun completedGmailRetainsGmailAcceptedState() {
        assertEquals(DeliveryState.SENT_TO_GMAIL,
            McUtDeliveryStatePolicy.toDeliveryState(TransferState.COMPLETED, McUtDeliveryStatePolicy.GMAIL_ADAPTER_ID))
    }

    @Test fun unknownAdapterIsNeverMislabelledAsGmail() {
        assertNull(McUtDeliveryStatePolicy.toDeliveryState(TransferState.COMPLETED, "unknown.adapter"))
    }

    @Test fun failuresRemainFailures() {
        assertEquals(DeliveryState.FAILED,
            McUtDeliveryStatePolicy.toDeliveryState(TransferState.FAILED, McUtDeliveryStatePolicy.P2P_ADAPTER_ID))
    }

    @Test fun submitCallbackPreservesCommittedP2pStatus() {
        assertTrue(McUtDeliveryStatePolicy.shouldPreserveSubmitCallback(
            DeliveryState.PEER_UT_RECEIVED, "p2p", 1234L, true))
    }

    @Test fun submitCallbackPreservesCommittedGmailStatus() {
        assertTrue(McUtDeliveryStatePolicy.shouldPreserveSubmitCallback(
            DeliveryState.SENT_TO_GMAIL, "gmail", 1234L, true))
    }

    @Test fun successfulUtSubmitPreservesQueuedMarker() {
        assertTrue(McUtDeliveryStatePolicy.shouldPreserveSubmitCallback(
            DeliveryState.QUEUED, "ut", 1234L, true))
    }

    @Test fun failedUtSubmitDoesNotPreserveUnadvancedQueuedMarker() {
        assertFalse(McUtDeliveryStatePolicy.shouldPreserveSubmitCallback(
            DeliveryState.QUEUED, "ut", 1234L, false))
    }

    @Test fun peerReceiptCannotOverwriteMcDelivered() {
        assertFalse(McUtDeliveryStatePolicy.allowsTransition(
            DeliveryState.DELIVERED, DeliveryState.PEER_UT_RECEIVED, "UT_TRANSFER_EVENT"))
    }

    @Test fun staleFailureCannotOverwritePeerReceipt() {
        assertFalse(McUtDeliveryStatePolicy.allowsTransition(
            DeliveryState.PEER_UT_RECEIVED, DeliveryState.FAILED, "UT_TRANSFER_EVENT"))
    }

    @Test fun latePositiveGmailReceiptCanRecoverFailedState() {
        assertTrue(McUtDeliveryStatePolicy.allowsTransition(
            DeliveryState.FAILED, DeliveryState.SENT_TO_GMAIL, "UT_TRANSFER_EVENT"))
    }

    @Test fun onlyMcReceiptCanPromoteTransportReceiptToDelivered() {
        assertFalse(McUtDeliveryStatePolicy.allowsTransition(
            DeliveryState.PEER_UT_RECEIVED, DeliveryState.DELIVERED, "UT_TRANSFER_EVENT"))
        assertTrue(McUtDeliveryStatePolicy.allowsTransition(
            DeliveryState.PEER_UT_RECEIVED, DeliveryState.DELIVERED, "MC_RECEIPT"))
    }

    @Test fun latePositiveReceiptCanRecoverFailedState() {
        assertTrue(McUtDeliveryStatePolicy.allowsTransition(
            DeliveryState.FAILED, DeliveryState.PEER_UT_RECEIVED, "UT_TRANSFER_EVENT"))
        assertTrue(McUtDeliveryStatePolicy.allowsTransition(
            DeliveryState.FAILED, DeliveryState.DELIVERED, "MC_RECEIPT"))
    }

    @Test fun duplicateStateIsNotAValidTransition() {
        assertFalse(McUtDeliveryStatePolicy.allowsTransition(
            DeliveryState.PEER_UT_RECEIVED, DeliveryState.PEER_UT_RECEIVED, "UT_TRANSFER_EVENT"))
    }
}
