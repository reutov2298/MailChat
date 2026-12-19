package ru.mailchat.app

import android.content.Context
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class McProfileDataEraserTest {
    @Test
    fun erasesOnlySelectedAdditionalProfileStoresAndUtFiles() {
        val context = RuntimeEnvironment.getApplication() as Context
        val manager = ProfileManager(SharedPreferencesProfileStore(context))
        val legacy = manager.ensureActiveProfile()
        val target = manager.createProfile("Удаляемый")
        val other = manager.createProfile("Оставить")

        val targetPreferences = listOf(
            McProfileStoragePolicy.preferencesName(target),
            McAuthStoragePolicy.preferencesName(target),
            McIdentityStoragePolicy.preferencesName(target),
            McP2PSessionStoragePolicy.preferencesName(target),
            UtProfileStoragePolicy.endpointPreferencesName(target)
        )
        targetPreferences.forEachIndexed { index, name ->
            assertTrue(context.getSharedPreferences(name, Context.MODE_PRIVATE)
                .edit().putString("sentinel", "target-$index").commit())
        }
        val legacyPrefs = context.getSharedPreferences(
            McProfileStoragePolicy.preferencesName(legacy), Context.MODE_PRIVATE
        )
        val otherPrefs = context.getSharedPreferences(
            McProfileStoragePolicy.preferencesName(other), Context.MODE_PRIVATE
        )
        assertTrue(legacyPrefs.edit().putString("sentinel", "legacy").commit())
        assertTrue(otherPrefs.edit().putString("sentinel", "other").commit())

        val targetDirectory = UtProfileStoragePolicy.rootDirectory(context.filesDir, target)
        assertTrue(targetDirectory.mkdirs() || targetDirectory.isDirectory)
        File(targetDirectory, "outbox.bin").writeBytes(byteArrayOf(1, 2, 3))
        val otherDirectory = UtProfileStoragePolicy.rootDirectory(context.filesDir, other)
        assertTrue(otherDirectory.mkdirs() || otherDirectory.isDirectory)
        File(otherDirectory, "keep.bin").writeBytes(byteArrayOf(4, 5, 6))

        McProfileDataEraser.erase(context, target)

        targetPreferences.forEach { name ->
            assertTrue(context.getSharedPreferences(name, Context.MODE_PRIVATE).all.isEmpty())
        }
        assertFalse(targetDirectory.exists())
        assertEquals("legacy", legacyPrefs.getString("sentinel", null))
        assertEquals("other", otherPrefs.getString("sentinel", null))
        assertTrue(otherDirectory.isDirectory)
        assertTrue(File(otherDirectory, "keep.bin").isFile)
        assertTrue(context.getSharedPreferences("mc_profile_catalog", Context.MODE_PRIVATE)
            .getString("catalog_v1", null) != null)
        assertEquals(3, manager.profiles().size)
    }

    @Test
    fun refusesToEraseLegacyOwnerStorage() {
        val context = RuntimeEnvironment.getApplication() as Context
        val manager = ProfileManager(SharedPreferencesProfileStore(context))
        val legacy = manager.ensureActiveProfile()
        assertThrows(IllegalArgumentException::class.java) {
            McProfileDataEraser.erase(context, legacy)
        }
    }
}
