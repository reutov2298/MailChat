package ru.mailchat.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Process owner for profile-scoped P2P engines.
 * Activity recreation reuses only the engine belonging to the captured ProfileId.
 */
internal object McP2PRuntime {
    private val engines = ConcurrentHashMap<ProfileId, McP2PDiagnostics>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val monitorJobs = ConcurrentHashMap<String, Job>()

    fun diagnostics(profile: ProfileContext, trace: (String) -> Unit): McP2PDiagnostics =
        engines.computeIfAbsent(profile.profileId) { McP2PDiagnostics(trace) }

    fun launchMonitor(
        profile: ProfileContext,
        sessionId: String,
        block: suspend CoroutineScope.() -> Unit
    ): Job {
        require(sessionId.isNotBlank())
        val key = monitorKey(profile.profileId, sessionId)
        val job = scope.launch(start = CoroutineStart.LAZY, block = block)
        monitorJobs.put(key, job)?.cancel()
        job.invokeOnCompletion { monitorJobs.remove(key, job) }
        job.start()
        return job
    }

    fun cancelMonitor(profile: ProfileContext, sessionId: String): Boolean {
        val key = monitorKey(profile.profileId, sessionId)
        return monitorJobs.remove(key)?.let { job ->
            job.cancel()
            true
        } ?: false
    }

    /** Stop sockets, peer monitors and diagnostics owned by a profile being deleted. */
    fun removeProfile(profile: ProfileContext) {
        val prefix = profile.profileId.value + ":"
        monitorJobs.keys.filter { it.startsWith(prefix) }.forEach { key ->
            monitorJobs.remove(key)?.cancel()
        }
        engines.remove(profile.profileId)?.shutdown()
    }

    private fun monitorKey(profileId: ProfileId, sessionId: String): String =
        profileId.value + ":" + sessionId
}
