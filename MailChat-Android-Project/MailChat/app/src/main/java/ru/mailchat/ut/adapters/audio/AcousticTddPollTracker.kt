package ru.mailchat.ut.adapters.audio

/**
 * Tracks the one POLL sequence currently owned by the acoustic MASTER.
 * begin() is called only while the adapter's TX mutex is held.
 */
internal class AcousticTddPollTracker {
    private var nextSequence = 0L
    private var awaiting: Long? = null

    @Synchronized
    fun begin(): Long {
        check(awaiting == null) { "A TDD POLL is already awaiting a response" }
        nextSequence += 1L
        awaiting = nextSequence
        return nextSequence
    }

    @Synchronized
    fun isAwaiting(sequence: Long): Boolean = awaiting == sequence

    @Synchronized
    fun awaitingSequence(): Long? = awaiting

    @Synchronized
    fun complete(sequence: Long) {
        if (awaiting == sequence) awaiting = null
    }

    @Synchronized
    fun reset() {
        awaiting = null
        nextSequence = 0L
    }
}
