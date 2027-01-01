package ru.mailchat.ut.adapters.gmail

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.mailchat.app.GmailTransport
import ru.mailchat.app.McCrypto
import ru.mailchat.app.McMessage
import ru.mailchat.app.McUtApplicationCodec
import ru.mailchat.app.McUtNodeIdentity
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.AdapterEvent
import ru.mailchat.ut.api.AdapterSendResult
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.UtFrame
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.UUID

/** Two independent phone identities exchanging real MC-signed payloads through the Gmail UT wire codec. */
class GmailTwoPhoneSimulationTest {
    private data class VirtualMail(
        val id: String,
        val from: String,
        val to: String,
        val senderNodeId: String,
        val transferId: TransferId,
        val createdAtMs: Long,
        val signedTransportText: String
    )

    private class VirtualMailbox(
        private val emailByNode: Map<String, String>
    ) : GmailUtGateway {
        private val mails = mutableListOf<VirtualMail>()
        private var totalSent = 0

        override fun sendFrame(token: String, to: String, frame: UtFrame): String {
            assertEquals("virtual-gmail-token", token)
            val from = emailByNode[frame.senderNodeId] ?: error("Unknown virtual sender node")
            val signedTransportText = GmailTransportUtGateway.signedTransportTextFor(frame)
            val mimeAttachment = GmailTransport.encodeUtAttachmentPayload("ut_payload", signedTransportText)
            val receivedSignedText = GmailTransport.decodeUtAttachmentPayload("ut_payload", mimeAttachment)
            val id = "virtual-gmail-" + (mails.size + 1)
            mails += VirtualMail(id, from, to, frame.senderNodeId, frame.transferId, frame.createdAtMs, receivedSignedText)
            totalSent++
            return id
        }

        fun takeFor(address: String): VirtualMail {
            val index = mails.indexOfFirst { it.to.equals(address, true) }
            check(index >= 0) { "No virtual Gmail message addressed to $address" }
            return mails.removeAt(index)
        }

        fun sentCount(): Int = totalSent

        override fun profile(token: String) = GmailTransport.Profile("virtual@example.com", "history-1")
        override fun ownProfile(token: String) = GmailTransport.OwnProfile("Virtual phone", null)
        override fun ensureMcLabel(token: String) = "MC_LABEL"
        override fun history(token: String, startHistoryId: String) =
            GmailTransport.HistoryChanges(startHistoryId, emptyList())
        override fun getMessages(token: String, ids: List<String>) = emptyList<GmailTransport.RemoteMessage>()
        override fun getMessageMetadata(
            token: String,
            id: String,
            requestedHeaders: List<String>
        ): GmailTransport.RemoteMetadata = error("Not used by the virtual-phone test")
        override fun list(token: String, query: String, max: Int, excludeIds: Set<String>) =
            emptyList<GmailTransport.RemoteMessage>()
        override fun labelIncoming(token: String, messageId: String, labelId: String) = labelId
        override fun quotaCooldownRemainingMs() = 0L
        override fun configureDiagnostics(
            onRequestStarted: () -> Unit,
            onServerRequest: (String) -> Unit,
            onDiagnostic: (String) -> Unit
        ) = Unit
    }

    private class Tokens : GmailAccessTokenProvider {
        override suspend fun accessToken(forceRefresh: Boolean) = "virtual-gmail-token"
    }

    private data class Phone(
        val email: String,
        val keys: KeyPair,
        val publicKey: String,
        val nodeId: String,
        val adapter: GmailAdapter
    )

    private fun phone(
        email: String,
        keys: KeyPair,
        peerEmail: String,
        peerNodeId: String,
        mailbox: VirtualMailbox
    ): Phone {
        val publicKey = Base64.getEncoder().encodeToString(keys.public.encoded)
        val nodeId = McUtNodeIdentity.fromPublicKey(publicKey)
        val adapter = GmailAdapter(
            localNodeId = nodeId,
            tokenProvider = Tokens(),
            gateway = mailbox,
            peerIdentityResolver = GmailPeerIdentityResolver { address ->
                if (address.equals(peerEmail, true)) peerNodeId else null
            }
        )
        return Phone(email, keys, publicKey, nodeId, adapter)
    }

