package ru.mailchat.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Process-scoped owner: Activity recreation must not close P2P sockets or cancel peer monitors. */
internal object McP2PRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var diagnosticsInstance: McP2PDiagnostics? = null
    private val monitorJobs = ConcurrentHashMap<String, Job>()

    @Synchronized
    fun diagnostics(trace: (String) -> Unit): McP2PDiagnostics =
        diagnosticsInstance ?: McP2PDiagnostics(trace).also { diagnosticsInstance = it }

    fun launchMonitor(sessionId: String, block: suspend CoroutineScope.() -> Unit): Job {
        require(sessionId.isNotBlank())
        val job = scope.launch(start = CoroutineStart.LAZY, block = block)
        monitorJobs.put(sessionId, job)?.cancel()
        job.invokeOnCompletion { monitorJobs.remove(sessionId, job) }
        job.start()
        return job
    }

    fun cancelMonitor(sessionId: String): Boolean =
        monitorJobs.remove(sessionId)?.let { job ->
            job.cancel()
            true
        } ?: false
}
