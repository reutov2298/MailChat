package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GmailTransportServicePresentationTest {
    @Test
    fun utFrameBodyStartsWithHumanReadablePurposeInsteadOfBase64Payload() {
        val body = GmailTransport.visibleBody("ut_payload", "eyJmcmFtZSI6Im1hY2hpbmUifQ")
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
    fun retryAfterAcceptsSecondsAndRfc1123Date() {
        val now = java.time.Instant.parse("2026-12-20T00:00:00Z").toEpochMilli()
        assertEquals(300L, GmailTransport.parseRetryAfterSeconds("300", now / 1000L))
        assertEquals(300L, GmailTransport.parseRetryAfterSeconds("Sun, 20 Dec 2026 00:05:00 GMT", now / 1000L))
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
    fun rawMcUtJsonPayloadRoundTripsThroughTypedGmailMimeAttachment() {
        val rawPayload = """{"schema":"mc-ut-message-v1","text":"Привет"}""".toByteArray(Charsets.UTF_8)
        val signedTransportText = GmailTransport.encodeUtFramePayload(rawPayload)
        val attachment = GmailTransport.encodeUtAttachmentPayload("ut_payload", signedTransportText)

        assertEquals(rawPayload.toList(), attachment.toList())
        val receivedSignedText = GmailTransport.decodeUtAttachmentPayload("ut_payload", attachment)
        assertEquals(rawPayload.toList(), GmailTransport.decodeUtFramePayload("ut_payload", receivedSignedText).toList())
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
    fun legacyUtReceiptMimePayloadCanStillBeDecodedAndIgnored() {
        val original = """{"frameId":"legacy-receipt","level":"PEER_UT_RECEIVED"}"""
        val bytes = original.toByteArray(Charsets.UTF_8)
        assertEquals("application/vnd.mc.ut-receipt", GmailTransport.expectedUtMimeType("ut_receipt"))
        assertEquals(original, GmailTransport.decodeUtAttachmentPayload("ut_receipt", bytes))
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
    fun utPayloadBodyShowsTechnicalBlockOnlyWhenSettingIsEnabled() {
        val technical = listOf("X-MC-Message-ID: abc", "X-MC-Text-Base64: cGxhaW4=")
        val shown = GmailTransport.visibleBody("ut_payload", "wire-payload", "Привет", technical, true)
        assertTrue(shown.startsWith("MC / UT — СЛУЖЕБНОЕ ПИСЬМО"))
        assertTrue(shown.contains("Содержимое сообщения"))
        assertTrue(shown.contains("-----BEGIN MC DATA-----"))
        assertTrue(shown.contains("X-MC-Message-ID: abc"))
        val hidden = GmailTransport.visibleBody("ut_payload", "wire-payload", "Привет", technical, false)
        assertTrue(!hidden.contains("BEGIN MC DATA"))
        assertTrue(hidden.contains("Привет"))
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
