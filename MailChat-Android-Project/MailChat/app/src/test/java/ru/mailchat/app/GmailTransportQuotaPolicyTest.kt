package ru.mailchat.app

import org.junit.Assert.*
import org.junit.Test

class GmailTransportQuotaPolicyTest {
    @Test fun recognizesGmail403QuotaAndRateLimitBodies() {
        val googleQuota = """{"error":{"message":"Quota exceeded for quota metric 'Total Query Cost' and limit 'Units per minute per user'","status":"RESOURCE_EXHAUSTED"}}"""
        assertTrue(GmailTransport.isQuotaLimitResponse(403, googleQuota))
        assertTrue(GmailTransport.isQuotaLimitResponse(403, """{"reason":"userRateLimitExceeded"}"""))
        assertTrue(GmailTransport.isQuotaLimitResponse(429, "Too many requests"))
        assertFalse(GmailTransport.isQuotaLimitResponse(403, """{"reason":"insufficientPermissions"}"""))
        assertFalse(GmailTransport.isQuotaLimitResponse(401, "invalid credentials"))
    }

    @Test fun quotaCooldownUsesExponentialFloorAndHonorsRetryAfter() {
        assertEquals(60_000L, GmailTransport.nextQuotaCooldownMs(60_000L, null))
        assertEquals(120_000L, GmailTransport.nextQuotaCooldownMs(120_000L, 30L))
        assertEquals(300_000L, GmailTransport.nextQuotaCooldownMs(60_000L, 300L))
        assertEquals(7L * 60L * 60L * 1000L, GmailTransport.nextQuotaCooldownMs(60_000L, 7L * 60L * 60L))
    }

    @Test fun retryAfterAcceptsSecondsAndRfc1123Date() {
        assertEquals(120L, GmailTransport.parseRetryAfterSeconds("120", 1_000L))
        assertEquals(480L, GmailTransport.parseRetryAfterSeconds("Wed, 21 Oct 2015 07:28:00 GMT", 1_445_412_000L))
        assertNull(GmailTransport.parseRetryAfterSeconds("not-a-date", 1_000L))
    }
}
