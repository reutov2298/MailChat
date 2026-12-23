package ru.mailchat.ut.adapters.audio

import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Atomically arbitrates admission of ordinary sends against the mandatory
 * response to an authenticated TDD-POLL.
 *
 * A send is counted before it can queue behind the physical turn mutex. Thus a
 * POLL either observes that send and grants it, or reserves the ACK first and
 * makes later sends wait until that ACK has completed.
 */
internal class AcousticTddAdmissionGate {
    internal class SendReservation internal constructor(
        internal val ackToWaitFor: AckReservation?
    ) {
        internal val completed = AtomicBoolean(false)
    }

    internal class AckReservation internal constructor(
        internal val released: CompletableDeferred<Unit> = CompletableDeferred()
    )

    internal sealed interface PollDecision {
        data object GrantPendingSend : PollDecision
        data class ReserveAck(val reservation: AckReservation) : PollDecision
        data object AckAlreadyReserved : PollDecision
    }

    private val lock = Any()
    private var pendingSends = 0
    private var reservedAck: AckReservation? = null

    val pendingSendCount: Int
        get() = synchronized(lock) { pendingSends }

    fun registerSend(): SendReservation = synchronized(lock) {
        pendingSends += 1
        SendReservation(reservedAck)
    }

    suspend fun awaitAckTurn(reservation: SendReservation) {
        reservation.ackToWaitFor?.released?.await()
    }

    fun completeSend(reservation: SendReservation) {
        if (!reservation.completed.compareAndSet(false, true)) return
        synchronized(lock) {
            check(pendingSends > 0) { "TDD send admission underflow" }
            pendingSends -= 1
        }
    }

    fun reservePollResponse(): PollDecision = synchronized(lock) {
        if (pendingSends > 0) {
            PollDecision.GrantPendingSend
        } else if (reservedAck != null) {
            PollDecision.AckAlreadyReserved
        } else {
            val reservation = AckReservation()
            reservedAck = reservation
            PollDecision.ReserveAck(reservation)
        }
    }

    fun releaseAck(reservation: AckReservation) {
        val released = synchronized(lock) {
            if (reservedAck !== reservation) {
                false
            } else {
                reservedAck = null
                true
            }
        }
        if (released) reservation.released.complete(Unit)
    }
}
