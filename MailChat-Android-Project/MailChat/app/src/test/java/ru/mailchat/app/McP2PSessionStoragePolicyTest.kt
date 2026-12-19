package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class McP2PSessionStoragePolicyTest {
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
    fun legacyOwnerKeepsExistingSessionLedger() {
        assertEquals(
            "mc_p2p_sessions",
            McP2PSessionStoragePolicy.preferencesName(profile("default", legacy = true))
        )
    }

    @Test
    fun otherProfilesUseIndependentSessionLedgers() {
        val first = McP2PSessionStoragePolicy.preferencesName(profile("first"))
        val second = McP2PSessionStoragePolicy.preferencesName(profile("second"))

        assertNotEquals("mc_p2p_sessions", first)
        assertNotEquals(first, second)
    }

    @Test
    fun namespaceIsStableForTheSameProfileId() {
        val id = ProfileId.create()
        val first = ProfileContext(ProfileRecord(id, "ut-a", "A", createdAt = 100L, updatedAt = 100L))
        val sameId = ProfileContext(ProfileRecord(id, "ut-b", "B", createdAt = 200L, updatedAt = 200L))

        assertEquals(
            McP2PSessionStoragePolicy.preferencesName(first),
            McP2PSessionStoragePolicy.preferencesName(sameId)
        )
    }

    @Test
    fun sessionLedgerLocksAreSharedOnlyWithinTheSameProfileNamespace() {
        val firstProfile = profile("first")
        val secondProfile = profile("second")
        val firstNamespace = McP2PSessionStoragePolicy.preferencesName(firstProfile)
        val secondNamespace = McP2PSessionStoragePolicy.preferencesName(secondProfile)

        assertSame(
            McP2PSessionStoragePolicy.lockFor(firstNamespace),
            McP2PSessionStoragePolicy.lockFor(firstNamespace)
        )
        assertNotSame(
            McP2PSessionStoragePolicy.lockFor(firstNamespace),
            McP2PSessionStoragePolicy.lockFor(secondNamespace)
        )
    }

    @Test
    fun legacyLedgerKeepsItsOwnStableLock() {
        val legacyNamespace = McP2PSessionStoragePolicy.preferencesName(null)
        val ownerNamespace = McP2PSessionStoragePolicy.preferencesName(profile("owner", legacy = true))
        assertEquals(legacyNamespace, ownerNamespace)
        assertSame(
            McP2PSessionStoragePolicy.lockFor(legacyNamespace),
            McP2PSessionStoragePolicy.lockFor(ownerNamespace)
        )
    }

    @Test
    fun preProfileWorkKeepsLegacySessionLedger() {
        assertEquals("mc_p2p_sessions", McP2PSessionStoragePolicy.preferencesName(null))
    }
}
