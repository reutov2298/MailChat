package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsUploadPolicyTest {
    @Test
    fun batchIsBoundedAndPreservesOldestFirstOrder() {
        val files = (1..25).map { "file-$it.log" }
        assertEquals(files.take(20), DiagnosticsUploadPolicy.batch(files))
    }

    @Test
    fun remainingFilesAreReportedAfterBatchLimit() {
        assertTrue(DiagnosticsUploadPolicy.hasRemainingFiles(25, 20))
        assertFalse(DiagnosticsUploadPolicy.hasRemainingFiles(20, 20))
        assertFalse(DiagnosticsUploadPolicy.hasRemainingFiles(0, 0))
    }

    @Test
    fun remotePathIsStableForSameQueueFile() {
        val first = DiagnosticsUploadPolicy.remotePath("38c169a9cc0e", "mc-1234-abcd.log")
        val retry = DiagnosticsUploadPolicy.remotePath("38c169a9cc0e", "mc-1234-abcd.log")
        assertEquals(first, retry)
        assertEquals("logs/38c169a9cc0e/mc-1234-abcd.log", first)
    }

    @Test
    fun queueProgressTimerResetsWhenQueueShrinksOrEmpties() {
        assertEquals(
            500L,
            DiagnosticsQueueProgressPolicy.nextProgressAt(4, 900L, 100L, 3, 800L, 500L)
        )
        assertEquals(
            500L,
            DiagnosticsQueueProgressPolicy.nextProgressAt(3, 800L, 100L, 0, 0L, 500L)
        )
    }

    @Test
    fun queueStallAgeOnlyAppliesToNonEmptyQueue() {
        assertEquals(900L, DiagnosticsQueueProgressPolicy.stalledAgeMs(2, 100L, 1000L))
        assertEquals(0L, DiagnosticsQueueProgressPolicy.stalledAgeMs(0, 100L, 1000L))
    }

    @Test
    fun remotePathSanitizesPathSeparators() {
        assertEquals(
            "logs/device_1/mc-1-abc.log",
            DiagnosticsUploadPolicy.remotePath("../device/1", "../mc-1-abc.log")
        )
    }
}
