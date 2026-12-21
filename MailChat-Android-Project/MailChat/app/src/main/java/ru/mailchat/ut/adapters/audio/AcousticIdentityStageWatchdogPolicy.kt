package ru.mailchat.ut.adapters.audio

/**
 * Deterministic deadline owner for the authenticated acoustic identity exchange.
 * The adapter supplies monotonic elapsed time, so tests can advance a virtual clock.
 */
internal class AcousticIdentityStageWatchdogPolicy {
    data class SessionToken(
        val peerNodeId: String,
        val sessionId: String,
        val startedAtMs: Long,
        val deadlineAtMs: Long
    )

    data class StepToken(
        val peerNodeId: String,
        val sessionId: String,
        val expectedType: String,
        val startedAtMs: Long,
        val deadlineAtMs: Long
    )

    data class ProgressResult(
        val accepted: Boolean,
        val matchedExpected: Boolean,
        val completedStep: StepToken? = null
    )

    private var session: SessionToken? = null
    private var step: StepToken? = null

    @Synchronized
    fun beginSession(peerNodeId: String, sessionId: String, nowMs: Long): SessionToken {
        require(peerNodeId.isNotBlank() && sessionId.isNotBlank())
        val token = SessionToken(
            peerNodeId = peerNodeId,
            sessionId = sessionId,
            startedAtMs = nowMs,
            deadlineAtMs = nowMs + SESSION_TIMEOUT_MS
        )
        session = token
        step = null
        return token
    }

    @Synchronized
    fun beginStep(
        peerNodeId: String,
        sessionId: String,
        expectedType: String,
        nowMs: Long
    ): StepToken? {
        val active = session ?: return null
        if (active.peerNodeId != peerNodeId || active.sessionId != sessionId ||
            nowMs >= active.deadlineAtMs || expectedType.isBlank()
        ) return null
        return StepToken(
            peerNodeId = peerNodeId,
            sessionId = sessionId,
            expectedType = expectedType,
            startedAtMs = nowMs,
            deadlineAtMs = nowMs + STEP_TIMEOUT_MS
        ).also { step = it }
    }

    /**
     * Accept progress only for the active peer/session and before its absolute deadline.
     * A valid duplicate/out-of-order frame does not complete or restart the current step;
     * protocol state guards decide whether it may be handled idempotently.
     */
    @Synchronized
    fun acceptProgress(
        peerNodeId: String,
        sessionId: String,
        receivedType: String,
        nowMs: Long
    ): ProgressResult {
        val activeSession = session ?: return ProgressResult(false, false)
        if (activeSession.peerNodeId != peerNodeId || activeSession.sessionId != sessionId ||
            nowMs >= activeSession.deadlineAtMs
        ) return ProgressResult(false, false)
        val activeStep = step ?: return ProgressResult(true, false)
        if (activeStep.peerNodeId != peerNodeId || activeStep.sessionId != sessionId) {
            return ProgressResult(false, false)
        }
        if (activeStep.expectedType != receivedType) {
            return ProgressResult(true, false)
        }
        if (nowMs >= activeStep.deadlineAtMs) return ProgressResult(false, false)
        step = null
        return ProgressResult(true, true, activeStep)
    }

    @Synchronized
    fun currentStep(): StepToken? = step

    @Synchronized
    fun isCurrent(token: StepToken): Boolean = step == token

    @Synchronized
    fun isExpired(token: StepToken, nowMs: Long): Boolean =
        step == token && nowMs >= token.deadlineAtMs

    @Synchronized
    fun isSessionExpired(token: SessionToken, nowMs: Long): Boolean =
        session == token && nowMs >= token.deadlineAtMs

    @Synchronized
    fun sessionDeadline(): SessionToken? = session

    @Synchronized
    fun clear() {
        session = null
        step = null
    }

    companion object {
        fun protocolPhaseForType(type: String): Int? = when (type) {
            "KEY_OFFER", "KEY_ACK" -> 0
            "KEY_CONFIRM", "KEY_CONFIRM_ACK" -> 1
            "CHANNEL_PROBE", "CHANNEL_ACK" -> 2
            "CHANNEL_FINAL", "CHANNEL_FINAL_ACK" -> 3
            "CHANNEL_READY", "CHANNEL_READY_ACK" -> 4
            else -> null
        }

        const val MAX_ATTEMPTS = 3
        const val RETRY_DELAY_MS = 4_500L
        const val STEP_TIMEOUT_MS = 30_000L
        // Worst case uses the 6-second TDD grant budget for each of three sends, plus retry gaps and final window.
        const val REQUIRED_MAX_EXCHANGE_MS =
            5L * (3L * AcousticTddTiming.GRANT_TIMEOUT_MS + 2L * RETRY_DELAY_MS + STEP_TIMEOUT_MS)
        const val SESSION_TIMEOUT_MS = 330_000L
    }
}
