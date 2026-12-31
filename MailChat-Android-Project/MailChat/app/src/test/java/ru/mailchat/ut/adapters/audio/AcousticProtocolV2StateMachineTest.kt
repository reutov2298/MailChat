package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticProtocolV2StateMachineTest {
    private val a = "ed25519:" + "1".repeat(64)
    private val b = "ed25519:" + "2".repeat(64)
    private val session = "session-v2-001"
    private val good = AcousticProtocolV2StateMachine.TrainingResult(
        activeSubcarriers = 32,
        totalSubcarriers = 32,
        snrDb = 18.0,
        medianGain = 0.75,
        subcarrierGains = List(32) { 0.75 }
    )

    private fun trainingReady(machine: AcousticProtocolV2StateMachine) {
        machine.recordTraining(AcousticProtocolV2StateMachine.Direction.LOCAL_TO_PEER, good)
        machine.recordTraining(AcousticProtocolV2StateMachine.Direction.PEER_TO_LOCAL, good)
    }

    private fun toTraining(machine: AcousticProtocolV2StateMachine) {
        machine.startDiscovery()
        machine.onCallsignDetected(b)
        machine.selectRoles(a, b, session)
        machine.rendezvousCompleted(b, session)
        machine.channelSurveyCompleted(b, session)
    }

    @Test fun rolesAreSelectedButTrainingWaitsForRendezvousConfirmation() {
        val machine = AcousticProtocolV2StateMachine()
        machine.startDiscovery()
        machine.onCallsignDetected(b)
        machine.selectRoles(a, b, session)
        assertEquals(AcousticProtocolV2StateMachine.State.RENDEZVOUS, machine.snapshot().state)
        assertTrue(runCatching {
            machine.recordTraining(AcousticProtocolV2StateMachine.Direction.LOCAL_TO_PEER, good)
        }.isFailure)
        assertEquals(AcousticRendezvousPolicy.Role.INITIATOR, machine.snapshot().role)
        machine.rendezvousCompleted(b, session)
        assertEquals(AcousticProtocolV2StateMachine.State.CHANNEL_SURVEY, machine.snapshot().state)
        assertTrue(runCatching {
            machine.recordTraining(AcousticProtocolV2StateMachine.Direction.LOCAL_TO_PEER, good)
        }.isFailure)
        machine.channelSurveyCompleted(b, session)
        assertEquals(AcousticProtocolV2StateMachine.State.CHANNEL_TRAINING, machine.snapshot().state)
    }

    @Test fun firstCallsignDetectorCanInitiateEvenWhenNodeIdWouldNormallyRespond() {
        val machine = AcousticProtocolV2StateMachine()
        machine.startDiscovery()
        machine.onCallsignDetected(a)
        machine.selectRoles(b, a, session, AcousticRendezvousPolicy.Role.INITIATOR)
        assertEquals(AcousticRendezvousPolicy.Role.INITIATOR, machine.snapshot().role)
    }

    @Test fun requestReceiverCanBecomeResponderRegardlessOfNodeIdOrder() {
        val machine = AcousticProtocolV2StateMachine()
        machine.startDiscovery()
        machine.onCallsignDetected(b)
        machine.selectRoles(a, b, session, AcousticRendezvousPolicy.Role.RESPONDER)
        assertEquals(AcousticRendezvousPolicy.Role.RESPONDER, machine.snapshot().role)
    }

    @Test fun followsNewOrderWithTrainingBeforeIdentity() {
        var now = 100L
        val machine = AcousticProtocolV2StateMachine { now++ }
        toTraining(machine)
        assertEquals(AcousticProtocolV2StateMachine.State.CHANNEL_TRAINING, machine.snapshot().state)
        trainingReady(machine)
        assertEquals(AcousticProtocolV2StateMachine.State.IDENTIFICATION, machine.snapshot().state)
        machine.identityVerified(b, session)
        assertEquals(AcousticProtocolV2StateMachine.State.KEY_ESTABLISHMENT, machine.snapshot().state)
        machine.keysEstablished(b, session)
        assertEquals(AcousticProtocolV2StateMachine.State.CHANNEL_VALIDATION, machine.snapshot().state)
        machine.channelValidated(b, session)
        assertEquals(AcousticProtocolV2StateMachine.State.CONNECTED, machine.snapshot().state)
    }

    @Test fun requiresBothDirectionsToPassTraining() {
        val machine = AcousticProtocolV2StateMachine()
        toTraining(machine)
        machine.recordTraining(AcousticProtocolV2StateMachine.Direction.LOCAL_TO_PEER, good)
        assertEquals(AcousticProtocolV2StateMachine.State.CHANNEL_TRAINING, machine.snapshot().state)
        assertTrue(machine.snapshot().localToPeerTraining?.isUsable() == true)
        assertEquals(null, machine.snapshot().peerToLocalTraining)
        machine.recordTraining(AcousticProtocolV2StateMachine.Direction.PEER_TO_LOCAL, good)
        assertEquals(AcousticProtocolV2StateMachine.State.IDENTIFICATION, machine.snapshot().state)
    }

    @Test fun rejectsWeakTrainingAndDoesNotAdvanceToIdentity() {
        val machine = AcousticProtocolV2StateMachine()
        toTraining(machine)
        machine.recordTraining(AcousticProtocolV2StateMachine.Direction.LOCAL_TO_PEER, good)
        machine.recordTraining(
            AcousticProtocolV2StateMachine.Direction.PEER_TO_LOCAL,
            good.copy(activeSubcarriers = 10, snrDb = 3.0)
        )
        assertEquals(AcousticProtocolV2StateMachine.State.RETRAINING, machine.snapshot().state)
        assertFalse(machine.snapshot().peerToLocalTraining?.isUsable() == true)
    }

    @Test fun retrainingAfterConnectedPreservesIdentityAndReturnsToConnected() {
        val machine = AcousticProtocolV2StateMachine()
        toTraining(machine)
        trainingReady(machine)
        machine.identityVerified(b, session)
        machine.keysEstablished(b, session)
        machine.channelValidated(b, session)
        machine.channelDegraded()
        assertEquals(AcousticProtocolV2StateMachine.State.RETRAINING, machine.snapshot().state)
        assertTrue(machine.snapshot().identityVerified)
        assertTrue(machine.snapshot().keysEstablished)
        trainingReady(machine)
        assertEquals(AcousticProtocolV2StateMachine.State.CONNECTED, machine.snapshot().state)
    }

    @Test fun rejectsWrongPeerOrSessionAtSecurityTransitions() {
        val machine = AcousticProtocolV2StateMachine()
        toTraining(machine)
        trainingReady(machine)
        assertTrue(runCatching { machine.identityVerified(a, session) }.isFailure)
        assertTrue(runCatching { machine.identityVerified(b, "stale-session") }.isFailure)
    }

    @Test fun differentCandidateCannotReplaceSelectedPeerDuringRendezvous() {
        val machine = AcousticProtocolV2StateMachine()
        machine.startDiscovery()
        machine.onCallsignDetected(b)
        assertTrue(runCatching {
            machine.onCallsignDetected("ed25519:" + "3".repeat(64))
        }.isFailure)
    }

    @Test fun explicitDisconnectClearsPeerSessionAndSecurityState() {
        val machine = AcousticProtocolV2StateMachine()
        toTraining(machine)
        trainingReady(machine)
        machine.identityVerified(b, session)
        machine.keysEstablished(b, session)
        machine.channelValidated(b, session)

        val disconnected = machine.disconnect()
        assertEquals(AcousticProtocolV2StateMachine.State.DISCONNECTED, disconnected.state)
        assertEquals(null, disconnected.peerNodeId)
        assertEquals(null, disconnected.sessionId)
        assertFalse(disconnected.identityVerified)
        assertFalse(disconnected.keysEstablished)
        assertEquals(null, disconnected.localToPeerTraining)
        assertEquals(null, disconnected.peerToLocalTraining)
    }

    @Test fun connectionLossReturnsToDiscoveryOnlyThroughRecovery() {
        val machine = AcousticProtocolV2StateMachine()
        toTraining(machine)
        machine.connectionLost()
        assertEquals(AcousticProtocolV2StateMachine.State.RECOVERY, machine.snapshot().state)
        machine.startDiscovery()
        assertEquals(AcousticProtocolV2StateMachine.State.DISCOVERY, machine.snapshot().state)
    }
}
