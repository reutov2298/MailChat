package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McSyncBehaviorPolicyTest {
    @Test
    fun incomingSoundOnlyForNewTextMessages() {
        assertTrue(McSyncBehaviorPolicy.shouldPlayIncomingSound("text", alreadyExists = false))
        assertFalse(McSyncBehaviorPolicy.shouldPlayIncomingSound("text", alreadyExists = true))
        assertFalse(McSyncBehaviorPolicy.shouldPlayIncomingSound("edit", alreadyExists = false))
        assertFalse(McSyncBehaviorPolicy.shouldPlayIncomingSound("delete", alreadyExists = false))
    }

    @Test
    fun backgroundIntervalFollowsScreenStateAndSavedValues() {
        assertEquals(35L, McSyncBehaviorPolicy.backgroundDelaySeconds(true, 35, 90))
        assertEquals(90L, McSyncBehaviorPolicy.backgroundDelaySeconds(false, 35, 90))
    }

    @Test
    fun invalidBackgroundIntervalsAreClampedSafely() {
        assertEquals(5L, McSyncBehaviorPolicy.backgroundDelaySeconds(true, 0, 90))
        assertEquals(60L, McSyncBehaviorPolicy.backgroundDelaySeconds(false, 35, 0))
    }

    @Test
    fun accountComparisonIgnoresCaseAndWhitespace() {
        assertFalse(McSyncBehaviorPolicy.accountChanged(" User@Example.com ", "user@example.com"))
        assertTrue(McSyncBehaviorPolicy.accountChanged("old@example.com", "new@example.com"))
        assertTrue(McSyncBehaviorPolicy.accountChanged("", "new@example.com"))
    }
}
