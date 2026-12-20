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
}
