package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class McP2PRuntimeProfilePolicyTest {
    private fun profile(name: String): ProfileContext {
        val now = 100L
        return ProfileContext(
            ProfileRecord(
                id = ProfileId.create(),
                utNamespace = "ut-$name",
                displayName = name,
                createdAt = now,
                updatedAt = now
            )
        )
    }

    @Test
    fun eachProfileGetsAnIndependentRuntimeKey() {
        val first = McP2PRuntimeProfilePolicy.key(profile("first"))
        val second = McP2PRuntimeProfilePolicy.key(profile("second"))
        assertNotEquals(first, second)
    }

    @Test
    fun runtimeKeyIsStableForTheSameProfileId() {
        val id = ProfileId.create()
        val first = ProfileContext(ProfileRecord(id, "ut-a", "A", createdAt = 100L, updatedAt = 100L))
        val sameId = ProfileContext(ProfileRecord(id, "ut-b", "B", createdAt = 200L, updatedAt = 200L))
        assertEquals(McP2PRuntimeProfilePolicy.key(first), McP2PRuntimeProfilePolicy.key(sameId))
    }

    @Test
    fun preProfileRuntimeUsesDedicatedLegacyKey() {
        assertEquals("legacy", McP2PRuntimeProfilePolicy.key(null))
    }
}
