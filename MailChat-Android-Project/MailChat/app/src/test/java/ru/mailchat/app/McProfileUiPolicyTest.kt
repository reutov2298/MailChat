package ru.mailchat.app

import org.junit.Assert.assertFalse
import org.junit.Test

class McProfileUiPolicyTest {
    @Test
    fun manualSwitchingRemainsDisabledUntilPhysicalIsolationAcceptance() {
        assertFalse(McProfileUiPolicy.MANUAL_SWITCHING_ENABLED)
    }
}
