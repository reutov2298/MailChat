package ru.mailchat.app

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import ru.mailchat.ut.api.AdapterContext
import ru.mailchat.ut.core.UtRuntime
import ru.mailchat.ut.work.UtRuntimeFactoryRegistry
import ru.mailchat.ut.work.UtRuntimeProvider
import ru.mailchat.ut.work.WorkManagerUtDispatchScheduler
import ru.mailchat.ut.work.UtRecoveryProfilePolicy
import ru.mailchat.ut.adapters.audio.AcousticMorseAudioAdapter
import ru.mailchat.ut.adapters.audio.AudioAdapterSettingsStore
import ru.mailchat.ut.adapters.gmail.GmailAdapter
import ru.mailchat.ut.adapters.p2p.IpP2pAdapter
import java.util.concurrent.ConcurrentHashMap

/**
 * Application composition host for UT. Runtime instances are keyed by immutable
 * ProfileId; a worker can never fall through to whichever profile is active now.
 */
class McApplication : Application(), UtRuntimeProvider {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runtimes = ConcurrentHashMap<ProfileId, UtRuntime>()
    private val runtimeLock = Any()

    override fun onCreate() {
        super.onCreate()
        if (!McUtFeatureFlags.isRuntimeEnabled(applicationContext)) {
            WorkManagerUtDispatchScheduler.cancelPending(applicationContext)
            return
        }
        val profileManager = ProfileManager(SharedPreferencesProfileStore(applicationContext))
        val activeProfile = profileManager.ensureActiveProfile()
        val recoveryProfiles = UtRecoveryProfilePolicy.profilesToRecover(
            activeProfile,
            profileManager.legacyOwner()
        )
        applicationScope.launch {
            try {
                if (ensureUtRuntimeStarted(activeProfile) != null) {
                    recoveryProfiles.forEach { recoveryProfile ->
                        WorkManagerUtDispatchScheduler.enqueueRecovery(applicationContext, recoveryProfile)
                        McLogger(applicationContext).info(
                            "UT_OUTBOX_RECOVERY_ENQUEUED profileId=${recoveryProfile.profileId.value} " +
                                "legacyOwner=${recoveryProfile.usesLegacyIdentityStorage} activeProfile=${recoveryProfile.profileId == activeProfile.profileId}"
                        )
                    }
                }
            } catch (error: Exception) {
                McUtFeatureFlags.setRuntimeEnabled(applicationContext, false)
                WorkManagerUtDispatchScheduler.cancelPending(applicationContext)
                stopAllRuntimes()
                android.util.Log.e("MC_UT", "UT startup failed; runtime was automatically disabled", error)
            }
        }
    }

    override fun getOrCreateUtRuntime(profileId: String?): UtRuntime? {
        if (!McUtFeatureFlags.isRuntimeEnabled(applicationContext)) return null
        val manager = ProfileManager(SharedPreferencesProfileStore(applicationContext))
        val profile = if (profileId == null) {
            // Only jobs created before profile scoping may omit ProfileId.
            manager.legacyOwner()
        } else {
            val parsed = runCatching { ProfileId.parse(profileId) }.getOrNull() ?: return null
            manager.profileById(parsed)
        } ?: return null
        return runtimeFor(profile)
    }

    private fun runtimeFor(profile: ProfileContext): UtRuntime? = synchronized(runtimeLock) {
        runtimes[profile.profileId] ?: run {
            McUtRuntimeComposition.install(applicationContext)
            UtRuntimeFactoryRegistry.create(applicationContext, profile)?.also {
                runtimes[profile.profileId] = it
            }
        }
    }

    suspend fun ensureUtRuntimeStarted(profile: ProfileContext): UtRuntime? {
        if (!McUtFeatureFlags.isRuntimeEnabled(applicationContext)) return null
        val activeRuntime = runtimeFor(profile) ?: return null
        activeRuntime.start(AdapterContext(applicationContext))
        return activeRuntime
    }

