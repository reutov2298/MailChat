package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SelfSendIdentityTest {
    @Test
    fun legacyMessageDefaultsProtocolIdentityToLocalId() {
        val message = McMessage(
            id = "legacy-message",
            chatId = "me@example.com",
            sender = "me@example.com",
            recipient = "me@example.com",
            text = "test",
            incoming = false
        )
        assertEquals(message.id, message.protocolMessageId)
    }

    @Test
    fun selfSendCopiesHaveDistinctLocalIdsAndSharedProtocolIdentity() {
        val outgoing = McMessage(
            id = "outgoing-local",
            chatId = "me@example.com",
            sender = "me@example.com",
            recipient = "me@example.com",
            text = "test",
            incoming = false,
            protocolMessageId = "mc-protocol-123"
        )
        val incoming = outgoing.copy(
            id = "self-copy:gmail-456",
            incoming = true,
            state = DeliveryState.DELIVERED,
            gmailId = "gmail-456"
        )
        assertNotEquals(outgoing.id, incoming.id)
        assertEquals(outgoing.protocolMessageId, incoming.protocolMessageId)
        assertEquals(false, outgoing.incoming)
        assertEquals(true, incoming.incoming)
    }

    @Test
    fun copyingForEditPreservesSharedProtocolIdentity() {
        val original = McMessage(
            id = "self-copy:gmail-456",
            chatId = "me@example.com",
            sender = "me@example.com",
            recipient = "me@example.com",
            text = "before",
            incoming = true,
            protocolMessageId = "mc-protocol-123"
        )
        val edited = original.copy(text = "after", version = 2L)
        assertEquals("mc-protocol-123", edited.protocolMessageId)
        assertEquals("after", edited.text)
    }
}
