package ru.mailchat.ut.adapters.audio

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticPacketDispatchQueueTest {
    @Test fun responseHandlerSurvivesCancellationOfAudioReceiveJob() = runBlocking {
        val handled = CompletableDeferred<Int>()
        val queue = AcousticPacketDispatchQueue<Int>(
            scope = this,
            onFailure = { throw AssertionError(it) },
            handler = { packet ->
                // Mirrors TX pausing AudioRecord: the receive job is cancelled,
                // but packet processing is running in this independent worker.
                receiveJob.cancelAndJoin()
                handled.complete(packet)
            }
        )
        receiveJob = launch {
            assertTrue(queue.offer(42))
            kotlinx.coroutines.awaitCancellation()
        }

        assertEquals(42, handled.await())
        assertTrue(receiveJob.isCancelled)
        queue.shutdown()
    }

    @Test fun packetsAreProcessedInOrderAndWorkerContinuesAfterHandlerFailure() = runBlocking {
        val received = mutableListOf<Int>()
        val failures = mutableListOf<Int>()
        val queue = AcousticPacketDispatchQueue<Int>(
            scope = this,
            onFailure = { failures += (it.message ?: "").toInt() },
            handler = { packet ->
                if (packet == 2) error("2")
                received += packet
            }
        )
        assertTrue(queue.offer(1))
        assertTrue(queue.offer(2))
        assertTrue(queue.offer(3))
        while (received.size < 2 || failures.isEmpty()) kotlinx.coroutines.yield()
        assertEquals(listOf(1, 3), received)
        assertEquals(listOf(2), failures)
        queue.shutdown()
    }

    private lateinit var receiveJob: kotlinx.coroutines.Job
}
