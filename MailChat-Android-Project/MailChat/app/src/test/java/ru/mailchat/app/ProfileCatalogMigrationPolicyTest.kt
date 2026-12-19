package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileCatalogMigrationPolicyTest {
    private fun profile(id: String, createdAt: Long, legacy: Boolean = false) = ProfileRecord(
        id = ProfileId.parse(id),
        utNamespace = "ut-$id",
        displayName = id,
        createdAt = createdAt,
        updatedAt = createdAt,
        usesLegacyIdentityStorage = legacy
    )

    @Test
    fun assignsOldestProfileAsLegacyOwnerWhenMarkerIsMissing() {
        val newer = profile("00000000-0000-0000-0000-000000000002", 20L)
        val older = profile("00000000-0000-0000-0000-000000000001", 10L)

        val migrated = ProfileCatalogMigrationPolicy.ensureLegacyOwner(listOf(newer, older))

        assertFalse(migrated[0].usesLegacyIdentityStorage)
        assertTrue(migrated[1].usesLegacyIdentityStorage)
    }

    @Test
    fun equalCreationTimesUseStableProfileIdTieBreaker() {
        val higherId = profile("00000000-0000-0000-0000-000000000002", 10L)
        val lowerId = profile("00000000-0000-0000-0000-000000000001", 10L)

        val migrated = ProfileCatalogMigrationPolicy.ensureLegacyOwner(listOf(higherId, lowerId))

        assertFalse(migrated[0].usesLegacyIdentityStorage)
        assertTrue(migrated[1].usesLegacyIdentityStorage)
    }

    @Test
    fun existingLegacyOwnerIsPreserved() {
        val owner = profile("00000000-0000-0000-0000-000000000001", 20L, legacy = true)
        val olderNonOwner = profile("00000000-0000-0000-0000-000000000002", 10L)

        val migrated = ProfileCatalogMigrationPolicy.ensureLegacyOwner(listOf(owner, olderNonOwner))

        assertEquals(listOf(owner, olderNonOwner), migrated)
    }

    @Test
    fun migrationIsIdempotent() {
        val profiles = listOf(
            profile("00000000-0000-0000-0000-000000000001", 10L),
            profile("00000000-0000-0000-0000-000000000002", 20L)
        )

        val once = ProfileCatalogMigrationPolicy.ensureLegacyOwner(profiles)
        val twice = ProfileCatalogMigrationPolicy.ensureLegacyOwner(once)

        assertEquals(once, twice)
    }

    @Test
    fun emptyCatalogRemainsEmptyUntilDefaultProfileIsCreated() {
        assertTrue(ProfileCatalogMigrationPolicy.ensureLegacyOwner(emptyList()).isEmpty())
    }
}
