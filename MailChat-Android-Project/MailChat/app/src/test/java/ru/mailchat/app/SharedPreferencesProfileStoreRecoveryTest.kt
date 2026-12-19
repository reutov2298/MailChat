package ru.mailchat.app

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SharedPreferencesProfileStoreRecoveryTest {
    private fun context(): Context = RuntimeEnvironment.getApplication() as Context

    @Test
    fun damagedPrimaryCatalogIsRestoredFromIndependentBackup() {
        val context = context()
        val store = SharedPreferencesProfileStore(context)
        val manager = ProfileManager(store, clock = { 100L })
        val legacy = manager.ensureActiveProfile()
        val second = manager.createProfile("Второй профиль")
        manager.activate(second.profileId)

        context.getSharedPreferences("mc_profile_catalog", Context.MODE_PRIVATE)
            .edit().putString("catalog_v1", "{ damaged json").commit()

        val recovered = ProfileManager(SharedPreferencesProfileStore(context)).activeProfile()
        assertNotNull(recovered)
        assertEquals(second.profileId, recovered?.profileId)
        assertEquals(2, ProfileManager(SharedPreferencesProfileStore(context)).profiles().size)
        assertEquals(legacy.profileId, ProfileManager(SharedPreferencesProfileStore(context))
            .legacyOwner()?.profileId)
    }


    @Test
    fun missingPrimaryCatalogIsRestoredFromBackupInsteadOfCreatingFreshProfile() {
        val context = context()
        val manager = ProfileManager(SharedPreferencesProfileStore(context), clock = { 100L })
        val original = manager.ensureActiveProfile()
        manager.createProfile("Второй профиль")

        context.getSharedPreferences("mc_profile_catalog", Context.MODE_PRIVATE)
            .edit().remove("catalog_v1").commit()

        val restored = ProfileManager(SharedPreferencesProfileStore(context))
        assertEquals(2, restored.profiles().size)
        assertEquals(original.profileId, restored.legacyOwner()?.profileId)
        assertEquals(original.profileId, restored.activeProfile()?.profileId)
    }

    @Test
    fun bothDamagedCatalogCopiesFailClosedWithoutCreatingNewProfile() {
        val context = context()
        val manager = ProfileManager(SharedPreferencesProfileStore(context), clock = { 100L })
        val original = manager.ensureActiveProfile()

        context.getSharedPreferences("mc_profile_catalog", Context.MODE_PRIVATE)
            .edit().putString("catalog_v1", "broken-primary").commit()
        context.getSharedPreferences("mc_profile_catalog_backup", Context.MODE_PRIVATE)
            .edit().putString("catalog_v1", "broken-backup").commit()

        try {
            ProfileManager(SharedPreferencesProfileStore(context)).ensureActiveProfile()
            throw AssertionError("Expected damaged catalogs to fail closed")
        } catch (error: IllegalStateException) {
            assertTrue(error.message.orEmpty().contains("повреждены"))
        }
        assertEquals("broken-primary", context.getSharedPreferences(
            "mc_profile_catalog", Context.MODE_PRIVATE
        ).getString("catalog_v1", null))
        assertEquals("broken-backup", context.getSharedPreferences(
            "mc_profile_catalog_backup", Context.MODE_PRIVATE
        ).getString("catalog_v1", null))
        assertTrue(original.usesLegacyIdentityStorage)
    }

    @Test
    fun validPrimaryCatalogSeedsMissingBackupOnRead() {
        val context = context()
        val manager = ProfileManager(SharedPreferencesProfileStore(context), clock = { 100L })
        val original = manager.ensureActiveProfile()
        val primaryPrefs = context.getSharedPreferences("mc_profile_catalog", Context.MODE_PRIVATE)
        val backupPrefs = context.getSharedPreferences("mc_profile_catalog_backup", Context.MODE_PRIVATE)
        backupPrefs.edit().remove("catalog_v1").commit()

        val restored = ProfileManager(SharedPreferencesProfileStore(context)).activeProfile()

        assertEquals(original.profileId, restored?.profileId)
        assertEquals(primaryPrefs.getString("catalog_v1", null), backupPrefs.getString("catalog_v1", null))
    }

    @Test
    fun validPrimaryCatalogRefreshesStaleBackupOnRead() {
        val context = context()
        val manager = ProfileManager(SharedPreferencesProfileStore(context), clock = { 100L })
        val first = manager.ensureActiveProfile()
        val backupPrefs = context.getSharedPreferences("mc_profile_catalog_backup", Context.MODE_PRIVATE)
        val staleBackup = backupPrefs.getString("catalog_v1", null)
        manager.createProfile("Второй профиль")
        val primaryPrefs = context.getSharedPreferences("mc_profile_catalog", Context.MODE_PRIVATE)
        val currentPrimary = primaryPrefs.getString("catalog_v1", null)
        assertTrue(staleBackup != currentPrimary)

        backupPrefs.edit().putString("catalog_v1", staleBackup).commit()
        val refreshed = ProfileManager(SharedPreferencesProfileStore(context)).profiles()

        assertEquals(2, refreshed.size)
        assertEquals(currentPrimary, backupPrefs.getString("catalog_v1", null))
        assertTrue(refreshed.any { it.profileId == first.profileId })
    }

    @Test
    fun newerUnknownSchemaIsNotRolledBackToBackup() {
        val context = context()
        ProfileManager(SharedPreferencesProfileStore(context), clock = { 100L }).ensureActiveProfile()
        context.getSharedPreferences("mc_profile_catalog", Context.MODE_PRIVATE)
            .edit().putString("catalog_v1", """{"schemaVersion":999,"profiles":[]}""").commit()

        try {
            ProfileManager(SharedPreferencesProfileStore(context)).ensureActiveProfile()
            throw AssertionError("Expected unsupported schema to be rejected")
        } catch (error: IllegalStateException) {
            assertTrue(error.message.orEmpty().contains("Unsupported MC profile catalog schema"))
        }
        assertEquals(999, org.json.JSONObject(context.getSharedPreferences(
            "mc_profile_catalog", Context.MODE_PRIVATE
        ).getString("catalog_v1", null)!!).getInt("schemaVersion"))
    }
}