    private suspend fun exchange(
        sender: Phone,
        receiver: Phone,
        mailbox: VirtualMailbox,
        text: String,
        sequence: Long,
        messageType: String = "text",
        p2pSignal: String? = null
    ) {
        val nowMs = System.currentTimeMillis()
        val messageId = UUID.randomUUID().toString()
        val message = McMessage(
            id = "local-" + messageId,
            chatId = receiver.email,
            sender = sender.email,
            recipient = receiver.email,
            text = text,
            timestamp = nowMs / 1000L,
            incoming = false,
            sequence = sequence,
            version = if (messageType == "text") 1L else 2L,
            protocolMessageId = messageId
        )
        val payload = McUtApplicationCodec.encode(
            message = message,
            sender = sender.email,
            recipient = receiver.email,
            senderPublicKey = sender.publicKey,
            senderId = "android-virtual-" + sender.email.substringBefore("@"),
            senderName = sender.email.substringBefore("@"),
            senderAvatarUrl = "",
            messageTypeOverride = messageType.takeUnless { it == "text" },
            p2pSignal = p2pSignal
        ) { bytes -> McCrypto.sign(sender.keys, bytes) }
        val transferId = McUtApplicationCodec.transferIdFor(message, messageType.takeUnless { it == "text" })
        val frame = UtFrame(
            protocolVersion = 1,
            transferId = transferId,
            frameId = transferId.value + "-0000",
            senderNodeId = sender.nodeId,
            recipientNodeId = receiver.nodeId,
            createdAtMs = nowMs,
            expiresAtMs = nowMs + 24L * 60L * 60L * 1000L,
            chunkIndex = 0,
            chunkCount = 1,
            payload = payload
        )
        val sent = sender.adapter.send(
            AdapterEndpoint(GmailAdapter.ADAPTER_ID, receiver.nodeId, receiver.email),
            frame
        )
        assertTrue("Gmail adapter did not accept the outgoing frame", sent is AdapterSendResult.Accepted)

        val mail = mailbox.takeFor(receiver.email)
        assertEquals(sender.email, mail.from)
        assertTrue(
            "Receiver rejected the verified Gmail payload",
            receiver.adapter.acceptVerifiedIncomingPayload(
                senderAddress = mail.from,
                senderNodeId = mail.senderNodeId,
                transferId = mail.transferId,
                createdAtMs = mail.createdAtMs,
                payload = mail.signedTransportText.toByteArray(Charsets.UTF_8),
                gmailMessageId = mail.id
            )
        )
        // SharedFlow retains the just-emitted frame until the virtual MC inbox collector reads it.
        val event = withTimeout(2_000L) {
            receiver.adapter.observeEvents().first { candidate ->
                (candidate as? AdapterEvent.IncomingFrame)?.frame?.transferId == transferId
            }
        } as AdapterEvent.IncomingFrame
        assertArrayEquals(payload, event.frame.payload)
        val imported = McUtApplicationCodec.decode(event.frame.payload, receiver.email, sender.publicKey)
        assertEquals(text, imported.text)
        assertEquals(sender.email, imported.sender)
        assertEquals(receiver.email, imported.recipient)
        assertEquals(messageType, imported.messageType)
        assertEquals(p2pSignal.orEmpty(), imported.p2pSignal)

        assertTrue(receiver.adapter.markIncomingPersisted(sender.nodeId, transferId))
        assertTrue(receiver.adapter.awaitDurablePersistence(sender.nodeId, transferId))
    }

    @Test
    fun twoVirtualPhonesPiggybackSignedP2pSignallingOnOrdinaryGmailMessages() = runBlocking {
        val generator = KeyPairGenerator.getInstance("Ed25519", McCrypto.provider)
        val keysA = generator.generateKeyPair()
        val keysB = generator.generateKeyPair()
        val publicA = Base64.getEncoder().encodeToString(keysA.public.encoded)
        val publicB = Base64.getEncoder().encodeToString(keysB.public.encoded)
        val nodeA = McUtNodeIdentity.fromPublicKey(publicA)
        val nodeB = McUtNodeIdentity.fromPublicKey(publicB)
        val mailbox = VirtualMailbox(mapOf(nodeA to "phone-a@example.com", nodeB to "phone-b@example.com"))
        val phoneA = phone("phone-a@example.com", keysA, "phone-b@example.com", nodeB, mailbox)
        val phoneB = phone("phone-b@example.com", keysB, "phone-a@example.com", nodeA, mailbox)

        val request = """{"kind":"request","sessionId":"virtual-session-a","createdAt":1,"candidates":{"ipv4":"192.0.2.1","udp4":41001}}"""
        val response = """{"kind":"response","sessionId":"virtual-session-a","createdAt":2,"candidates":{"ipv4":"192.0.2.2","udp4":41002}}"""
        exchange(
            phoneA, phoneB, mailbox, "Обычное сообщение A → B", 1L,
            p2pSignal = request
        )
        exchange(
            phoneB, phoneA, mailbox, "Обычный ответ B → A", 1L,
            p2pSignal = response
        )
        // Exactly two user messages produce exactly two Gmail emails.
        // No extra report-request/report-response emails are allowed.
        assertEquals(2, mailbox.sentCount())

        phoneA.adapter.shutdown()
        phoneB.adapter.shutdown()
    }

