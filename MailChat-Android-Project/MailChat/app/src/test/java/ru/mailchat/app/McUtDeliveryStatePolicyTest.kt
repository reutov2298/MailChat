package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertEquals(DeliveryState.FAILED, McUtDeliveryStatePolicy.toDeliveryState(TransferState.FAILED, McUtDeliveryStatePolicy.P2P_ADAPTER_ID))
        assertEquals(DeliveryState.FAILED, McUtDeliveryStatePolicy.toDeliveryState(TransferState.EXPIRED, McUtDeliveryStatePolicy.GMAIL_ADAPTER_ID))
    }
}
