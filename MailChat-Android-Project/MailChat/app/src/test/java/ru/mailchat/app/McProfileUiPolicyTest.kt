package ru.mailchat.app

import org.junit.Assert.assertTrue
import org.junit.Test

class McProfileUiPolicyTest {
    @Test
    fun manualSwitchingEnabledForControlledAcceptance() {
        assertTrue(McProfileUiPolicy.MANUAL_SWITCHING_ENABLED)
    }
}
