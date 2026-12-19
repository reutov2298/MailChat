package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class McProfileStoragePolicyTest {
    @Test
    fun missingContextKeepsHistoricalStore() {
        assertEquals("mc_local", McProfileStoragePolicy.preferencesName(null))
    }

    @Test
    fun legacyOwnerKeepsHistoricalStore() {
        val legacy = profile(legacy = true)
        assertEquals("mc_local", McProfileStoragePolicy.preferencesName(ProfileContext(legacy)))
    }

    @Test
    fun additionalProfilesReceiveIndependentStores() {
        val first = ProfileContext(profile(legacy = false))
        val second = ProfileContext(profile(legacy = false))
        val firstStore = McProfileStoragePolicy.preferencesName(first)
        val secondStore = McProfileStoragePolicy.preferencesName(second)

        assertNotEquals("mc_local", firstStore)
        assertNotEquals(firstStore, secondStore)
        assertEquals("mc_local_profile_${first.profileId.value}", firstStore)
    }

    private fun profile(legacy: Boolean): ProfileRecord {
        val now = System.currentTimeMillis().coerceAtLeast(1L)
        return ProfileRecord(
            id = ProfileId.create(),
            utNamespace = "ut-test-${ProfileId.create().value}",
            displayName = "Тестовый профиль",
            createdAt = now,
            updatedAt = now,
            usesLegacyIdentityStorage = legacy
        )
    }
}
