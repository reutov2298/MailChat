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
