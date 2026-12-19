package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GmailTransportServicePresentationTest {
    @Test
    fun utFrameBodyStartsWithHumanReadablePurposeInsteadOfBase64Payload() {
        val body = GmailTransport.visibleBody("ut_frame", "eyJmcmFtZSI6Im1hY2hpbmUifQ")
        assertTrue(body.startsWith("MC / UT — СЛУЖЕБНОЕ ПИСЬМО"))
        assertTrue(body.contains("Тип: кадр передачи данных."))
        assertTrue(body.contains("Назначение:"))
        assertTrue(!body.contains("eyJmcmFtZSI"))
    }

    @Test
    fun utReceiptBodyExplainsWhyTheReceiptWasSent() {
        val body = GmailTransport.visibleBody("ut_receipt", "{\"frameId\":\"abc\"}")
        assertTrue(body.startsWith("MC / UT — СЛУЖЕБНОЕ ПИСЬМО"))
        assertTrue(body.contains("Тип: подтверждение получения."))
        assertTrue(body.contains("получила и обработала транспортные данные"))
        assertTrue(!body.contains("frameId"))
    }

    @Test
    fun quotaExceeded403IsRecognizedFromGoogleQuotaDescription() {
        val body = "Quota exceeded for quota metric 'Total Query Cost' and limit 'Units per minute per user'"
        assertTrue(GmailTransport.isQuotaRateLimitResponse(403, body))
    }

    @Test
    fun quotaClassifierDoesNotTreatPermission403AsRateLimit() {
        assertTrue(!GmailTransport.isQuotaRateLimitResponse(403, "insufficientPermissions"))
        assertTrue(!GmailTransport.isQuotaRateLimitResponse(403, "forbidden"))
    }

    @Test
    fun quotaBackoffIsExponentialAndHonorsRetryAfter() {
        assertEquals(60_000L, GmailTransport.quotaBackoffDelayMs(0))
        assertEquals(120_000L, GmailTransport.quotaBackoffDelayMs(1))
        assertEquals(300_000L, GmailTransport.quotaBackoffDelayMs(0, 300L))
        assertEquals(6L * 60L * 60L * 1000L, GmailTransport.quotaBackoffDelayMs(16))
    }

    @Test
    fun ordinaryUserMessageBodyIsPreservedExactly() {
        val message = "Привет!\nКак дела?"
        assertEquals(message, GmailTransport.visibleBody("text", message))
    }

    @Test
    fun utFrameMimePayloadRoundTripsAsBinaryWithoutChangingSignedWireText() {
        val originalWireText = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(byteArrayOf(0, 1, 2, 3, 10, 13, -1))
        val attachment = GmailTransport.encodeUtAttachmentPayload("ut_frame", originalWireText)
        assertTrue(!attachment.contentEquals(originalWireText.toByteArray(Charsets.UTF_8)))
        assertEquals(
            originalWireText,
            GmailTransport.decodeUtAttachmentPayload("ut_frame", attachment)
        )
    }

    @Test
    fun utPayloadUsesTheSameTypedFrameMimeContractAsUtFrame() {
        val wireText = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(byteArrayOf(9, 8, 7, 0, -1))
        assertEquals("application/vnd.mc.ut-frame", GmailTransport.expectedUtMimeType("ut_payload"))
        assertTrue(GmailTransport.isUtFrameMessageType("ut_payload"))
        assertEquals(
            GmailTransport.encodeUtAttachmentPayload("ut_frame", wireText).toList(),
            GmailTransport.encodeUtAttachmentPayload("ut_payload", wireText).toList()
        )
        val bytes = GmailTransport.encodeUtAttachmentPayload("ut_payload", wireText)
        assertEquals(wireText, GmailTransport.decodeUtAttachmentPayload("ut_payload", bytes))
        assertTrue(GmailTransport.visibleBody("ut_payload", wireText).contains("Тип: кадр передачи данных."))
    }

    @Test
    fun legacyUtFrameWithoutMimePartCanBeRecoveredFromSignedTextHeaderContract() {
        // The receive parser keeps the old X-MC-Text-Base64 representation as a
        // compatibility path; this test protects the shared frame wire encoding.
        val wireText = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("signed-ut-wire".toByteArray(Charsets.UTF_8))
        val recovered = GmailTransport.decodeLegacyUtPayloadFromHeader(wireText)
        assertEquals("signed-ut-wire", recovered)
        assertEquals("application/vnd.mc.ut-frame", GmailTransport.expectedUtMimeType("ut_frame"))
    }

    @Test
    fun utReceiptMimePayloadRoundTripsUtf8Json() {
        val original = """{"senderNodeId":"a","recipientNodeId":"b","frameId":"f","level":"PEER_UT_RECEIVED"}"""
        val attachment = GmailTransport.encodeUtAttachmentPayload("ut_receipt", original)
        assertEquals(original, GmailTransport.decodeUtAttachmentPayload("ut_receipt", attachment))
    }

    @Test(expected = IllegalArgumentException::class)
    fun unknownUtServiceMimeTypeIsRejected() {
        GmailTransport.encodeUtAttachmentPayload("unknown", "payload")
    }

    @Test
    fun unencryptedUserTextAppearsAfterTheUtServiceExplanation() {
        val message = "Привет!\nКак дела?"
        val body = GmailTransport.visibleBody("ut_frame", "wire-payload", message)
        assertTrue(body.startsWith("MC / UT — СЛУЖЕБНОЕ ПИСЬМО"))
        assertTrue(body.indexOf("Назначение:") < body.indexOf("Содержимое сообщения"))
        assertTrue(body.endsWith(message))
        assertTrue(body.contains("шифрование MC выключено"))
    }

    @Test
    fun encryptedMessageDoesNotAddPlaintextPresentationToServiceMail() {
        val body = GmailTransport.visibleBody("ut_frame", "wire-payload", null)
        assertTrue(body.startsWith("MC / UT — СЛУЖЕБНОЕ ПИСЬМО"))
        assertTrue(!body.contains("Содержимое сообщения"))
    }

    @Test
    fun directGmailBodyOmitsTechnicalBlockWhenSettingIsOff() {
        val body = GmailTransport.directMessageBody("Привет", listOf("X-MC-Message-ID: abc"), false)
        assertEquals("Привет\r\n", body)
        assertTrue(!body.contains("BEGIN MC DATA"))
    }

    @Test
    fun directGmailBodyRestoresHistoricalTechnicalBlockWhenSettingIsOn() {
        val body = GmailTransport.directMessageBody("Привет", listOf("X-MC-Message-ID: abc"), true)
        assertEquals(
            "Привет\r\n-----BEGIN MC DATA-----\r\nX-MC-Message-ID: abc\r\n-----END MC DATA-----\r\n",
            body
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun directGmailTransportRejectsUtFrameEmails() {
        GmailTransport().send(
            token = "unused",
            from = "a@example.com",
            to = "b@example.com",
            text = "frame",
            chatId = "chat",
            publicKey = "key",
            messageType = "ut_frame"
        ) { "signature" }
    }

    @Test(expected = IllegalArgumentException::class)
    fun directGmailTransportRejectsPeerReceiptEmails() {
        GmailTransport().send(
            token = "unused",
            from = "a@example.com",
            to = "b@example.com",
            text = "receipt",
            chatId = "chat",
            publicKey = "key",
            messageType = "ut_receipt"
        ) { "signature" }
    }
}
