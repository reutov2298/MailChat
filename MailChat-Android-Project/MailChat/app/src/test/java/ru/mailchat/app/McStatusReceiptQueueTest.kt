package ru.mailchat.app

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class McStatusReceiptQueueTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun readReceiptSupersedesDeliveredAndQueueSurvivesRepositoryRecreation() {
        val first = McRepository(context)
        val delivered = McStatusReceipt("peer@example.com", "message-1", 1L, McStatusReceiptState.DELIVERED, 100L)
        val read = delivered.copy(state = McStatusReceiptState.READ, eventTimeMs = 200L)
        assertTrue(first.enqueueStatusReceipt(delivered))
        assertTrue(first.enqueueStatusReceipt(read))

        val restored = McRepository(context)
        assertEquals(listOf(read), restored.pendingStatusReceipts("peer@example.com"))
        assertEquals(0, restored.acknowledgeStatusReceipts(listOf(delivered)))
        assertEquals(listOf(read), restored.pendingStatusReceipts("peer@example.com"))
        assertEquals(1, restored.acknowledgeStatusReceipts(listOf(read)))
        assertTrue(restored.pendingStatusReceipts().isEmpty())
    }

    @Test
    fun onlyVisibleIncomingIdsAreMarkedRead() {
        val repository = McRepository(context)
        val first = McMessage(
            id = "visible-1", protocolMessageId = "visible-1", chatId = "peer@example.com",
            sender = "peer@example.com", recipient = "me@example.com", text = "one",
            incoming = true, sequence = 1L
        )
        val second = first.copy(id = "not-visible-2", protocolMessageId = "not-visible-2", text = "two", sequence = 2L)
        repository.save(listOf(McChat("peer@example.com", messages = listOf(first, second))))

        val newlyRead = repository.markMessagesRead("peer@example.com", setOf("visible-1"))
        assertEquals(listOf("visible-1"), newlyRead.map { it.id })
        assertEquals(1, repository.unreadCount("peer@example.com"))
        assertEquals(McStatusReceiptState.READ, repository.pendingStatusReceipts("peer@example.com").single().state)
    }
}
