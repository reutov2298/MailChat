package ru.mailchat.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingUtMessageOrderingTest {
    @Test
    fun publishesMessageBeforeP2pAndAcknowledgesOnlyAfterBothFinish() = runBlocking {
        val events = mutableListOf<String>()
        val signalStarted = CompletableDeferred<Unit>()
        val allowSignalToFinish = CompletableDeferred<Unit>()

        val processing = async {
            processIncomingUtMessageBeforeSignal(
                importAndPublish = {
                    events += "message-published"
                    true
                },
                processSignal = {
                    events += "p2p-started"
                    signalStarted.complete(Unit)
                    allowSignalToFinish.await()
                    events += "p2p-finished"
                },
                finalize = {
                    events += "gmail-finalized"
                    true
                },
                acknowledge = {
                    events += "inbox-acknowledged"
                }
            )
        }

        signalStarted.await()
        assertTrue(events.indexOf("message-published") < events.indexOf("p2p-started"))
        assertTrue(events.contains("gmail-finalized"))
        assertFalse(events.contains("inbox-acknowledged"))

        allowSignalToFinish.complete(Unit)
        val result = processing.await()
        assertTrue(result.imported)
        assertTrue(result.acknowledged)
        assertTrue(events.indexOf("p2p-finished") < events.indexOf("inbox-acknowledged"))
    }

    @Test
    fun leavesDurableInboxUnacknowledgedWhenGmailFinalizationFails() = runBlocking {
        val events = mutableListOf<String>()
        val result = processIncomingUtMessageBeforeSignal(
            importAndPublish = {
                events += "message-published"
                "message-id"
            },
            processSignal = { events += "p2p-processed" },
            finalize = {
                events += "gmail-finalize-failed"
                false
            },
            acknowledge = { events += "inbox-acknowledged" }
        )

        assertEquals("message-id", result.imported)
        assertFalse(result.acknowledged)
        assertTrue(events.contains("p2p-processed"))
        assertFalse(events.contains("inbox-acknowledged"))
    }
}
