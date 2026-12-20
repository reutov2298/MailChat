package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticTddPollTrackerTest {
    @Test fun sequenceIsAssignedOnlyWhenPollTurnBegins() {
        val tracker = AcousticTddPollTracker()
        assertEquals(1L, tracker.begin())
        tracker.complete(1L)
        assertEquals(2L, tracker.begin())
    }

    @Test fun staleAckCannotCompleteTheNextPoll() {
        val tracker = AcousticTddPollTracker()
        val first = tracker.begin()
        tracker.complete(first)
        val second = tracker.begin()

        assertFalse(tracker.isAwaiting(first))
        assertTrue(tracker.isAwaiting(second))
        assertEquals(second, tracker.awaitingSequence())
    }

    @Test fun duplicateCompletionDoesNotClearCurrentPoll() {
        val tracker = AcousticTddPollTracker()
        val first = tracker.begin()
        tracker.complete(first)
        val second = tracker.begin()

        tracker.complete(first)

        assertTrue(tracker.isAwaiting(second))
    }

    @Test fun resetClearsPendingPollAndRestartsSequence() {
        val tracker = AcousticTddPollTracker()
        tracker.begin()
        tracker.reset()

        assertNull(tracker.awaitingSequence())
        assertEquals(1L, tracker.begin())
    }
}
