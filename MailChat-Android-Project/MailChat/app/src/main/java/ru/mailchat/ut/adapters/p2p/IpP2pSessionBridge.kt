package ru.mailchat.ut.adapters.p2p

import ru.mailchat.app.McP2PDiagnostics

data class IpP2pSession(
    val sessionId: String,
    val peerNodeId: String,
    val peerAddress: String,
    val isPrimary: Boolean = true
)

/** The adapter sees authenticated sessions and opaque bytes, never MC message objects or keys. */
interface IpP2pSessionBridge {
    fun authenticatedSessions(): List<IpP2pSession>
    fun registerHandler(
        sessionId: String,
        handler: suspend (kind: String, messageId: String, payload: ByteArray) -> Boolean
    ): Boolean
    fun unregisterHandler(sessionId: String)
    suspend fun send(sessionId: String, kind: String, messageId: String, payload: ByteArray): Boolean
}

/** Thin bridge over the existing process-scoped P2P socket/session owner. */
class McP2pDiagnosticsBridge(
    private val diagnostics: McP2PDiagnostics
) : IpP2pSessionBridge {
    override fun authenticatedSessions(): List<IpP2pSession> =
        diagnostics.authenticatedDirectSessions().map {
            IpP2pSession(it.sessionId, it.peerNodeId, it.peerEmail, it.isPrimary)
        }

    override fun registerHandler(
        sessionId: String,
        handler: suspend (kind: String, messageId: String, payload: ByteArray) -> Boolean
    ): Boolean = diagnostics.registerUtFrameHandler(sessionId, handler)

    override fun unregisterHandler(sessionId: String) =
        diagnostics.unregisterUtFrameHandler(sessionId)

    override suspend fun send(
        sessionId: String,
        kind: String,
        messageId: String,
        payload: ByteArray
    ): Boolean = diagnostics.sendDirectDataFrame(sessionId, kind, messageId, payload)
}
