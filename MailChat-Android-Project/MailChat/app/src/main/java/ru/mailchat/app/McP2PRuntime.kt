package ru.mailchat.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Process-scoped owner: Activity recreation must not close P2P sockets or cancel its monitor. */
internal object McP2PRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var diagnosticsInstance: McP2PDiagnostics? = null
    private var monitorSessionId: String? = null
    private var monitorJob: Job? = null

    @Synchronized
    fun diagnostics(trace: (String) -> Unit): McP2PDiagnostics =
        diagnosticsInstance ?: McP2PDiagnostics(trace).also { diagnosticsInstance = it }

    @Synchronized
    fun launchMonitor(sessionId: String, block: suspend CoroutineScope.() -> Unit): Job {
        monitorJob?.cancel()
        monitorSessionId = sessionId
        return scope.launch(block = block).also { job ->
            monitorJob = job
            job.invokeOnCompletion {
                synchronized(this) {
                    if (monitorSessionId == sessionId) { monitorSessionId = null; monitorJob = null }
                }
            }
        }
    }

    @Synchronized
    fun cancelMonitor(sessionId: String): Boolean {
        if (monitorSessionId != sessionId) return false
        monitorJob?.cancel()
        monitorJob = null
        monitorSessionId = null
        return true
    }
}
