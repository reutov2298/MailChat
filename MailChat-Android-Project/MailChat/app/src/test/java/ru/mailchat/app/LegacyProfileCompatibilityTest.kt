package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Guards the in-place upgrade contract for data created before profile support. */
class LegacyProfileCompatibilityTest {
    private fun legacyProfile(): ProfileContext {
        val id = ProfileId.parse("00000000-0000-0000-0000-000000000111")
        return ProfileContext(
            ProfileRecord(
                id = id,
                utNamespace = "legacy-ut",
                displayName = "Основной профиль",
                createdAt = 1L,
                updatedAt = 1L,
                usesLegacyIdentityStorage = true
            )
        )
    }

    @Test
    fun legacyOwnerRetainsEveryHistoricalStorageNamespaceAndMasterKeyChoice() {
        val legacy = legacyProfile()

        assertEquals("mc_local", McProfileStoragePolicy.preferencesName(legacy))
        assertEquals("mc_auth", McAuthStoragePolicy.preferencesName(legacy))
        assertNull(McAuthStoragePolicy.masterKeyAlias(legacy))
        assertEquals("mc_identity", McIdentityStoragePolicy.preferencesName(legacy))
        assertNull(McIdentityStoragePolicy.masterKeyAlias(legacy))
        assertEquals("mc_p2p_sessions", McP2PSessionStoragePolicy.preferencesName(legacy))
        assertEquals("ut", UtProfileStoragePolicy.rootDirectoryName(legacy))
        assertEquals("ut_endpoint_directory", UtProfileStoragePolicy.endpointPreferencesName(legacy))
        assertNull(UtProfileStoragePolicy.endpointMasterKeyAlias(legacy))
    }

    @Test
    fun additionalProfileNeverAliasesAnyLegacyStorageNamespace() {
        val id = ProfileId.parse("00000000-0000-0000-0000-000000000222")
        val additional = ProfileContext(
            ProfileRecord(
                id = id,
                utNamespace = "additional-ut",
                displayName = "Дополнительный",
                createdAt = 2L,
                updatedAt = 2L,
                usesLegacyIdentityStorage = false
            )
        )

        assertEquals("mc_local_profile_${id.value}", McProfileStoragePolicy.preferencesName(additional))
        assertEquals("mc_auth_profile_${id.value}", McAuthStoragePolicy.preferencesName(additional))
        assertEquals("mc_auth_master_${id.value}", McAuthStoragePolicy.masterKeyAlias(additional))
        assertEquals("mc_identity_profile_${id.value}", McIdentityStoragePolicy.preferencesName(additional))
        assertEquals("mc_identity_master_${id.value}", McIdentityStoragePolicy.masterKeyAlias(additional))
        assertEquals("mc_p2p_sessions_profile_${id.value}", McP2PSessionStoragePolicy.preferencesName(additional))
        assertEquals("ut_profile_${id.value}", UtProfileStoragePolicy.rootDirectoryName(additional))
        assertEquals("ut_endpoint_directory_profile_${id.value}", UtProfileStoragePolicy.endpointPreferencesName(additional))
        assertEquals("ut_endpoint_master_${id.value}", UtProfileStoragePolicy.endpointMasterKeyAlias(additional))
    }

    @Test
    fun constructorsWithoutProfileContextRemainOnHistoricalNamespaces() {
        assertEquals("mc_local", McProfileStoragePolicy.preferencesName(null))
        assertEquals("mc_auth", McAuthStoragePolicy.preferencesName(null))
        assertNull(McAuthStoragePolicy.masterKeyAlias(null))
        assertEquals("mc_p2p_sessions", McP2PSessionStoragePolicy.preferencesName(null))
        assertEquals("ut", UtProfileStoragePolicy.rootDirectoryName(null))
        assertEquals("ut_endpoint_directory", UtProfileStoragePolicy.endpointPreferencesName(null))
        assertNull(UtProfileStoragePolicy.endpointMasterKeyAlias(null))
    }
}
