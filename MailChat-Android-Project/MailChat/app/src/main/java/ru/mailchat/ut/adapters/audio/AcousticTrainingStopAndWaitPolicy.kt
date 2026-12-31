package ru.mailchat.ut.adapters.audio

/**
 * Deterministic stop-and-wait schedule for the unauthenticated Acoustic v2
 * channel-training exchange. Only one local frame is outstanding at a time.
 */
internal object AcousticTrainingStopAndWaitPolicy {
    const val MAX_ATTEMPTS = 3
    // Covers the bounded 159-byte REPORT turn, optional Roger Beep, RX restart
    // and scheduling margin; the window starts only after the local TX turn ends.
    const val RESPONSE_TIMEOUT_MS = 5_000L

    data class Turn(
        val outboundType: AcousticTrainingCodec.Type,
        val outboundSequence: Int,
        val expectedType: AcousticTrainingCodec.Type?,
        val expectedSequence: Int
    )

    fun turns(role: AcousticRendezvousPolicy.Role): List<Turn> = when (role) {
        AcousticRendezvousPolicy.Role.INITIATOR -> listOf(
            Turn(AcousticTrainingCodec.Type.PROBE, 1, AcousticTrainingCodec.Type.REPORT, 1),
            Turn(AcousticTrainingCodec.Type.ACK, 1, AcousticTrainingCodec.Type.PROBE, 2),
            Turn(AcousticTrainingCodec.Type.REPORT, 2, AcousticTrainingCodec.Type.ACK, 2),
            Turn(AcousticTrainingCodec.Type.ACK, 2, null, 2)
        )
        AcousticRendezvousPolicy.Role.RESPONDER -> listOf(
            Turn(AcousticTrainingCodec.Type.REPORT, 1, AcousticTrainingCodec.Type.ACK, 1),
            Turn(AcousticTrainingCodec.Type.PROBE, 2, AcousticTrainingCodec.Type.REPORT, 2),
            Turn(AcousticTrainingCodec.Type.ACK, 2, AcousticTrainingCodec.Type.ACK, 2)
        )
    }

    fun isExpected(
        message: AcousticTrainingCodec.Message,
        turn: Turn,
        localNodeId: String,
        peerNodeId: String,
        sessionId: String
    ): Boolean =
        turn.expectedType != null &&
            message.type == turn.expectedType &&
            message.sequence == turn.expectedSequence &&
            message.senderNodeId == peerNodeId &&
            message.recipientNodeId == localNodeId &&
            message.sessionId == sessionId

    /** Exact frame identity, including REPORT metrics, for safe idempotent replay. */
    fun isDuplicate(
        message: AcousticTrainingCodec.Message,
        previous: AcousticTrainingCodec.Message
    ): Boolean =
        message.type == previous.type &&
            message.sequence == previous.sequence &&
            message.senderNodeId == previous.senderNodeId &&
            message.recipientNodeId == previous.recipientNodeId &&
            message.sessionId == previous.sessionId &&
            message.metrics == previous.metrics

    fun expectedLabel(turn: Turn): String =
        turn.expectedType?.let { "${it.name}_${turn.expectedSequence}" } ?: "NONE"
}