    @Test
    fun p2pSetupUsesImmediateGmailControlRepliesWithoutASecondUserMessage() = runBlocking {
        val generator = KeyPairGenerator.getInstance("Ed25519", McCrypto.provider)
        val keysA = generator.generateKeyPair()
        val keysB = generator.generateKeyPair()
        val publicA = Base64.getEncoder().encodeToString(keysA.public.encoded)
        val publicB = Base64.getEncoder().encodeToString(keysB.public.encoded)
        val nodeA = McUtNodeIdentity.fromPublicKey(publicA)
        val nodeB = McUtNodeIdentity.fromPublicKey(publicB)
        val mailbox = VirtualMailbox(mapOf(nodeA to "phone-a@example.com", nodeB to "phone-b@example.com"))
        val phoneA = phone("phone-a@example.com", keysA, "phone-b@example.com", nodeB, mailbox)
        val phoneB = phone("phone-b@example.com", keysB, "phone-a@example.com", nodeA, mailbox)

        val request = """{"kind":"request","sessionId":"virtual-session-no-user-reply","createdAt":1,"candidates":{"ipv4":"192.0.2.1","udp4":41001}}"""
        val response = """{"kind":"response","sessionId":"virtual-session-no-user-reply","createdAt":2,"candidates":{"ipv4":"192.0.2.2","udp4":41002}}"""
        val offer = """{"sessionId":"virtual-session-no-user-reply","offer":"signed-offer"}"""
        val handshakeResponse = """{"sessionId":"virtual-session-no-user-reply","response":"signed-response"}"""

        // A's first user message starts P2P. B sends the report response as a
        // standalone signed UT control email; no B-authored chat message is needed.
        exchange(phoneA, phoneB, mailbox, "Первое сообщение A → B", 1L, p2pSignal = request)
        exchange(phoneB, phoneA, mailbox, response, 1L, messageType = "p2p_report_response")
        exchange(phoneA, phoneB, mailbox, offer, 2L, messageType = "p2p_handshake_offer")
        exchange(phoneB, phoneA, mailbox, handshakeResponse, 2L, messageType = "p2p_handshake_response")

        assertEquals("All four signalling transfers must be delivered without a second user message", 4, mailbox.sentCount())
        phoneA.adapter.shutdown()
        phoneB.adapter.shutdown()
    }

    @Test
    fun twoVirtualPhonesExchangeSignedMessagesInBothDirections() = runBlocking {
        val generator = KeyPairGenerator.getInstance("Ed25519", McCrypto.provider)
        val keysA = generator.generateKeyPair()
        val keysB = generator.generateKeyPair()
        val publicA = Base64.getEncoder().encodeToString(keysA.public.encoded)
        val publicB = Base64.getEncoder().encodeToString(keysB.public.encoded)
        val nodeA = McUtNodeIdentity.fromPublicKey(publicA)
        val nodeB = McUtNodeIdentity.fromPublicKey(publicB)
        val mailbox = VirtualMailbox(mapOf(nodeA to "phone-a@example.com", nodeB to "phone-b@example.com"))
        val phoneA = phone("phone-a@example.com", keysA, "phone-b@example.com", nodeB, mailbox)
        val phoneB = phone("phone-b@example.com", keysB, "phone-a@example.com", nodeA, mailbox)

        exchange(phoneA, phoneB, mailbox, "Сообщение A → B", 1L)
        exchange(phoneB, phoneA, mailbox, "Ответ B → A", 1L)

        phoneA.adapter.shutdown()
        phoneB.adapter.shutdown()
    }
}
