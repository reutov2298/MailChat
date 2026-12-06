package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Test

class McSyncIntervalPolicyTest {
    @Test
    fun usesMinimizedIntervalWhenScreenIsInteractive() {
        assertEquals(45L, McSyncIntervalPolicy.backgroundDelaySeconds(true, 45, 600))
    }

    @Test
    fun usesClosedIntervalWhenScreenIsOff() {
        assertEquals(900L, McSyncIntervalPolicy.backgroundDelaySeconds(false, 45, 900))
    }

    @Test
    fun clampsIntervalsToSupportedRanges() {
        assertEquals(5L, McSyncIntervalPolicy.backgroundDelaySeconds(true, 1, 900))
        assertEquals(60L, McSyncIntervalPolicy.backgroundDelaySeconds(false, 45, 1))
        assertEquals(86400L, McSyncIntervalPolicy.backgroundDelaySeconds(true, 100000, 900))
        assertEquals(604800L, McSyncIntervalPolicy.backgroundDelaySeconds(false, 45, 700000))
    }
}
