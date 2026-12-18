package ru.mailchat.ut.adapters.gmail

import ru.mailchat.app.GmailTransport
import ru.mailchat.ut.api.AdapterAcknowledgementLevel
import ru.mailchat.ut.api.UtFrame

/** Narrow provider boundary, kept injectable for deterministic adapter contract tests. */
interface GmailUtGateway {
    fun profile(token: String): GmailTransport.Profile
    fun history(token: String, cursor: String): GmailTransport.HistoryChanges
    fun list(token: String, query: String, max: Int): List<GmailTransport.RemoteMessage>
    fun getMessages(token: String, ids: List<String>): List<GmailTransport.RemoteMessage>
    fun ensureUtLabel(token: String): String
    fun labelIncoming(token: String, messageId: String, labelId: String): String
    fun sendFrame(token: String, to: String, frame: UtFrame): String
    fun sendReceipt(
        token: String,
        to: String,
        senderNodeId: String,
        recipientNodeId: String,
        frameId: String,
        level: AdapterAcknowledgementLevel
    ): String
}

class GmailTransportUtGateway(
    private val transport: GmailTransport = GmailTransport()
) : GmailUtGateway {
    override fun profile(token: String) = transport.profile(token)
    override fun history(token: String, cursor: String) = transport.history(token, cursor)
    override fun list(token: String, query: String, max: Int) = transport.list(token, query, max)
    override fun getMessages(token: String, ids: List<String>) = transport.getMessages(token, ids)
    override fun ensureUtLabel(token: String) = transport.ensureUtLabel(token)
    override fun labelIncoming(token: String, messageId: String, labelId: String): String =
        transport.labelUtIncoming(token, messageId, labelId)
    override fun sendFrame(token: String, to: String, frame: UtFrame) =
        transport.sendUtFrame(token, to, frame)
    override fun sendReceipt(
        token: String,
        to: String,
        senderNodeId: String,
        recipientNodeId: String,
        frameId: String,
        level: AdapterAcknowledgementLevel
    ) = transport.sendUtReceipt(token, to, senderNodeId, recipientNodeId, frameId, level)
}
