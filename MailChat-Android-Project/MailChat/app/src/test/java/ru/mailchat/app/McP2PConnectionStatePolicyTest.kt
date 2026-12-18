package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McP2PConnectionStatePolicyTest {
    @Test
    fun stabilityWithoutEncryptedChannelNeverSendsOrConnects() {
        assertTrue(McP2PConnectionStatePolicy.isActive("stability"))
        assertFalse(McP2PConnectionStatePolicy.shouldSendDirect("stability", false))
        assertEquals("handshaking", McP2PConnectionStatePolicy.stageAfterStability("stability", false))
    }

    @Test
    fun stabilityWithReadyChannelCanSendDirectAndBeConnected() {
        assertTrue(McP2PConnectionStatePolicy.shouldSendDirect("stability", true))
        assertEquals("connected", McP2PConnectionStatePolicy.stageAfterStability("stability", true))
    }

    @Test
    fun handshakingNeverFallsBackToGmailWhenChannelIsMissing() {
        assertTrue(McP2PConnectionStatePolicy.isActive("handshaking"))
        assertFalse(McP2PConnectionStatePolicy.shouldSendDirect("handshaking", false))
        assertTrue(McP2PConnectionStatePolicy.shouldSendDirect("handshaking", true))
    }

    @Test
    fun connectedRequiresActualEncryptedChannel() {
        assertTrue(McP2PConnectionStatePolicy.isActive("connected"))
        assertFalse(McP2PConnectionStatePolicy.shouldSendDirect("connected", false))
        assertEquals("failed", McP2PConnectionStatePolicy.stageAfterStability("connected", false))
        assertEquals("connected", McP2PConnectionStatePolicy.stageAfterStability("connected", true))
    }

    @Test
    fun disconnectedAndFailedStatesDoNotRouteAsActiveP2P() {
        assertTrue(McP2PConnectionStatePolicy.isActive("preparing"))
        assertTrue(McP2PConnectionStatePolicy.isActive("probing"))
        assertTrue(McP2PConnectionStatePolicy.isActive("disconnecting"))
        assertFalse(McP2PConnectionStatePolicy.shouldSendDirect("probing", true))
        assertFalse(McP2PConnectionStatePolicy.isActive("failed"))
        assertFalse(McP2PConnectionStatePolicy.isActive("disconnected"))
        assertFalse(McP2PConnectionStatePolicy.shouldSendDirect("failed", true))
        assertEquals("disconnecting", McP2PConnectionStatePolicy.stageAfterStability("disconnecting", false))
        assertEquals("disconnecting", McP2PConnectionStatePolicy.stageAfterStability("disconnecting", true))
        assertEquals("disconnected", McP2PConnectionStatePolicy.stageAfterStability("disconnected", true))
        assertEquals("failed", McP2PConnectionStatePolicy.stageAfterStability("failed", true))
    }
}
