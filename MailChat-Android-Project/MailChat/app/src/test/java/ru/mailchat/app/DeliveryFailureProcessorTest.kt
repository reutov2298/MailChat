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
            DeliveryState.SENT, ""
        ))
        assertFalse(DeliveryFailureProcessor.shouldApply(
            DeliveryState.DELIVERED, ""
        ))
        assertFalse(DeliveryFailureProcessor.shouldApply(
            DeliveryState.READ, ""
        ))
    }

    @Test fun requiresStrictMessageIdAndMailbox() {
        assertNull(DeliveryFailureProcessor.parse(
            "Final-Recipient: rfc822; not-an-email\nAction: failed\nStatus: 5.1.1",
            "<original@example.local>"
        ))
    }

    @Test fun parsesGmailHumanReadableFailureNotification() {
        val failure = DeliveryFailureProcessor.parse(
            """
            Delivery Status Notification (Failure)
            Your message wasn't delivered to missing@example.com because the address couldn't be found.
            550 5.1.1 The email account that you tried to reach does not exist.
            """.trimIndent(),
            "<original-human-readable@example.local>"
        )
        assertNotNull(failure)
        assertEquals("missing@example.com", failure!!.recipient)
        assertEquals("5.1.1", failure.status)
        assertTrue(DeliveryFailureProcessor.isNonexistentRecipient(failure))
    }

    @Test fun parsesFoldedDsnFields() {
        val failure = DeliveryFailureProcessor.parse(
            "Final-Recipient: rfc822; missing@example.com\r\n" +
                "Action: failed\r\nStatus: 5.1.1\r\n" +
                "Diagnostic-Code: smtp; 550 5.1.1\r\n User unknown",
            "<folded@example.local>"
        )
        assertNotNull(failure)
        assertTrue(DeliveryFailureProcessor.isNonexistentRecipient(failure!!))
    }

    @Test fun doesNotInferRecipientWhenHumanReadableBounceContainsSeveralAddresses() {
        val failure = DeliveryFailureProcessor.parse(
            """
            Delivery Status Notification (Failure)
            Your message wasn't delivered. Contact sender@example.com or recipient@example.com.
            550 5.1.1 User unknown
            """.trimIndent(),
            "<original@example.local>"
        )
        assertNull(failure)
    }
}
