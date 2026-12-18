package ru.mailchat.app

import android.content.Context
import ru.mailchat.ut.adapters.gmail.GmailMessageLifecycle
import ru.mailchat.ut.adapters.gmail.GmailUtEnvelopeSigner

/** MC-owned identity and signature provider for the existing Gmail message envelope. */
class McGmailUtEnvelopeSigner(context: Context) : GmailUtEnvelopeSigner {
    private val app = context.applicationContext
    private val identity = McIdentity(app)
    private val repository = McRepository(app)

    override fun senderEmail(): String = repository.myEmail().trim().lowercase(java.util.Locale.ROOT)
    override fun publicKey(): String = identity.publicKey()
    override fun sign(canonicalPayload: ByteArray): String =
        McCrypto.sign(identity.keyPair(), canonicalPayload)
}

/**
 * MC-side mailbox lifecycle callback. UT invokes it only after the frame is
 * durable in Inbox; MC then applies its existing label and History-ID semantics.
 */
class McGmailUtMessageLifecycle(
    context: Context,
    private val transport: GmailTransport
) : GmailMessageLifecycle {
    private val repository = McRepository(context.applicationContext)

    override suspend fun onPersisted(accessToken: String, gmailMessageIds: List<String>) {
        val ids = gmailMessageIds.distinct().filter(String::isNotBlank)
        if (ids.isEmpty()) return
        var labelId = transport.ensureMcLabel(accessToken)
        repository.setMcLabelId(labelId)
        ids.forEach { id ->
            try {
                labelId = transport.labelIncoming(accessToken, id, labelId)
                repository.setMcLabelId(labelId)
            } catch (error: GmailTransport.GmailApiException) {
                if (!GmailHistorySyncPolicy.isConfirmedDeletionStatus(error.statusCode)) throw error
            }
            repository.markProcessed(id)
            repository.removePendingHistoryIds(listOf(id))
            repository.removeDeferredUtTransportMessages(listOf(id))
            repository.removeDeferredUtTransportMessages(listOf(id))
        }
    }

    override suspend fun onSent(accessToken: String, gmailMessageId: String) {
        if (gmailMessageId.isNotBlank()) {
            repository.markProcessed(gmailMessageId)
            repository.markSelfSentImported(gmailMessageId)
            repository.removePendingHistoryIds(listOf(gmailMessageId))
            repository.removeDeferredUtTransportMessages(listOf(gmailMessageId))
            repository.removeDeferredUtTransportMessages(listOf(gmailMessageId))
        }
    }
}