    /** Runtime kill switch. Durable per-profile Outboxes remain for recovery on re-enable. */
    suspend fun setUtRuntimeEnabled(enabled: Boolean, profile: ProfileContext): Boolean {
        if (!McUtFeatureFlags.setRuntimeEnabled(applicationContext, enabled)) return false
        if (enabled) {
            try {
                val activeRuntime = ensureUtRuntimeStarted(profile)
                    ?: throw IllegalStateException("UT Runtime factory returned null")
                WorkManagerUtDispatchScheduler.enqueueRecovery(applicationContext, profile)
                return true
            } catch (error: Exception) {
                McUtFeatureFlags.setRuntimeEnabled(applicationContext, false)
                WorkManagerUtDispatchScheduler.cancelPending(applicationContext)
                stopAllRuntimes()
                android.util.Log.e("MC_UT", "UT enable failed; setting rolled back", error)
                return false
            }
        }
        WorkManagerUtDispatchScheduler.cancelPending(applicationContext)
        stopAllRuntimes()
        return true
    }

    /** Changes one adapter locally and restarts only this profile's UT runtime. */
    suspend fun setUtAdapterEnabled(adapterId: String, enabled: Boolean, profile: ProfileContext): Boolean {
        val selectionStore = UtAdapterSelectionStore(applicationContext, profile)
        val previousSelection = selectionStore.load()
        val audioStore = AudioAdapterSettingsStore(applicationContext, profile)
        val previousAudio = audioStore.load()
        val changed = when (adapterId) {
            UtAdapterSelectionStore.GMAIL_ADAPTER_ID,
            UtAdapterSelectionStore.P2P_ADAPTER_ID -> selectionStore.setEnabled(adapterId, enabled)
            AcousticMorseAudioAdapter.ADAPTER_ID -> audioStore.save(previousAudio.copy(enabled = enabled))
            else -> false
        }
        if (!changed) return false
        if (!McUtFeatureFlags.isRuntimeEnabled(applicationContext)) return true

        WorkManagerUtDispatchScheduler.cancelProfile(applicationContext, profile)
        val previousRuntime = synchronized(runtimeLock) { runtimes.remove(profile.profileId) }
        try {
            previousRuntime?.stop()
            ensureUtRuntimeStarted(profile)
                ?: throw IllegalStateException("UT Runtime factory returned null")
            WorkManagerUtDispatchScheduler.enqueueRecovery(applicationContext, profile)
            return true
        } catch (error: Exception) {
            when (adapterId) {
                UtAdapterSelectionStore.GMAIL_ADAPTER_ID,
                UtAdapterSelectionStore.P2P_ADAPTER_ID -> selectionStore.save(previousSelection)
                AcousticMorseAudioAdapter.ADAPTER_ID -> audioStore.save(previousAudio)
            }
            WorkManagerUtDispatchScheduler.cancelProfile(applicationContext, profile)
            val failedRuntime = synchronized(runtimeLock) { runtimes.remove(profile.profileId) }
            runCatching { failedRuntime?.stop() }
            runCatching {
                ensureUtRuntimeStarted(profile)?.let {
                    WorkManagerUtDispatchScheduler.enqueueRecovery(applicationContext, profile)
                }
            }
            android.util.Log.e("MC_UT", "UT adapter change failed; previous setting restored", error)
            return false
        }
    }

    /** Stops only the currently active acoustic frame; the UT transfer is marked failed/cancelled by its dispatch result. */
    suspend fun cancelActiveAudioTransmission(profile: ProfileContext): Boolean {
        val activeRuntime = synchronized(runtimeLock) { runtimes[profile.profileId] } ?: return false
        val adapter = activeRuntime.adapter(AcousticMorseAudioAdapter.ADAPTER_ID) as? AcousticMorseAudioAdapter
            ?: return false
        return adapter.cancelActiveTransmission()
    }

    /** Called before a non-legacy profile is removed from the catalog. */
    fun removeUtRuntime(profile: ProfileContext) {
        WorkManagerUtDispatchScheduler.cancelProfile(applicationContext, profile)
        val previous = synchronized(runtimeLock) { runtimes.remove(profile.profileId) }
        if (previous != null) {
            // Profile deletion calls this from Dispatchers.IO and waits for sockets/runtime to stop
            // before any durable profile storage is erased.
            kotlinx.coroutines.runBlocking(Dispatchers.IO) { previous.stop() }
        }
    }

    private suspend fun stopAllRuntimes() {
        val previous = synchronized(runtimeLock) {
            runtimes.values.toList().also { runtimes.clear() }
        }
        previous.forEach { runtime ->
            try { runtime.stop() } catch (error: Exception) {
                android.util.Log.w("MC_UT", "Failed to stop UT runtime", error)
            }
        }
    }
}
