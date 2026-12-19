package ru.mailchat.app

/** Deterministic names derived only from the stable Profile ID, never the active profile. */
internal object McIdentityStoragePolicy {
    fun preferencesName(profileContext: ProfileContext): String =
        if (profileContext.usesLegacyIdentityStorage) "mc_identity"
        else "mc_identity_profile_" + profileContext.profileId.value

    fun masterKeyAlias(profileContext: ProfileContext): String? =
        if (profileContext.usesLegacyIdentityStorage) null
        else "mc_identity_master_" + profileContext.profileId.value
}
