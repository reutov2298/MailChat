package ru.mailchat.app

/**
 * Selects the SharedPreferences file that owns all local MC state for a profile.
 *
 * The legacy owner intentionally remains on the historical "mc_local" file so an
 * upgrade is in-place. Every additional profile receives a disjoint file keyed by
 * its immutable UUID; no account email is used as a storage identity.
 */
internal object McProfileStoragePolicy {
    const val LEGACY_PREFERENCES_NAME = "mc_local"
    private const val PROFILE_PREFERENCES_PREFIX = "mc_local_profile_"

    fun preferencesName(profileContext: ProfileContext?): String {
        val profile = profileContext?.profile ?: return LEGACY_PREFERENCES_NAME
        if (profile.usesLegacyIdentityStorage) return LEGACY_PREFERENCES_NAME
        return PROFILE_PREFERENCES_PREFIX + profile.id.value
    }
}
