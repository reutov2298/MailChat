package ru.mailchat.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-scoped P2P owners keyed by immutable profile identity.
 * Activity recreation must not close sockets or cancel another profile's monitor.
 */
internal object McP2PRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val profiles = ConcurrentHashMap<String, ProfileRuntime>()
    private val closedProfiles = ConcurrentHashMap.newKeySet<String>()

    private class ProfileRuntime(
        val profileKey: String,
        initialTrace: (String) -> Unit
    ) {
        @Volatile var traceSink: (String) -> Unit = initialTrace
        val diagnostics = McP2PDiagnostics { line ->
            traceSink("profileId=$profileKey $line")
        }
        var monitorSessionId: String? = null
        var monitorJob: Job? = null
    }

    private fun runtime(profileContext: ProfileContext?): ProfileRuntime {
        val key = McP2PRuntimeProfilePolicy.key(profileContext)
        check(key !in closedProfiles) { "MC profile runtime has been closed after profile deletion" }
        return profiles.computeIfAbsent(key) { ProfileRuntime(key) {} }
    }

    fun diagnostics(profileContext: ProfileContext?, trace: (String) -> Unit): McP2PDiagnostics {
        val entry = runtime(profileContext)
        entry.traceSink = trace
        return entry.diagnostics
    }

    @Synchronized
    fun launchMonitor(
        profileContext: ProfileContext?,
        sessionId: String,
        block: suspend CoroutineScope.() -> Unit
    ): Job {
        val entry = runtime(profileContext)
        synchronized(entry) {
            entry.monitorJob?.cancel()
            entry.monitorSessionId = sessionId
            return scope.launch(block = block).also { job ->
                entry.monitorJob = job
                job.invokeOnCompletion {
                    synchronized(entry) {
                        if (entry.monitorSessionId == sessionId) {
                            entry.monitorSessionId = null
                            entry.monitorJob = null
                        }
                    }
                }
            }
        }
    }

    /** Permanently tears down a deleted profile's process runtime and listeners. */
    @Synchronized
    fun closeProfile(profileContext: ProfileContext) {
        val key = McP2PRuntimeProfilePolicy.key(profileContext)
        closedProfiles.add(key)
        val entry = profiles.remove(key) ?: return
        synchronized(entry) {
            entry.monitorJob?.cancel()
            entry.monitorJob = null
            entry.monitorSessionId = null
            entry.diagnostics.close()
        }
    }

    @Synchronized
    fun cancelMonitor(profileContext: ProfileContext?, sessionId: String): Boolean {
        val entry = runtime(profileContext)
        synchronized(entry) {
            if (entry.monitorSessionId != sessionId) return false
            entry.monitorJob?.cancel()
            entry.monitorJob = null
            entry.monitorSessionId = null
            return true
        }
    }
}

/** Stable process-runtime key; never consults the mutable active-profile selection. */
internal object McP2PRuntimeProfilePolicy {
    fun key(profileContext: ProfileContext?): String =
        profileContext?.profileId?.value ?: "legacy"
}
