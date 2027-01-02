package ru.mailchat.app

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class McUpdateDownloadPolicyTest {
    @Test
    fun onlyPartialContentMayAppend() {
        assertTrue(McUpdateDownloadPolicy.shouldAppend(206))
        assertFalse(McUpdateDownloadPolicy.shouldAppend(200))
        assertFalse(McUpdateDownloadPolicy.shouldAppend(416))
    }

    @Test
    fun parsesValidContentRange() {
        val range = McUpdateDownloadPolicy.parseContentRange("bytes 100-199/500")
        assertNotNull(range)
        assertEquals(100L, range!!.start)
        assertEquals(199L, range.endInclusive)
        assertEquals(500L, range.totalBytes)
    }

    @Test
    fun rejectsMalformedOrOverflowingContentRange() {
        assertNull(McUpdateDownloadPolicy.parseContentRange(null))
        assertNull(McUpdateDownloadPolicy.parseContentRange("bytes 100-199"))
        assertNull(McUpdateDownloadPolicy.parseContentRange("bytes x-199/500"))
        assertNull(McUpdateDownloadPolicy.parseContentRange("bytes 999999999999999999999-2/500"))
    }

    @Test
    fun resumeRangeMustStartAtLocalFileLengthAndStayWithinTotal() {
        val valid = McUpdateDownloadPolicy.parseContentRange("bytes 100-499/500")!!
        assertTrue(McUpdateDownloadPolicy.isValidResumeRange(valid, 100L))
        assertFalse(McUpdateDownloadPolicy.isValidResumeRange(valid, 99L))
        assertFalse(McUpdateDownloadPolicy.isValidResumeRange(valid, 101L))
        val invalidEnd = McUpdateDownloadPolicy.parseContentRange("bytes 100-500/500")!!
        assertFalse(McUpdateDownloadPolicy.isValidResumeRange(invalidEnd, 100L))
    }

    @Test
    fun completedRangeMustEndAtReportedOffset() {
        val range = McUpdateDownloadPolicy.parseContentRange("bytes 100-199/500")!!
        assertTrue(McUpdateDownloadPolicy.receivedExpectedRangeEnd(range, 200L))
        assertFalse(McUpdateDownloadPolicy.receivedExpectedRangeEnd(range, 199L))
        assertFalse(McUpdateDownloadPolicy.receivedExpectedRangeEnd(range, 201L))
    }

    @Test
    fun updateOperationsFromDifferentManagerCallersAreSerialized() = runBlocking {
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val jobs = (1..3).map {
            launch {
                McUpdateOperationGate.mutex.withLock {
                    val now = active.incrementAndGet()
                    maxActive.updateAndGet { previous -> maxOf(previous, now) }
                    delay(30)
                    active.decrementAndGet()
                }
            }
        }
        jobs.forEach { it.join() }
        assertEquals(1, maxActive.get())
    }
}
