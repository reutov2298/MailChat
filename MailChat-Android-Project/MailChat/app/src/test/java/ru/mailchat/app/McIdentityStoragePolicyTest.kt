package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class McIdentityStoragePolicyTest {
    private fun context(name: String): ProfileContext {
        val id = ProfileId.create()
        val now = 100L
        return ProfileContext(
            ProfileRecord(
                id = id,
                utNamespace = "ut-$name",
                displayName = name,
                createdAt = now,
                updatedAt = now
            )
        )
    }

    @Test
    fun differentProfilesUseDifferentEncryptedPreferencesNamespaces() {
        val first = context("Первый")
        val second = context("Второй")

        assertNotEquals(
            McIdentityStoragePolicy.preferencesName(first),
            McIdentityStoragePolicy.preferencesName(second)
        )
        assertNotEquals(
            McIdentityStoragePolicy.masterKeyAlias(first),
            McIdentityStoragePolicy.masterKeyAlias(second)
        )
    }

    @Test
    fun namespaceIsStableForTheSameProfileId() {
        val id = ProfileId.create()
        val first = ProfileContext(ProfileRecord(id, "ut-a", "А", createdAt = 100L, updatedAt = 100L))
        val sameId = ProfileContext(ProfileRecord(id, "ut-b", "Б", createdAt = 200L, updatedAt = 200L))

        assertEquals(
            McIdentityStoragePolicy.preferencesName(first),
            McIdentityStoragePolicy.preferencesName(sameId)
        )
        assertEquals(
            McIdentityStoragePolicy.masterKeyAlias(first),
            McIdentityStoragePolicy.masterKeyAlias(sameId)
        )
    }
}
