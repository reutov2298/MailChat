package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class McFastPollPolicyTest {
    @Test
    fun usesFiveSecondsDuringFirstMinute() {
        assertEquals(5, McFastPollPolicy.intervalSeconds(1_000L, 1_000L))
        assertEquals(5, McFastPollPolicy.intervalSeconds(1_000L, 60_999L))
    }

    @Test
    fun usesTenSecondsDuringSecondMinute() {
        assertEquals(10, McFastPollPolicy.intervalSeconds(1_000L, 61_000L))
        assertEquals(10, McFastPollPolicy.intervalSeconds(1_000L, 120_999L))
    }

    @Test
    fun usesTwentySecondsDuringThirdMinute() {
        assertEquals(20, McFastPollPolicy.intervalSeconds(1_000L, 121_000L))
        assertEquals(20, McFastPollPolicy.intervalSeconds(1_000L, 180_999L))
    }

    @Test
    fun stopsFastPollingAtThreeMinutes() {
        assertNull(McFastPollPolicy.intervalSeconds(1_000L, 181_000L))
    }

    @Test
    fun treatsClockBeforeStartAsBeginningOfWindow() {
        assertEquals(5, McFastPollPolicy.intervalSeconds(10_000L, 9_000L))
    }
}
