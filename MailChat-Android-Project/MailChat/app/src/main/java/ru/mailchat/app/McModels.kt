package ru.mailchat.app

import java.util.UUID

enum class DeliveryState { QUEUED, SENDING, SENT, SENT_TO_GMAIL, PEER_UT_RECEIVED, DELIVERED, READ, FAILED }

enum class McStatusReceiptState { DELIVERED, READ }

data class McStatusReceipt(
    /** Local conversation key; omitted from the wire envelope and reconstructed from its sender. */
    val chatEmail: String,
    val messageId: String,
    val messageVersion: Long,
    val state: McStatusReceiptState,
    val eventTimeMs: Long
) {
    fun stableKey(): String =
        "${chatEmail.trim().lowercase(java.util.Locale.ROOT)}|$messageId|$messageVersion"
}

enum class DeliveryStateUpdateResult { APPLIED, STALE, REJECTED, NOT_FOUND }

data class McMessage(
    val id: String = UUID.randomUUID().toString(),
    val chatId: String,
    val sender: String,
    val recipient: String,
    val text: String,
    val timestamp: Long = System.currentTimeMillis() / 1000,
    val incoming: Boolean,
    val state: DeliveryState = DeliveryState.QUEUED,
    val recoveredFromSpam: Boolean = false,
    val sequence: Long = 0L,
    val version: Long = 1L,
    val deleted: Boolean = false,
    // Stable chronological position; timestamp may change when an existing message is edited.
    val orderTimestamp: Long = timestamp,
    val isProcessingError: Boolean = false,
    val errorCode: String = "",
    val errorReason: String = "",
    val errorDiagnostics: String = "",
    val gmailId: String = "",
    // Shared protocol identity for linked outgoing/incoming local copies of a self-send.
    val protocolMessageId: String = id,
    // Actual transport used for this specific message version; empty means legacy/unknown.
    val transport: String = "",
    // Public key observed in a verified inbound MC message; untrusted until explicitly confirmed.
    val senderPublicKey: String = "",
    // Last accepted delivery-state event time; prevents delayed events rolling status backwards.
    val statusUpdatedAtMs: Long = 0L
) {
    fun supportDiagnosticText(): String = buildList {
        add("MC: ошибка обработки входящего сообщения")
        add("Код: ${errorCode.ifBlank { "MC_MESSAGE_REJECTED" }}")
        if (errorReason.isNotBlank()) add("Причина: $errorReason")
        if (gmailId.isNotBlank()) add("Gmail ID: $gmailId")
        if (errorDiagnostics.isNotBlank()) {
            add("")
            add("Техническая диагностика:")
            add(errorDiagnostics)
        }
    }.joinToString("\n")
}

data class McChat(
    val email: String,
    val title: String = email,
    val messages: List<McMessage> = emptyList(),
    val nameManuallySet: Boolean = false,
    val senderName: String? = null,
    val avatarUrl: String? = null
)
