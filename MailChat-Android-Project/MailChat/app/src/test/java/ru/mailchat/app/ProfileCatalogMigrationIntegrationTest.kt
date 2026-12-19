package ru.mailchat.app

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ProfileCatalogMigrationIntegrationTest {
    private val context: Context
        get() = RuntimeEnvironment.getApplication()

    private fun clearState() {
        listOf(
            "mc_profile_catalog",
            "mc_identity",
            "mc_auth",
            "mc_local",
            "mc_p2p_sessions"
        ).forEach { name ->
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test
    fun freshCatalogAdoptsExistingStoresWithoutCopyingOrClearingThem() {
        clearState()
        val oldIdentity = context.getSharedPreferences("mc_identity", Context.MODE_PRIVATE)
        val oldAuth = context.getSharedPreferences("mc_auth", Context.MODE_PRIVATE)
        val oldLocal = context.getSharedPreferences("mc_local", Context.MODE_PRIVATE)
        val oldSessions = context.getSharedPreferences("mc_p2p_sessions", Context.MODE_PRIVATE)
        assertTrue(oldIdentity.edit().putString("legacy-key-marker", "identity-preserved").commit())
        assertTrue(oldAuth.edit().putString("legacy-token-marker", "oauth-preserved").commit())
        assertTrue(oldLocal.edit().putString("legacy-chat-marker", "chat-preserved").commit())
        assertTrue(oldSessions.edit().putString("legacy-session-marker", "session-preserved").commit())

        val manager = ProfileManager(SharedPreferencesProfileStore(context))
        val owner = manager.ensureActiveProfile()

        assertTrue(owner.usesLegacyIdentityStorage)
        assertEquals("identity-preserved", oldIdentity.getString("legacy-key-marker", null))
        assertEquals("oauth-preserved", oldAuth.getString("legacy-token-marker", null))
        assertEquals("chat-preserved", oldLocal.getString("legacy-chat-marker", null))
        assertEquals("session-preserved", oldSessions.getString("legacy-session-marker", null))
        assertEquals("mc_identity", McIdentityStoragePolicy.preferencesName(owner))
        assertNull(McIdentityStoragePolicy.masterKeyAlias(owner))
        assertEquals("mc_auth", McAuthStoragePolicy.preferencesName(owner))
        assertNull(McAuthStoragePolicy.masterKeyAlias(owner))
        assertEquals("mc_local", McRepositoryStoragePolicy.preferencesName(owner))
        assertEquals("mc_p2p_sessions", McP2PSessionStoragePolicy.preferencesName(owner))

        val secondLaunch = ProfileManager(SharedPreferencesProfileStore(context)).ensureActiveProfile()
        assertEquals(owner.profileId, secondLaunch.profileId)
        assertEquals(1, manager.profiles().size)
    }

    @Test
    fun secondProfileReceivesEmptyIndependentStoresAndLeavesLegacyDataInPlace() {
        clearState()
        context.getSharedPreferences("mc_auth", Context.MODE_PRIVATE)
            .edit().putString("legacy-token-marker", "old-token").commit()
        context.getSharedPreferences("mc_local", Context.MODE_PRIVATE)
            .edit().putString("legacy-chat-marker", "old-chat").commit()

        val manager = ProfileManager(SharedPreferencesProfileStore(context))
        val owner = manager.ensureActiveProfile()
        val second = manager.createProfile("Второй профиль")

        val secondAuthName = McAuthStoragePolicy.preferencesName(second)
        val secondLocalName = McRepositoryStoragePolicy.preferencesName(second)
        val secondSessionsName = McP2PSessionStoragePolicy.preferencesName(second)

        assertFalse(second.usesLegacyIdentityStorage)
        assertEquals("old-token", context.getSharedPreferences("mc_auth", 0).getString("legacy-token-marker", null))
        assertEquals("old-chat", context.getSharedPreferences("mc_local", 0).getString("legacy-chat-marker", null))
        assertTrue(McIdentityStoragePolicy.preferencesName(second).startsWith("mc_identity_profile_"))
        assertTrue(McIdentityStoragePolicy.masterKeyAlias(second)!!.startsWith("mc_identity_master_"))
        assertTrue(secondAuthName.startsWith("mc_auth_profile_"))
        assertTrue(McAuthStoragePolicy.masterKeyAlias(second)!!.startsWith("mc_auth_master_"))
        assertTrue(secondLocalName.startsWith("mc_local_profile_"))
        assertTrue(secondSessionsName.startsWith("mc_p2p_sessions_profile_"))
        assertNull(context.getSharedPreferences(secondAuthName, 0).getString("legacy-token-marker", null))
        assertNull(context.getSharedPreferences(secondLocalName, 0).getString("legacy-chat-marker", null))
        assertNotNull(manager.profileById(owner.profileId))
    }

    @Test
    fun schemaV1CatalogMigratesToV2AndPreservesActiveProfile() {
        clearState()
        val olderId = "00000000-0000-0000-0000-000000000001"
        val newerId = "00000000-0000-0000-0000-000000000002"
        val raw = JSONObject()
            .put("schemaVersion", 1)
            .put("profiles", org.json.JSONArray()
                .put(JSONObject()
                    .put("id", newerId)
                    .put("utNamespace", "ut-newer")
                    .put("displayName", "Новый")
                    .put("avatarUri", JSONObject.NULL)
                    .put("createdAt", 200L)
                    .put("updatedAt", 200L))
                .put(JSONObject()
                    .put("id", olderId)
                    .put("utNamespace", "ut-older")
                    .put("displayName", "Старый")
                    .put("avatarUri", JSONObject.NULL)
                    .put("createdAt", 100L)
                    .put("updatedAt", 100L)))
            .put("activeProfileId", newerId)
            .toString()
        context.getSharedPreferences("mc_profile_catalog", Context.MODE_PRIVATE)
            .edit().putString("catalog_v1", raw).commit()

        val migrated = SharedPreferencesProfileStore(context).read()
        val owner = migrated.profiles.single { it.usesLegacyIdentityStorage }

        assertEquals(olderId, owner.id.value)
        assertEquals(newerId, migrated.activeProfileId?.value)
        val persisted = JSONObject(
            context.getSharedPreferences("mc_profile_catalog", 0).getString("catalog_v1", null)!!
        )
        assertEquals(2, persisted.getInt("schemaVersion"))
        assertEquals(olderId, migrated.profiles.single { it.usesLegacyIdentityStorage }.id.value)
    }

    @Test
    fun corruptCatalogFailsClosedAndDoesNotEraseLegacyPreferences() {
        clearState()
        val legacy = context.getSharedPreferences("mc_local", Context.MODE_PRIVATE)
        legacy.edit().putString("chat-marker", "must-survive").commit()
        val corrupt = "{not-json"
        context.getSharedPreferences("mc_profile_catalog", Context.MODE_PRIVATE)
            .edit().putString("catalog_v1", corrupt).commit()

        val result = runCatching { SharedPreferencesProfileStore(context).read() }

        assertTrue(result.isFailure)
        assertEquals(corrupt, context.getSharedPreferences("mc_profile_catalog", 0).getString("catalog_v1", null))
        assertEquals("must-survive", legacy.getString("chat-marker", null))
    }
}
