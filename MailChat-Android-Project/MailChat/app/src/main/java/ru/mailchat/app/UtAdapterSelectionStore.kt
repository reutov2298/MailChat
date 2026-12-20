package ru.mailchat.app

import android.content.Context

/** Per-profile temporary allow-list for the currently implemented UT adapters. */
data class UtAdapterSelection(
    val gmailEnabled: Boolean = true,
    val p2pEnabled: Boolean = true
)

class UtAdapterSelectionStore(
    context: Context,
    profileContext: ProfileContext
) {
    private val preferences = context.applicationContext.getSharedPreferences(
        if (profileContext.usesLegacyIdentityStorage) LEGACY_PREFERENCES
        else "$PROFILE_PREFERENCES_PREFIX${profileContext.profileId.value}",
        Context.MODE_PRIVATE
    )

    fun load(): UtAdapterSelection = UtAdapterSelection(
        gmailEnabled = preferences.getBoolean(KEY_GMAIL, true),
        p2pEnabled = preferences.getBoolean(KEY_P2P, true)
    )

    @Synchronized
    fun save(selection: UtAdapterSelection): Boolean = preferences.edit()
        .putBoolean(KEY_GMAIL, selection.gmailEnabled)
        .putBoolean(KEY_P2P, selection.p2pEnabled)
        .commit()

    @Synchronized
    fun setEnabled(adapterId: String, enabled: Boolean): Boolean {
        val current = load()
        val updated = when (adapterId) {
            GMAIL_ADAPTER_ID -> current.copy(gmailEnabled = enabled)
            P2P_ADAPTER_ID -> current.copy(p2pEnabled = enabled)
            else -> return false
        }
        return save(updated)
    }

    companion object {
        const val GMAIL_ADAPTER_ID = "gmail"
        const val P2P_ADAPTER_ID = "p2p.ip"
        private const val LEGACY_PREFERENCES = "ut_adapter_selection"
        private const val PROFILE_PREFERENCES_PREFIX = "ut_adapter_selection_profile_"
        private const val KEY_GMAIL = "gmail_enabled"
        private const val KEY_P2P = "p2p_enabled"
    }
}
