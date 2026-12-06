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
    fun remotePathSanitizesPathSeparators() {
        assertEquals(
            "logs/device_1/mc-1-abc.log",
            DiagnosticsUploadPolicy.remotePath("../device/1", "../mc-1-abc.log")
        )
    }
}
