package ru.mailchat.ut.adapters.gmail

import com.google.gson.Gson
import com.google.gson.JsonObject
import ru.mailchat.app.GmailTransport
import ru.mailchat.ut.api.AdapterAcknowledgementLevel
import ru.mailchat.ut.api.UtFrame
import java.nio.charset.StandardCharsets
import java.util.UUID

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
    suspend fun onPersisted(accessToken: String, gmailMessageIds: List<String>)

    /** Prevents the existing MC History importer from treating UT control mail as chat content. */
    suspend fun onSent(accessToken: String, gmailMessageId: String) = Unit
}

interface GmailUtGateway {
    fun sendFrame(token: String, to: String, frame: UtFrame): String
    fun sendReceipt(
        token: String,
        to: String,
        senderNodeId: String,
        recipientNodeId: String,
        frameId: String,
        level: AdapterAcknowledgementLevel,
        createdAtMs: Long
    ): String
}

/**
 * Thin UT adapter over the existing MC Gmail envelope, MC label and Gmail API.
 * It deliberately does not own a second mailbox query, history cursor or sync worker.
 */
class GmailTransportUtGateway(
    private val transport: GmailTransport,
    private val signer: GmailUtEnvelopeSigner
) : GmailUtGateway {
    override fun sendFrame(token: String, to: String, frame: UtFrame): String {
        require(frame.chunkCount == 1 && frame.chunkIndex == 0) {
            "Gmail accepts one complete MC message per email; UT fragmentation is disabled"
        }
        val payloadText = String(frame.payload, StandardCharsets.UTF_8)
        require(payloadText.toByteArray(StandardCharsets.UTF_8).contentEquals(frame.payload)) {
            "Gmail UT payload must be valid UTF-8 MC envelope data"
        }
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

    override fun sendReceipt(
        token: String,
        to: String,
        senderNodeId: String,
        recipientNodeId: String,
        frameId: String,
        level: AdapterAcknowledgementLevel,
        createdAtMs: Long
    ): String {
        require(level == AdapterAcknowledgementLevel.PEER_UT_RECEIVED && createdAtMs > 0L)
        val payload = JsonObject().apply {
            addProperty("senderNodeId", senderNodeId)
            addProperty("recipientNodeId", recipientNodeId)
            addProperty("frameId", frameId)
            addProperty("level", level.name)
            addProperty("createdAtMs", createdAtMs)
        }
        return sendEnvelope(
            token = token,
            to = to,
            text = Gson().toJson(payload),
            messageId = expectedReceiptMessageId(senderNodeId, recipientNodeId, frameId, level),
            sequence = createdAtMs,
            timestampSeconds = createdAtMs / 1000L,
            messageType = MESSAGE_TYPE_RECEIPT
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
        const val MESSAGE_TYPE_RECEIPT = "ut_receipt"

        fun expectedReceiptMessageId(
            senderNodeId: String,
            recipientNodeId: String,
            frameId: String,
            level: AdapterAcknowledgementLevel
        ): String = UUID.nameUUIDFromBytes(
            "ut-receipt:$senderNodeId:$recipientNodeId:$frameId:$level".toByteArray(StandardCharsets.UTF_8)
        ).toString()
        private val EMAIL_PATTERN = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    }
}
