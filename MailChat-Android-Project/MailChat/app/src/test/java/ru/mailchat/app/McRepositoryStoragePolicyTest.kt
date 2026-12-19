package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class McRepositoryStoragePolicyTest {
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
    fun legacyOwnerKeepsExistingRepositoryNamespace() {
        assertEquals("mc_local", McRepositoryStoragePolicy.preferencesName(profile("owner", legacy = true)))
    }

    @Test
    fun profilesWithoutLegacyOwnershipUseIndependentNamespaces() {
        val first = McRepositoryStoragePolicy.preferencesName(profile("first"))
        val second = McRepositoryStoragePolicy.preferencesName(profile("second"))
        assertNotEquals("mc_local", first)
        assertNotEquals(first, second)
    }

    @Test
    fun namespaceIsStableForSameProfileId() {
        val id = ProfileId.create()
        val first = ProfileContext(ProfileRecord(id, "ut-a", "A", createdAt = 100L, updatedAt = 100L))
        val sameId = ProfileContext(ProfileRecord(id, "ut-b", "B", createdAt = 200L, updatedAt = 200L))
        assertEquals(McRepositoryStoragePolicy.preferencesName(first), McRepositoryStoragePolicy.preferencesName(sameId))
    }

    @Test
    fun preProfileCodeKeepsLegacyNamespace() {
        assertEquals("mc_local", McRepositoryStoragePolicy.preferencesName(null))
    }
}
