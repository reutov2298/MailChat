package ru.mailchat.ut.adapters.audio

/**
 * Exact, side-effect-free validation of the outer identity-control frame
 * session/address/state envelope. Cryptographic signature and proof checks
 * remain in DmtOfdmAudioAdapter and are never replaced by this guard.
 */
internal data class AcousticIdentityFrameGuardResult(
    val sessionMatches: Boolean,
    val senderMatchesExpectedPeer: Boolean,
    val recipientMatchesLocal: Boolean,
    val stateAllowed: Boolean
) {
    val accepted: Boolean
        get() = sessionMatches && senderMatchesExpectedPeer && recipientMatchesLocal && stateAllowed

    val failedChecks: List<String>
        get() = buildList {
            if (!sessionMatches) add("session")
            if (!senderMatchesExpectedPeer) add("sender")
            if (!recipientMatchesLocal) add("recipient")
            if (!stateAllowed) add("state")
        }
}

internal object AcousticIdentityFrameGuard {
    fun evaluate(
        receivedSessionId: String,
        expectedSessionId: String?,
        receivedSenderNodeId: String,
        expectedPeerNodeId: String?,
        receivedRecipientNodeId: String,
        expectedLocalNodeId: String,
        currentState: String,
        allowedStates: Set<String>
    ): AcousticIdentityFrameGuardResult = AcousticIdentityFrameGuardResult(
        sessionMatches = expectedSessionId != null && receivedSessionId == expectedSessionId,
        senderMatchesExpectedPeer = expectedPeerNodeId != null && receivedSenderNodeId == expectedPeerNodeId,
        recipientMatchesLocal = receivedRecipientNodeId == expectedLocalNodeId,
        stateAllowed = currentState in allowedStates
    )
}
