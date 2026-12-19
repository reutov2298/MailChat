package ru.mailchat.app

import org.junit.Assert.*
import org.junit.Test

class McProfileWorkPolicyTest {
    private fun profile(id: ProfileId, legacy: Boolean, name: String) = ProfileRecord(
        id = id,
        utNamespace = "ut-${id.value}",
        displayName = name,
        createdAt = 1L,
        updatedAt = 1L,
        usesLegacyIdentityStorage = legacy
    )

    @Test fun legacyOwnerKeepsExistingUniqueWorkNameForUpgradeCompatibility() {
        val legacy = ProfileContext(profile(ProfileId.create(), true, "Основной"))
        assertEquals(
            McProfileWorkPolicy.LEGACY_SYNC_WORK_NAME,
            McProfileWorkPolicy.syncWorkName(legacy)
        )
    }

    @Test fun additionalProfilesReceiveIndependentUniqueWorkNames() {
        val first = ProfileContext(profile(ProfileId.create(), false, "Первый"))
        val second = ProfileContext(profile(ProfileId.create(), false, "Второй"))
        val firstName = McProfileWorkPolicy.syncWorkName(first)
        val secondName = McProfileWorkPolicy.syncWorkName(second)
        assertNotEquals(firstName, secondName)
        assertTrue(firstName.endsWith(first.profileId.value))
        assertTrue(secondName.endsWith(second.profileId.value))
    }

    @Test fun legacyJobsWithoutProfileIdResolveOnlyToLegacyOwner() {
        val legacy = profile(ProfileId.create(), true, "Основной")
        val additional = profile(ProfileId.create(), false, "Дополнительный")
        assertEquals(
            legacy,
            McProfileWorkPolicy.resolveProfile(listOf(additional, legacy), null)
        )
        assertEquals(
            legacy,
            McProfileWorkPolicy.resolveProfile(listOf(legacy, additional), "")
        )
    }

    @Test fun explicitWorkProfileIdNeverFallsBackToActiveOrLegacyProfile() {
        val legacy = profile(ProfileId.create(), true, "Основной")
        val additional = profile(ProfileId.create(), false, "Дополнительный")
        assertEquals(
            additional,
            McProfileWorkPolicy.resolveProfile(listOf(legacy, additional), additional.id.value)
        )
        assertNull(
            McProfileWorkPolicy.resolveProfile(listOf(legacy, additional), ProfileId.create().value)
        )
        assertNull(
            McProfileWorkPolicy.resolveProfile(listOf(legacy, additional), "not-a-uuid")
        )
    }

    @Test fun notificationIdentityIsUniquePerProfile() {
        val first = ProfileId.create()
        val second = ProfileId.create()
        assertNotEquals(McProfileNotifications.tag(first), McProfileNotifications.tag(second))
        assertNotEquals(McProfileNotifications.channelId(first), McProfileNotifications.channelId(second))
    }
}
