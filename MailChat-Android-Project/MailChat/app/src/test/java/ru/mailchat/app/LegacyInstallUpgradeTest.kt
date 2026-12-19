package ru.mailchat.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Simulates an installation created before profile support:
 * legacy preferences and UT files already exist, but the profile catalog does not.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LegacyInstallUpgradeTest {
    @Test
    fun firstStartupAdoptsExistingLegacyStoresInPlaceWithoutCreatingAnotherProfile() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val legacyLocal = context.getSharedPreferences("mc_local", Context.MODE_PRIVATE)
        val legacyAuth = context.getSharedPreferences("mc_auth", Context.MODE_PRIVATE)
        val legacyIdentity = context.getSharedPreferences("mc_identity", Context.MODE_PRIVATE)
        val legacyP2p = context.getSharedPreferences("mc_p2p_sessions", Context.MODE_PRIVATE)
        val legacyEndpointDirectory =
            context.getSharedPreferences("ut_endpoint_directory", Context.MODE_PRIVATE)

        assertTrue(legacyLocal.edit().putString("upgrade_sentinel", "legacy-local-data").commit())
        assertTrue(legacyAuth.edit().putString("upgrade_sentinel", "legacy-auth-file").commit())
        assertTrue(legacyIdentity.edit().putString("upgrade_sentinel", "legacy-identity-file").commit())
        assertTrue(legacyP2p.edit().putString("upgrade_sentinel", "legacy-p2p-state").commit())
        assertTrue(legacyEndpointDirectory.edit().putString("upgrade_sentinel", "legacy-endpoints").commit())

        val legacyUtDirectory = File(context.filesDir, "ut")
        assertTrue(legacyUtDirectory.mkdirs() || legacyUtDirectory.isDirectory)
        val outbox = File(legacyUtDirectory, "upgrade-sentinel.bin")
        outbox.writeBytes(byteArrayOf(7, 11, 19, 23))
        val originalOutboxBytes = outbox.readBytes()

        // The pre-profile installation has no mc_profile_catalog entry.
        val manager = ProfileManager(SharedPreferencesProfileStore(context))
        val upgradedProfile = manager.ensureActiveProfile()

        assertTrue(upgradedProfile.usesLegacyIdentityStorage)
        assertEquals(upgradedProfile.profileId, manager.activeProfile()?.profileId)
        assertEquals(upgradedProfile.profileId, manager.legacyOwner()?.profileId)
        assertEquals(1, manager.profiles().size)

        // Every legacy namespace remains the selected storage for the upgraded profile.
        assertEquals("mc_local", McProfileStoragePolicy.preferencesName(upgradedProfile))
        assertEquals("mc_auth", McAuthStoragePolicy.preferencesName(upgradedProfile))
        assertEquals("mc_identity", McIdentityStoragePolicy.preferencesName(upgradedProfile))
        assertEquals("mc_p2p_sessions", McP2PSessionStoragePolicy.preferencesName(upgradedProfile))
        assertEquals("ut", UtProfileStoragePolicy.rootDirectoryName(upgradedProfile))
        assertEquals(
            "ut_endpoint_directory",
            UtProfileStoragePolicy.endpointPreferencesName(upgradedProfile)
        )

        // Existing contents and files are preserved byte-for-byte; no profile copy is made.
        assertEquals("legacy-local-data", legacyLocal.getString("upgrade_sentinel", null))
        assertEquals("legacy-auth-file", legacyAuth.getString("upgrade_sentinel", null))
        assertEquals("legacy-identity-file", legacyIdentity.getString("upgrade_sentinel", null))
        assertEquals("legacy-p2p-state", legacyP2p.getString("upgrade_sentinel", null))
        assertEquals("legacy-endpoints", legacyEndpointDirectory.getString("upgrade_sentinel", null))
        assertTrue(outbox.isFile)
        assertTrue(originalOutboxBytes.contentEquals(outbox.readBytes()))

        val profileSpecificLocal = context.getSharedPreferences(
            "mc_local_profile_${upgradedProfile.profileId.value}",
            Context.MODE_PRIVATE
        )
        assertFalse(profileSpecificLocal.contains("upgrade_sentinel"))
        assertFalse(File(context.filesDir, "ut_profile_${upgradedProfile.profileId.value}").exists())

        // Reopening the app is idempotent: it does not create or replace the legacy owner.
        val restarted = ProfileManager(SharedPreferencesProfileStore(context)).ensureActiveProfile()
        assertEquals(upgradedProfile.profileId, restarted.profileId)
        assertEquals(1, manager.profiles().size)
        assertNotNull(context.getSharedPreferences("mc_profile_catalog", Context.MODE_PRIVATE)
            .getString("catalog_v1", null))
    }
}
