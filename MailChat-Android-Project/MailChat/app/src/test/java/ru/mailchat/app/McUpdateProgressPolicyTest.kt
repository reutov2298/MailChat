package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Test

class McUpdateProgressPolicyTest {
    @Test fun zeroBytesHasZeroPercent() = assertEquals(0, mcUpdateProgressPercent(0, 100))
    @Test fun partialDownloadUsesActualByteRatio() = assertEquals(37, mcUpdateProgressPercent(37, 100))
    @Test fun completedDownloadHasOneHundredPercent() = assertEquals(100, mcUpdateProgressPercent(100, 100))
    @Test fun unknownTotalDoesNotInventPercent() {
        assertEquals(0, mcUpdateProgressPercent(50, 0))
        assertEquals(0, mcUpdateProgressPercent(50, -1))
    }
    @Test fun downloadedBytesAreClampedToTotal() = assertEquals(100, mcUpdateProgressPercent(150, 100))
}
