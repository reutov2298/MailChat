package ru.mailchat.app

import android.app.Application
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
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
    fun queueContinuationUsesShortBoundedDelay() {
        assertEquals(1L, McDiagnosticsScheduler.CONTINUATION_DELAY_SECONDS)
    }

    @Test
    fun batchContinuationDoesNotHideLocalDeletionFailures() {
        assertTrue(DiagnosticsUploadPolicy.shouldContinueBatch(3, 0))
        assertFalse(DiagnosticsUploadPolicy.shouldContinueBatch(3, 1))
        assertFalse(DiagnosticsUploadPolicy.shouldContinueBatch(0, 0))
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
    fun queueFileCannotBeDeletedBeforeAcknowledgement() {
        val context = RuntimeEnvironment.getApplication()
        val logger = McLogger(context)
        val pending = File(context.filesDir, "diagnostics-pending")
        pending.mkdirs()
        val file = File(pending, "test-unacked-${System.nanoTime()}.log")
        file.writeText("diagnostic payload")
        try {
            assertFalse(logger.deletePendingUpload(file))
            assertTrue(file.exists())
        } finally {
            file.delete()
        }
    }

    @Test
    fun acknowledgedQueueFileIsDeletedAndNotUploadedAgain() {
        val context = RuntimeEnvironment.getApplication()
        val logger = McLogger(context)
        val pending = File(context.filesDir, "diagnostics-pending")
        pending.mkdirs()
        val file = File(pending, "test-acked-${System.nanoTime()}.log")
        val payload = "diagnostic payload"
        file.writeText(payload)
        try {
            assertTrue(logger.markPendingUploadAcknowledged(file, payload))
            assertTrue(logger.isPendingUploadAcknowledged(file))
            assertTrue(logger.deletePendingUpload(file))
            assertFalse(file.exists())
            assertFalse(logger.isPendingUploadAcknowledged(file))
        } finally {
            file.delete()
            File(pending, file.name + ".uploaded").delete()
            File(pending, file.name + ".uploaded.tmp").delete()
        }
    }

    @Test
    fun acknowledgementDoesNotApplyToChangedFileContents() {
        val context = RuntimeEnvironment.getApplication()
        val logger = McLogger(context)
        val pending = File(context.filesDir, "diagnostics-pending")
        pending.mkdirs()
        val file = File(pending, "test-changed-${System.nanoTime()}.log")
        file.writeText("original payload")
        try {
            assertTrue(logger.markPendingUploadAcknowledged(file, "original payload"))
            file.writeText("changed payload")
            assertFalse(logger.isPendingUploadAcknowledged(file))
            assertFalse(logger.deletePendingUpload(file))
            assertTrue(file.exists())
        } finally {
            file.delete()
            File(pending, file.name + ".uploaded").delete()
            File(pending, file.name + ".uploaded.tmp").delete()
        }
    }

    @Test
    fun remotePathSanitizesPathSeparators() {
        assertEquals(
            "logs/device_1/mc-1-abc.log",
            DiagnosticsUploadPolicy.remotePath("../device/1", "../mc-1-abc.log")
        )
    }


    @Test
    fun diagnosticsUploadFailureIsClassifiedByHttpStatus() {
        assertEquals("AUTHENTICATION", DiagnosticsUploadFailurePolicy.classify("GitHub HTTP 401: Bad credentials").category)
        assertEquals("RATE_LIMIT", DiagnosticsUploadFailurePolicy.classify("GitHub HTTP 429: rate limit exceeded").category)
        assertEquals("RATE_LIMIT", DiagnosticsUploadFailurePolicy.classify("GitHub HTTP 403: API rate limit exceeded").category)
        assertEquals("FORBIDDEN", DiagnosticsUploadFailurePolicy.classify("GitHub HTTP 403: Resource not accessible").category)
        assertEquals("CONTENTS_CONFLICT", DiagnosticsUploadFailurePolicy.classify("GitHub HTTP 422: sha mismatch").category)
        assertEquals("GITHUB_SERVER", DiagnosticsUploadFailurePolicy.classify("GitHub HTTP 503: unavailable").category)
    }

    @Test
    fun diagnosticsUploadFailureDistinguishesNetworkErrors() {
        val failure = DiagnosticsUploadFailurePolicy.classify("timeout while connecting")
        assertEquals(null, failure.httpCode)
        assertEquals("NETWORK", failure.category)
    }

 
    @Test
    fun applicationStartupEnsuresOnePeriodicDiagnosticsWorkAndRecoversPendingQueue() {
        val context = RuntimeEnvironment.getApplication()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
        val pending = File(context.filesDir, "diagnostics-pending")
        pending.mkdirs()
        val queuedLog = File(pending, "startup-recovery.log")
        queuedLog.writeText("pending diagnostic payload")

        McDiagnostics.testTokenOverride = "unit-test-diagnostics-token"
        try {
            McDiagnosticsScheduler.ensureOnApplicationStart(context)
            McDiagnosticsScheduler.ensureOnApplicationStart(context)

            val workManager = WorkManager.getInstance(context)
            val periodic = workManager
                .getWorkInfosForUniqueWork(McDiagnosticsScheduler.PERIODIC_WORK)
                .get()
            assertEquals(1, periodic.size)
            assertEquals(WorkInfo.State.ENQUEUED, periodic.single().state)

            val immediate = workManager
                .getWorkInfosForUniqueWork(McDiagnosticsScheduler.IMMEDIATE_WORK)
                .get()
            assertEquals(1, immediate.size)
            assertTrue(immediate.single().state == WorkInfo.State.ENQUEUED ||
                immediate.single().state == WorkInfo.State.SUCCEEDED)
        } finally {
            McDiagnostics.testTokenOverride = null
            queuedLog.delete()
        }
    }

}
