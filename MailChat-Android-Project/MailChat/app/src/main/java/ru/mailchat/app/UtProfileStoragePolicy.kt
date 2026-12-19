package ru.mailchat.app

import java.io.File

/** Stable namespaces for durable UT state. The legacy owner keeps the pre-profile paths. */
internal object UtProfileStoragePolicy {
    fun rootDirectoryName(profileContext: ProfileContext?): String = when {
        profileContext == null || profileContext.usesLegacyIdentityStorage -> "ut"
        else -> "ut_profile_${profileContext.profileId.value}"
    }

    fun endpointPreferencesName(profileContext: ProfileContext?): String = when {
        profileContext == null || profileContext.usesLegacyIdentityStorage -> "ut_endpoint_directory"
        else -> "ut_endpoint_directory_profile_${profileContext.profileId.value}"
    }

    fun endpointMasterKeyAlias(profileContext: ProfileContext?): String? =
        if (profileContext == null || profileContext.usesLegacyIdentityStorage) null
        else "ut_endpoint_master_${profileContext.profileId.value}"

    fun rootDirectory(filesDir: File, profileContext: ProfileContext?): File =
        File(filesDir, rootDirectoryName(profileContext))
}
