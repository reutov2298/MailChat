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
    fun ordinaryUserMessageBodyIsPreservedExactly() {
        val message = "Привет!\nКак дела?"
        assertEquals(message, GmailTransport.visibleBody("text", message))
    }
}
