package ru.mailchat.app

import android.content.Context
import android.content.ContextWrapper
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Runs the production CoroutineWorker against an in-process fake GitHub Contents API.
 * Each virtual phone has an isolated filesDir and diagnostics identity/token.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class McDiagnosticsTwoPhoneSimulationTest {
    @get:Rule val temporaryFolder = TemporaryFolder()
    private val server = MockWebServer()

    @After
    fun tearDown() {
        McDiagnosticsUploadWorker.diagnosticsFactory = null
        server.shutdown()
    }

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

    private fun phone(id: String, folder: String): VirtualPhone {
        val root = temporaryFolder.newFolder(folder)
        val context = VirtualPhoneContext(RuntimeEnvironment.getApplication(), root)
        return VirtualPhone(id, context, McLogger(context))
    }

    private fun enqueue(phone: VirtualPhone, name: String, payload: String) {
        val directory = File(phone.context.filesDir, "diagnostics-pending")
        check(directory.mkdirs() || directory.isDirectory)
        File(directory, name).writeText(payload, Charsets.UTF_8)
    }

    private fun installDiagnosticsFactory(phones: List<VirtualPhone>) {
        val clients = phones.associate { phone ->
            phone.context.filesDir.canonicalPath to McDiagnostics(phone.context).apply {
                apiBaseUrl = server.url("/").toString().trimEnd('/')
                testToken = "github_pat_test_only"
                testInstallationId = phone.id
            }
        }
        McDiagnosticsUploadWorker.diagnosticsFactory = { context ->
            clients[context.filesDir.canonicalPath]
                ?: error("No diagnostics client configured for virtual phone")
        }
    }

    private suspend fun runWorker(phone: VirtualPhone): ListenableWorker.Result {
        val worker = TestListenableWorkerBuilder<McDiagnosticsUploadWorker>(phone.context).build()
        return worker.doWork()
    }

    @Test
    fun productionWorkerRetriesHttpFailureAndDrainsTwoIndependentPhoneQueues() = runBlocking {
        server.start()
        val phoneA = phone("virtual-phone-a", "phone-a")
        val phoneB = phone("virtual-phone-b", "phone-b")
        enqueue(phoneA, "mc-a1.log", "A payload one")
        enqueue(phoneA, "mc-a2.log", "A payload two")
        enqueue(phoneB, "mc-b1.log", "B payload one")
        installDiagnosticsFactory(listOf(phoneA, phoneB))

        // Phone A's first real Worker upload fails. No ACK/delete is allowed.
        server.enqueue(MockResponse().setResponseCode(503).setBody("{\"message\":\"temporary outage\"}"))
        assertEquals(ListenableWorker.Result.retry(), runWorker(phoneA))
        assertEquals(2, phoneA.logger.pendingUploadFiles().size)
        assertEquals(1, phoneB.logger.pendingUploadFiles().size)
        assertTrue(phoneA.logger.pendingUploadFiles().all { it.exists() })
        assertEquals(1, server.requestCount)

        // Phone B can drain its own queue while A is offline/failing.
        server.enqueue(MockResponse().setResponseCode(201).setBody("{\"content\":{\"html_url\":\"https://github.test/b1\"}}"))
        assertEquals(ListenableWorker.Result.success(), runWorker(phoneB))
        assertEquals(0, phoneB.logger.pendingUploadFiles().size)
        assertEquals(2, phoneA.logger.pendingUploadFiles().size)

        // Network recovery: A retries the same stable paths and drains both files.
        repeat(2) {
            server.enqueue(MockResponse().setResponseCode(201).setBody("{\"content\":{\"html_url\":\"https://github.test/a\"}}"))
        }
        assertEquals(ListenableWorker.Result.success(), runWorker(phoneA))
        assertEquals(0, phoneA.logger.pendingUploadFiles().size)
        assertEquals(0, phoneB.logger.pendingUploadFiles().size)
        assertEquals(4, server.requestCount)

        val requests = (1..4).map { server.takeRequest() }
        assertTrue(requests[0].path!!.contains("/logs/virtual-phone-a/mc-a1.log"))
        assertTrue(requests[1].path!!.contains("/logs/virtual-phone-b/mc-b1.log"))
        assertTrue(requests[2].path!!.contains("/logs/virtual-phone-a/mc-a1.log"))
        assertTrue(requests[3].path!!.contains("/logs/virtual-phone-a/mc-a2.log"))
        assertTrue(requests.all { it.method == "PUT" })
        assertTrue(requests.all { it.getHeader("Authorization") == "Bearer github_pat_test_only" })
        assertFalse(phoneA.logger.pendingUploadFiles().any { it.name == "mc-a1.log" })
    }
}
