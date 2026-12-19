package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class McAuthStoragePolicyTest {
    private fun profile(name: String, legacy: Boolean = false): ProfileContext {
        val now = 100L
        return ProfileContext(
            ProfileRecord(
                id = ProfileId.create(),
                utNamespace = "ut-$name",
                displayName = name,
                createdAt = now,
                updatedAt = now,
                usesLegacyIdentityStorage = legacy
            )
        )
    }

    @Test
    fun legacyOwnerKeepsExistingOAuthNamespaceAndDefaultMasterKey() {
        val owner = profile("owner", legacy = true)
        assertEquals("mc_auth", McAuthStoragePolicy.preferencesName(owner))
        assertNull(McAuthStoragePolicy.masterKeyAlias(owner))
    }

    @Test
    fun profilesWithoutLegacyOwnershipUseIndependentEncryptedStores() {
        val first = profile("first")
        val second = profile("second")
        assertEquals("mc_auth_profile_" + first.profileId.value, McAuthStoragePolicy.preferencesName(first))
        assertEquals("mc_auth_master_" + first.profileId.value, McAuthStoragePolicy.masterKeyAlias(first))
        assertNotEquals(McAuthStoragePolicy.preferencesName(first), McAuthStoragePolicy.preferencesName(second))
        assertNotEquals(McAuthStoragePolicy.masterKeyAlias(first), McAuthStoragePolicy.masterKeyAlias(second))
    }

    @Test
    fun storageNamesRemainStableForSameProfileId() {
        val id = ProfileId.create()
        val first = ProfileContext(ProfileRecord(id, "ut-a", "A", createdAt = 100L, updatedAt = 100L))
        val sameId = ProfileContext(ProfileRecord(id, "ut-b", "B", createdAt = 200L, updatedAt = 200L))
        assertEquals(McAuthStoragePolicy.preferencesName(first), McAuthStoragePolicy.preferencesName(sameId))
        assertEquals(McAuthStoragePolicy.masterKeyAlias(first), McAuthStoragePolicy.masterKeyAlias(sameId))
    }

    @Test
    fun preProfileCodeKeepsLegacyOAuthNamespace() {
        assertEquals("mc_auth", McAuthStoragePolicy.preferencesName(null))
        assertNull(McAuthStoragePolicy.masterKeyAlias(null))
    }

    @Test
    fun legacyOwnerAcceptsAnInFlightCallbackCreatedBeforeProfileIdsExisted() {
        assertEquals(true, McAuthCallbackProfilePolicy.accepts("profile-legacy", null, true))
    }

    @Test
    fun newProfilesRejectUnmarkedAndForeignOAuthCallbacks() {
        assertEquals(false, McAuthCallbackProfilePolicy.accepts("profile-a", null, false))
        assertEquals(false, McAuthCallbackProfilePolicy.accepts("profile-a", "profile-b", false))
        assertEquals(true, McAuthCallbackProfilePolicy.accepts("profile-a", "profile-a", false))
    }
}
