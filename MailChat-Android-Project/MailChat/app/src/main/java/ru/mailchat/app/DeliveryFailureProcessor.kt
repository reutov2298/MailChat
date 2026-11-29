package ru.mailchat.app

/**
 * Parses RFC 3464 delivery-status notifications and classifies only definitive
 * unknown-recipient failures. This class has no Android/Gmail dependencies.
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
        val action = field(deliveryStatusText, "Action") ?: return null
        if (!action.equals("failed", ignoreCase = true)) return null

        val status = field(deliveryStatusText, "Status") ?: return null
        if (!status.matches(Regex("5\\.[0-9]{1,3}\\.[0-9]{1,3}"))) return null

        val recipientRaw = field(deliveryStatusText, "Final-Recipient")
            ?: field(deliveryStatusText, "Original-Recipient")
            ?: return null
        val recipient = recipientRaw.substringAfter(';', recipientRaw).trim()
            .trim('<', '>').substringAfterLast(':').trim()
        if (!recipient.contains('@') || recipient.any { it.isWhitespace() }) return null

        val originalFromReport = Regex(
            "(?im)^Original-Message-ID\\s*:\\s*(<[^>\\s]+>)"
        ).find(deliveryStatusText)?.groupValues?.get(1)
        val originalMessageId = normalizeMessageId(originalFromReport ?: embeddedMessageId)
            ?: return null

        val diagnostic = field(deliveryStatusText, "Diagnostic-Code").orEmpty()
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
            "invalid recipient address"
        )
        return failure.status.startsWith("5.1.") &&
            definitivePhrases.any(diagnostic::contains)
    }

    internal fun normalizeMessageId(value: String?): String? {
        val normalized = value?.trim()?.removePrefix("<")?.removeSuffix(">")?.trim()
            ?: return null
        if (normalized.isBlank() || normalized.length > 998 ||
            normalized.any { it.isWhitespace() || it == '<' || it == '>' || it == '\\r' || it == '\\n' }
        ) return null
        return normalized
    }

    private fun field(source: String, name: String): String? =
        Regex("(?im)^" + Regex.escape(name) + "\\s*:\\s*(.+?)\\s*$")
            .find(source)?.groupValues?.get(1)?.trim()
}
