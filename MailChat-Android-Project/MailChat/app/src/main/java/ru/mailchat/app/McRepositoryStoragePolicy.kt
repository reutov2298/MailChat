package ru.mailchat.app

/**
 * Selects the complete local MC data namespace for a profile.
 * The legacy identity owner keeps the exact pre-profile namespace in place.
 */
internal object McRepositoryStoragePolicy {
    const val LEGACY_PREFERENCES_NAME = "mc_local"

    fun preferencesName(profileContext: ProfileContext?): String = when {
        profileContext == null -> LEGACY_PREFERENCES_NAME
        profileContext.usesLegacyIdentityStorage -> LEGACY_PREFERENCES_NAME
        else -> "mc_local_profile_${profileContext.profileId.value}"
    }
}
