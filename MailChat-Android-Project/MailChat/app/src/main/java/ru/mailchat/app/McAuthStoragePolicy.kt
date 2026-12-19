package ru.mailchat.app

/** Deterministic OAuth storage names derived from the immutable profile identity. */
internal object McAuthStoragePolicy {
    fun preferencesName(profileContext: ProfileContext?): String = when {
        profileContext == null -> "mc_auth"
        profileContext.usesLegacyIdentityStorage -> "mc_auth"
        else -> "mc_auth_profile_" + profileContext.profileId.value
    }

    fun masterKeyAlias(profileContext: ProfileContext?): String? =
        if (profileContext == null || profileContext.usesLegacyIdentityStorage) null
        else "mc_auth_master_" + profileContext.profileId.value
}
