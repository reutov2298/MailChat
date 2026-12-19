package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Test

class McP2PSessionStoragePolicyTest {
    @Test
    fun legacyOwnerKeepsHistoricalP2pSessionPreferences() {
        val profile = ProfileContext(profile(legacy = true))
        assertEquals("mc_p2p_sessions", McP2PSessionStoragePolicy.preferencesName(profile))
        assertEquals("mc_p2p_sessions", McP2PSessionStoragePolicy.preferencesName(null))
    }

    @Test
    fun additionalProfilesReceiveIndependentP2pSessionPreferences() {
        val first = ProfileContext(profile(legacy = false))
        val second = ProfileContext(profile(legacy = false))
        val firstName = McP2PSessionStoragePolicy.preferencesName(first)
        val secondName = McP2PSessionStoragePolicy.preferencesName(second)

        assertEquals("mc_p2p_sessions_profile_${first.profileId.value}", firstName)
        assertEquals("mc_p2p_sessions_profile_${second.profileId.value}", secondName)
        org.junit.Assert.assertNotEquals(firstName, secondName)
    }

    private fun profile(legacy: Boolean): ProfileRecord {
        val now = 1_000L
        return ProfileRecord(
            id = ProfileId.create(),
            utNamespace = "ut-test",
            displayName = "Test",
            createdAt = now,
            updatedAt = now,
            usesLegacyIdentityStorage = legacy
        )
    }
}
