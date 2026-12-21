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

    /** Only the exact authenticated response for this peer/session/step completes the watchdog. */
    @Synchronized
    fun completeStep(peerNodeId: String, sessionId: String, receivedType: String): StepToken? {
        val active = step ?: return null
        if (active.peerNodeId != peerNodeId || active.sessionId != sessionId ||
            active.expectedType != receivedType
        ) return null
        step = null
        return active
    }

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
        const val MAX_ATTEMPTS = 3
        const val RETRY_DELAY_MS = 4_500L
        const val STEP_TIMEOUT_MS = 30_000L
        // Five stop-and-wait steps: (two retry gaps + a full final response window) each.
        const val REQUIRED_MAX_EXCHANGE_MS =
            5L * ((MAX_ATTEMPTS - 1L) * RETRY_DELAY_MS + STEP_TIMEOUT_MS)
        const val SESSION_TIMEOUT_MS = 240_000L
    }
}
