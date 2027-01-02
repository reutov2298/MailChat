package ru.mailchat.app

/**
 * Parses RFC 3464 delivery-status notifications and classifies only definitive
 * unknown-recipient failures. Supports both structured DSN fields and the
 * human-readable body used by some Gmail delivery-failure notifications.
 */
internal object DeliveryFailureProcessor {
    data class Failure(
        val originalMessageId: String,
        val recipient: String,
        val action: String,
        val status: String,
        val diagnostic: String
    )

    fun parse(deliveryStatusText: String, embeddedMessageId: String): Failure? {
        if (deliveryStatusText.isBlank()) return null
        // RFC 3464 permits folded header fields.
        val source = deliveryStatusText.replace(Regex("\\r?\\n[ \\t]+"), " ")
        val actionField = field(source, "Action")
        val fallbackFailure = Regex(
            "(?is)(delivery status notification\\s*\\(failure\\)|undeliverable|delivery failure|message was not delivered|message wasn't delivered)"
        ).containsMatchIn(source)
        val action = actionField ?: if (fallbackFailure) "failed" else return null
        if (!action.equals("failed", ignoreCase = true)) return null

        val status = field(source, "Status")
            ?: Regex("(?i)\\b(5\\.[0-9]{1,3}\\.[0-9]{1,3})\\b").find(source)?.groupValues?.get(1)
            ?: return null

        val describedRecipient = Regex(
            "(?i)(?:wasn't delivered to|was not delivered to|couldn't be delivered to|could not be delivered to|delivery to)\\s*[:< ]*([A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,})"
        ).find(source)?.groupValues?.get(1)
        val recipientRaw = field(source, "Final-Recipient")
            ?: field(source, "Original-Recipient")
            ?: describedRecipient
            ?: extractUniqueEmail(source)
            ?: return null
        val recipient = recipientRaw.substringAfter(';', recipientRaw).trim()
            .trim('<', '>', '.', ',', ';', ':', ')', '(')
            .substringAfterLast(':').trim()
        if (!recipient.contains('@') || recipient.any { it.isWhitespace() }) return null

        val originalFromReport = Regex(
            "(?im)^Original-Message-ID\\s*:\\s*(<[^>\\s]+>)"
        ).find(source)?.groupValues?.get(1)
        val embeddedFromBody = Regex(
            "(?im)^Message-ID\\s*:\\s*(<[^>\\s]+>)"
        ).find(source)?.groupValues?.get(1)
        val originalMessageId = normalizeMessageId(
            originalFromReport ?: embeddedMessageId.takeIf { it.isNotBlank() } ?: embeddedFromBody
        ) ?: return null

        val diagnostic = field(source, "Diagnostic-Code")
            ?: source.take(3000)
        return Failure(originalMessageId, recipient, action, status, diagnostic)
    }

    data class OutgoingReference(
        val originalMessageId: String,
        val recipient: String,
        val messageId: String,
        val version: Long
    )

    fun matches(failure: Failure, reference: OutgoingReference): Boolean =
        normalizeMessageId(failure.originalMessageId)?.equals(
            normalizeMessageId(reference.originalMessageId), ignoreCase = true
        ) == true &&
            failure.recipient.trim().equals(reference.recipient.trim(), ignoreCase = true) &&
            reference.messageId.isNotBlank() && reference.version > 0L

    fun shouldApply(currentState: DeliveryState, currentErrorCode: String): Boolean =
        currentState !in setOf(DeliveryState.DELIVERED, DeliveryState.READ) &&
            !(currentState == DeliveryState.FAILED && currentErrorCode == "RECIPIENT_NOT_FOUND")

    fun isNonexistentRecipient(failure: Failure): Boolean {
        if (failure.status.equals("5.1.1", ignoreCase = true)) return true
        val diagnostic = failure.diagnostic.lowercase()
        val definitivePhrases = listOf(
            "user unknown",
            "unknown user",
            "no such user",
            "user does not exist",
            "mailbox does not exist",
            "mailbox not found",
            "recipient does not exist",
            "address does not exist",
            "address not found",
            "couldn't be found",
            "could not be found",
            "invalid recipient address"
        )
        return failure.status.startsWith("5.1.") &&
            definitivePhrases.any(diagnostic::contains)
    }

    internal fun normalizeMessageId(value: String?): String? {
        val normalized = value?.trim()?.removePrefix("<")?.removeSuffix(">")?.trim()
            ?: return null
        if (normalized.isBlank() || normalized.length > 998 ||
            normalized.any { it.isWhitespace() || it == '<' || it == '>' || it == '\r' || it == '\n' }
        ) return null
        return normalized
    }

    private fun extractUniqueEmail(source: String): String? {
        val emails = Regex("(?i)[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}")
            .findAll(source).map { it.value.trim().trimEnd('.', ',', ';', ')', '>') }
            .distinctBy { it.lowercase() }.toList()
        return emails.singleOrNull()
    }

    private fun field(source: String, name: String): String? =
        Regex("(?im)^" + Regex.escape(name) + "\\s*:\\s*(.+?)\\s*$")
            .find(source)?.groupValues?.get(1)?.trim()
}
