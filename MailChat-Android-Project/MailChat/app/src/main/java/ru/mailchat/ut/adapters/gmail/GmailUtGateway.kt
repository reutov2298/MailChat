package ru.mailchat.ut.adapters.gmail

import ru.mailchat.app.GmailTransport
import ru.mailchat.ut.api.UtFrame

fun interface GmailPeerIdentityResolver {
    fun nodeIdForAddress(emailAddress: String): String?
}

/** MC-owned signing boundary. The transport receives signatures, never private-key material. */
interface GmailUtEnvelopeSigner {
    fun senderEmail(): String
    fun publicKey(): String
    fun sign(canonicalPayload: ByteArray): String
    fun showTechnicalInfo(): Boolean = false
}

/** Called only after UT has durably persisted the incoming frame in its Inbox. */
fun interface GmailMessageLifecycle {
    suspend fun onPersisted(gmailMessageIds: List<String>, mcLabelId: String)

    /**
     * Idempotent durable commit for one incoming UT transfer. Implementations should
     * record the transfer key in the same preference transaction as Gmail History IDs.
     */
    suspend fun onTransferPersisted(
        senderNodeId: String,
        transferId: String,
        gmailMessageIds: List<String>,
        mcLabelId: String
    ) = onPersisted(gmailMessageIds, mcLabelId)

    /** True when this transfer's Gmail IDs were already finalized before a process restart. */
    suspend fun isTransferPersisted(senderNodeId: String, transferId: String): Boolean = false

    /** Durable recovery metadata recorded before the incoming UT frame is exposed to Runtime. */
    suspend fun onTransferPending(
        senderNodeId: String,
        transferId: String,
        gmailMessageIds: List<String>
    ) = Unit

    suspend fun pendingMessageIds(senderNodeId: String, transferId: String): List<String> = emptyList()

    /** Prevents the existing MC History importer from treating UT control mail as chat content. */
    suspend fun onSent(gmailMessageId: String) = Unit
}

interface GmailUtGateway {
    fun sendFrame(token: String, to: String, frame: UtFrame): String
    fun profile(token: String): GmailTransport.Profile
    fun ownProfile(token: String): GmailTransport.OwnProfile
    fun ensureMcLabel(token: String): String
    fun history(token: String, startHistoryId: String): GmailTransport.HistoryChanges
    fun getMessages(token: String, ids: List<String>): List<GmailTransport.RemoteMessage>
    fun getMessageMetadata(
        token: String,
        id: String,
        requestedHeaders: List<String>
    ): GmailTransport.RemoteMetadata
    fun list(token: String, query: String, max: Int, excludeIds: Set<String>): List<GmailTransport.RemoteMessage>
    fun labelIncoming(token: String, messageId: String, labelId: String): String
    fun quotaCooldownRemainingMs(): Long
    fun configureDiagnostics(
        onRequestStarted: () -> Unit,
        onServerRequest: (String) -> Unit,
        onDiagnostic: (String) -> Unit
    )
}

/**
 * Thin UT adapter over the existing MC Gmail envelope, MC label and Gmail API.
 * It deliberately does not own a second mailbox query, history cursor or sync worker.
 */
class GmailTransportUtGateway(
    private val transport: GmailTransport,
    private val signer: GmailUtEnvelopeSigner
) : GmailUtGateway {
    override fun profile(token: String): GmailTransport.Profile = transport.profile(token)
    override fun ownProfile(token: String): GmailTransport.OwnProfile = transport.ownProfile(token)
    override fun ensureMcLabel(token: String): String = transport.ensureMcLabel(token)
    override fun history(token: String, startHistoryId: String): GmailTransport.HistoryChanges =
        transport.history(token, startHistoryId)
    override fun getMessages(token: String, ids: List<String>): List<GmailTransport.RemoteMessage> =
        transport.getMessages(token, ids)
    override fun getMessageMetadata(
        token: String,
        id: String,
        requestedHeaders: List<String>
    ): GmailTransport.RemoteMetadata = transport.getMessageMetadata(token, id, requestedHeaders)

    override fun list(
        token: String,
        query: String,
        max: Int,
        excludeIds: Set<String>
    ): List<GmailTransport.RemoteMessage> = transport.list(token, query, max, excludeIds)
    override fun labelIncoming(token: String, messageId: String, labelId: String): String =
        transport.labelIncoming(token, messageId, labelId)
    override fun quotaCooldownRemainingMs(): Long = GmailTransport.quotaCooldownRemainingMs()
    override fun configureDiagnostics(
        onRequestStarted: () -> Unit,
        onServerRequest: (String) -> Unit,
        onDiagnostic: (String) -> Unit
    ) {
        transport.onRequestStarted = onRequestStarted
        transport.onServerRequest = onServerRequest
        transport.onDiagnostic = onDiagnostic
    }

    override fun sendFrame(token: String, to: String, frame: UtFrame): String {
        require(frame.chunkCount == 1 && frame.chunkIndex == 0) {
            "Gmail accepts one complete MC message per email; UT fragmentation is disabled"
        }
        // Gmail's signed MC envelope carries the exact opaque frame bytes as URL-safe Base64.
        // GmailTransport decodes this text into the typed binary MIME attachment.
        val payloadText = signedTransportTextFor(frame)
        return sendEnvelope(
            token = token,
            to = to,
            text = payloadText,
            presentationText = frame.presentationText,
            messageId = frame.transferId.value,
            sequence = frame.createdAtMs,
            timestampSeconds = frame.createdAtMs / 1000L,
            messageType = MESSAGE_TYPE_PAYLOAD
        )
    }

    private fun sendEnvelope(
        token: String,
        to: String,
        text: String,
        presentationText: String? = null,
        messageId: String,
        sequence: Long,
        timestampSeconds: Long,
        messageType: String
    ): String {
        val sender = signer.senderEmail().trim().lowercase()
        require(sender.matches(EMAIL_PATTERN) && to.trim().matches(EMAIL_PATTERN))
        val result = transport.send(
            token = token,
            from = sender,
            to = to.trim().lowercase(),
            text = text,
            chatId = to.trim().lowercase(),
            publicKey = signer.publicKey(),
            messageId = messageId,
            sequence = sequence,
            messageVersion = 2L,
            messageType = messageType,
            messageTimestamp = timestampSeconds,
            showTechnicalInfo = signer.showTechnicalInfo(),
            presentationText = presentationText,
            sign = signer::sign
        )
        // Sent messages retain the existing MC label/query semantics.
        runCatching {
            val mcLabel = transport.ensureMcLabel(token)
            transport.labelSent(token, result.id, mcLabel)
        }
        return result.id
    }

    companion object {
        const val MESSAGE_TYPE_PAYLOAD = "ut_payload"
        const val MESSAGE_TYPE_FRAME = "ut_frame"
        internal fun signedTransportTextFor(frame: UtFrame): String =
            GmailTransport.encodeUtFramePayload(frame.payload)
        private val EMAIL_PATTERN = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    }
}
