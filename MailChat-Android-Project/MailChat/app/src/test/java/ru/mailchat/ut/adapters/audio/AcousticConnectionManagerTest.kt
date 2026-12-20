package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticConnectionManagerTest {
    @Test fun followsDiscoveryHandshakeTrainingShowtimeAndKeepalive() {
        var now = 1_000L
        val manager = AcousticConnectionManager { now }
        assertEquals(AcousticConnectionManager.State.SCANNING, manager.startDiscovery().state)
        now += 10
        assertEquals(AcousticConnectionManager.State.DISCOVERED, manager.peerDiscovered("peer-1").state)
        assertEquals(AcousticConnectionManager.State.HANDSHAKE, manager.beginHandshake("peer-1").state)
        assertEquals(AcousticConnectionManager.State.TRAINING, manager.beginTraining("peer-1").state)
        manager.onTrainingEstimate("peer-1", 32, 32, 18.0, 0.75)
        assertEquals(AcousticConnectionManager.State.TRAINING, manager.snapshot().state)
        assertEquals(AcousticConnectionManager.State.SHOWTIME, manager.enterShowtime("peer-1").state)
        assertEquals(AcousticConnectionManager.State.KEEPALIVE, manager.keepaliveSent().state)
        assertEquals(AcousticConnectionManager.State.SHOWTIME, manager.keepaliveAcknowledged().state)
        assertEquals(0, manager.snapshot().reconnectAttempts)
    }

    @Test fun showtimeWaitsForUsableTrainingAndCanRecoverAfterRetraining() {
        val manager = AcousticConnectionManager { 6_000L }
        manager.startDiscovery()
        manager.peerDiscovered("peer-training")
        manager.beginHandshake("peer-training")
        manager.beginTraining("peer-training")

        assertEquals(AcousticConnectionManager.State.TRAINING, manager.enterShowtime("peer-training").state)
        assertEquals(AcousticConnectionManager.State.TRAINING, manager.keepaliveAcknowledged().state)
        assertEquals(
            AcousticConnectionManager.State.RETRAINING,
            manager.onTrainingEstimate("peer-training", 10, 32, 3.0, 0.2).state
        )
        assertEquals(
            AcousticConnectionManager.State.SHOWTIME,
            manager.onTrainingEstimate("peer-training", 32, 32, 14.0, 0.7).state
        )
    }

    @Test fun weakChannelRequestsRetrainingAndConnectionLossSchedulesReconnect() {
        val manager = AcousticConnectionManager { 5_000L }
        manager.startDiscovery()
        manager.peerDiscovered("peer-2")
        manager.beginHandshake("peer-2")
        manager.beginTraining("peer-2")
        assertEquals(
            AcousticConnectionManager.State.RETRAINING,
            manager.onTrainingEstimate("peer-2", 8, 32, 2.0, 0.1).state
        )
        val reconnecting = manager.connectionLost()
        assertEquals(AcousticConnectionManager.State.RECONNECTING, reconnecting.state)
        assertEquals(1, reconnecting.reconnectAttempts)
        assertTrue(reconnecting.lastActivityAtMs > 0L)
    }


    @Test fun physicalBeaconTrainingDoesNotEndDiscoveryBeforeDirectedHandshake() {
        val manager = AcousticConnectionManager { 7_000L }
        manager.startDiscovery()
        manager.peerDiscovered("peer-4")
        val afterBeaconTraining = manager.onTrainingEstimate("peer-4", 32, 32, 16.0, 0.8)
        assertEquals(AcousticConnectionManager.State.DISCOVERED, afterBeaconTraining.state)
        assertEquals(AcousticConnectionManager.State.HANDSHAKE, manager.beginHandshake("peer-4").state)
    }

    @Test fun delayedDiscoveryBeaconCannotDowngradeHandshakeTrainingOrShowtime() {
        val manager = AcousticConnectionManager { 8_000L }
        manager.startDiscovery()
        manager.peerDiscovered("peer-5")
        assertEquals(AcousticConnectionManager.State.HANDSHAKE, manager.beginHandshake("peer-5").state)
        assertEquals(AcousticConnectionManager.State.HANDSHAKE, manager.peerDiscovered("peer-5").state)
        assertEquals(AcousticConnectionManager.State.TRAINING, manager.beginTraining("peer-5").state)
        assertEquals(AcousticConnectionManager.State.TRAINING, manager.peerDiscovered("peer-5").state)
        manager.onTrainingEstimate("peer-5", 32, 32, 18.0, 0.75)
        assertEquals(AcousticConnectionManager.State.SHOWTIME, manager.enterShowtime("peer-5").state)
        assertEquals(AcousticConnectionManager.State.SHOWTIME, manager.peerDiscovered("peer-5").state)
    }

    @Test fun stopClearsPeerAndReturnsToDisconnected() {
        val manager = AcousticConnectionManager()
        manager.startDiscovery()
        manager.peerDiscovered("peer-3")
        val stopped = manager.stop()
        assertEquals(AcousticConnectionManager.State.DISCONNECTED, stopped.state)
        assertEquals(null, stopped.peerNodeId)
    }
}
