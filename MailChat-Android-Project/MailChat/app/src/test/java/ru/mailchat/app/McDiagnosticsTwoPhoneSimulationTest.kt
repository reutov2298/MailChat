package ru.mailchat.app

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.TemporaryFolder
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Two isolated virtual installations for diagnostics queue lifecycle tests.
 * The GitHub boundary is deliberately simulated: these tests verify durable
 * queue/acknowledgement semantics without using a real PAT or network account.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class McDiagnosticsTwoPhoneSimulationTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private class VirtualPhoneContext(
        base: Context,
        private val sandbox: File
    ) : ContextWrapper(base) {
        override fun getFilesDir(): File {
            if (!sandbox.exists()) check(sandbox.mkdirs())
            return sandbox
        }

        override fun getApplicationContext(): Context = this
    }

    private data class VirtualPhone(
        val id: String,
        val context: Context,
        val logger: McLogger
    )

    private fun phone(id: String, root: File): VirtualPhone {
        val context = VirtualPhoneContext(org.robolectric.RuntimeEnvironment.getApplication(), root)
        return VirtualPhone(id, context, McLogger(context))
    }

    private fun enqueue(phone: VirtualPhone, name: String, payload: String): File {
        val directory = File(phone.context.filesDir, "diagnostics-pending")
        check(directory.mkdirs() || directory.isDirectory)
        return File(directory, name).apply { writeText(payload, Charsets.UTF_8) }
    }

    /** Models the production ordering: remote acceptance, durable ACK, then local delete. */
    private fun acceptAndAcknowledge(phone: VirtualPhone, file: File, remote: MutableMap<String, String>) {
        val remoteKey = DiagnosticsUploadPolicy.remotePath(phone.id, file.name)
        val payload = file.readText(Charsets.UTF_8)
        remote[remoteKey] = payload
        check(phone.logger.markPendingUploadAcknowledged(file, payload))
        check(phone.logger.deletePendingUpload(file))
    }

    @Test
    fun twoVirtualPhonesUploadIndependentlyAndBothQueuesDrain() {
        val phoneA = phone("virtual-phone-a", temporaryFolder.newFolder("phone-a"))
        val phoneB = phone("virtual-phone-b", temporaryFolder.newFolder("phone-b"))
        val remote = linkedMapOf<String, String>()

        val a1 = enqueue(phoneA, "mc-a1.log", "phone A diagnostic 1")
        val a2 = enqueue(phoneA, "mc-a2.log", "phone A diagnostic 2")
        val b1 = enqueue(phoneB, "mc-b1.log", "phone B diagnostic 1")

        assertEquals(2, phoneA.logger.pendingUploadFiles().size)
        assertEquals(1, phoneB.logger.pendingUploadFiles().size)

        acceptAndAcknowledge(phoneA, a1, remote)
        assertEquals(1, phoneA.logger.pendingUploadFiles().size)
        assertEquals(1, phoneB.logger.pendingUploadFiles().size)

        acceptAndAcknowledge(phoneB, b1, remote)
        acceptAndAcknowledge(phoneA, a2, remote)

        assertEquals(0, phoneA.logger.pendingUploadFiles().size)
        assertEquals(0, phoneB.logger.pendingUploadFiles().size)
        assertEquals(3, remote.size)
        assertTrue(remote.keys.any { it.startsWith("logs/virtual-phone-a/") })
        assertTrue(remote.keys.any { it.startsWith("logs/virtual-phone-b/") })
    }

    @Test
    fun failedUploadKeepsBothPhonesPendingAndRetryDrainsOnlyAfterAck() {
        val phoneA = phone("virtual-phone-a", temporaryFolder.newFolder("phone-a"))
        val phoneB = phone("virtual-phone-b", temporaryFolder.newFolder("phone-b"))
        val a = enqueue(phoneA, "mc-a.log", "A payload")
        val b = enqueue(phoneB, "mc-b.log", "B payload")

        // Simulate a failed GitHub request: no ACK is written and neither file may be deleted.
        assertFalse(phoneA.logger.deletePendingUpload(a))
        assertFalse(phoneB.logger.deletePendingUpload(b))
        assertTrue(a.exists())
        assertTrue(b.exists())

        val remote = linkedMapOf<String, String>()
        acceptAndAcknowledge(phoneA, a, remote)
        assertEquals(0, phoneA.logger.pendingUploadFiles().size)
        assertEquals(1, phoneB.logger.pendingUploadFiles().size)

        acceptAndAcknowledge(phoneB, b, remote)
        assertEquals(0, phoneA.logger.pendingUploadFiles().size)
        assertEquals(0, phoneB.logger.pendingUploadFiles().size)
        assertEquals(2, remote.size)
    }

    @Test
    fun onePhoneCannotAcknowledgeOrDeleteTheOtherPhonesQueueFile() {
        val phoneA = phone("virtual-phone-a", temporaryFolder.newFolder("phone-a"))
        val phoneB = phone("virtual-phone-b", temporaryFolder.newFolder("phone-b"))
        val a = enqueue(phoneA, "mc-a.log", "A payload")
        val b = enqueue(phoneB, "mc-b.log", "B payload")

        assertFalse(phoneA.logger.markPendingUploadAcknowledged(b, "B payload"))
        assertFalse(phoneA.logger.deletePendingUpload(b))
        assertTrue(a.exists())
        assertTrue(b.exists())
        assertEquals(1, phoneA.logger.pendingUploadFiles().size)
        assertEquals(1, phoneB.logger.pendingUploadFiles().size)
    }
}
