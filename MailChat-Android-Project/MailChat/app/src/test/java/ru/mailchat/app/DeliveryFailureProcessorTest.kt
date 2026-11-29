package ru.mailchat.app

import org.junit.Assert.*
import org.junit.Test

class DeliveryFailureProcessorTest {
    @Test fun parsesPermanentUnknownRecipientDsn() {
        val failure = DeliveryFailureProcessor.parse(
            """
            Final-Recipient: rfc822; missing@example.com
            Action: failed
            Status: 5.1.1
            Diagnostic-Code: smtp; 550 5.1.1 User unknown
            """.trimIndent(),
            "<mc-original-123@example.local>"
        )
        assertNotNull(failure)
        assertEquals("mc-original-123@example.local", failure!!.originalMessageId)
        assertEquals("missing@example.com", failure.recipient)
        assertTrue(DeliveryFailureProcessor.isNonexistentRecipient(failure))
    }

    @Test fun acceptsOriginalMessageIdFromReport() {
        val failure = DeliveryFailureProcessor.parse(
            """
            Final-Recipient: rfc822; missing@example.com
            Action: failed
            Status: 5.1.1
            Original-Message-ID: <from-report@example.local>
            """.trimIndent(),
            "<different@example.local>"
        )
        assertEquals("from-report@example.local", failure?.originalMessageId)
    }

    @Test fun doesNotClassifyTemporaryFailure() {
        val failure = DeliveryFailureProcessor.parse(
            """
            Final-Recipient: rfc822; user@example.com
            Action: delayed
            Status: 4.2.2
            Diagnostic-Code: smtp; mailbox temporarily unavailable
            """.trimIndent(),
            "<original@example.local>"
        )
        assertNull(failure)
    }

    @Test fun doesNotTreatMailboxFullAsNonexistent() {
        val failure = DeliveryFailureProcessor.parse(
            """
            Final-Recipient: rfc822; user@example.com
            Action: failed
            Status: 5.2.2
            Diagnostic-Code: smtp; 550 mailbox full
            """.trimIndent(),
            "<original@example.local>"
        )
        assertNotNull(failure)
        assertFalse(DeliveryFailureProcessor.isNonexistentRecipient(failure!!))
    }

    @Test fun doesNotParseWithoutOriginalMessageIdOrRecipient() {
        assertNull(
            DeliveryFailureProcessor.parse(
                "Action: failed\nStatus: 5.1.1\nFinal-Recipient: rfc822; user@example.com",
                ""
            )
        )
        assertNull(
            DeliveryFailureProcessor.parse(
                "Action: failed\nStatus: 5.1.1",
                "<original@example.local>"
            )
        )
    }

    @Test fun requiresExactOutgoingMessageAndRecipientMapping() {
        val failure = DeliveryFailureProcessor.Failure(
            "original@example.local", "user@example.com", "failed", "5.1.1", ""
        )
        val exact = DeliveryFailureProcessor.OutgoingReference(
            "<original@example.local>", "USER@example.com", "mc-message-id", 2L
        )
        assertTrue(DeliveryFailureProcessor.matches(failure, exact))
        assertFalse(DeliveryFailureProcessor.matches(
            failure, exact.copy(originalMessageId = "<another@example.local>")
        ))
        assertFalse(DeliveryFailureProcessor.matches(
            failure, exact.copy(recipient = "other@example.com")
        ))
        assertFalse(DeliveryFailureProcessor.matches(
            failure, exact.copy(version = 0L)
        ))
    }

    @Test fun duplicateFailureIsIdempotent() {
        assertFalse(DeliveryFailureProcessor.shouldApply(
            DeliveryState.FAILED, "RECIPIENT_NOT_FOUND"
        ))
        assertTrue(DeliveryFailureProcessor.shouldApply(
            DeliveryState.SENT_TO_GMAIL, ""
        ))
    }

    @Test fun requiresStrictMessageIdAndMailbox() {
        assertNull(DeliveryFailureProcessor.parse(
            "Final-Recipient: rfc822; not-an-email\nAction: failed\nStatus: 5.1.1",
            "<original@example.local>"
        ))
    }
}
