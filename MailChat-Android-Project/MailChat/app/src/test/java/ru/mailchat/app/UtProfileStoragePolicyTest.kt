package ru.mailchat.app

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class UtProfileStoragePolicyTest {
    private fun profile(legacy: Boolean): ProfileContext = ProfileContext(
        ProfileRecord(
            id = ProfileId.create(),
            utNamespace = "ut-test",
            displayName = if (legacy) "Основной" else "Дополнительный",
            createdAt = 1L,
            updatedAt = 1L,
            usesLegacyIdentityStorage = legacy
        )
    )

    @Test fun legacyOwnerKeepsExistingUtPathsAndDefaultMasterKey() {
        val legacy = profile(true)
        assertEquals("ut", UtProfileStoragePolicy.rootDirectoryName(legacy))
        assertEquals("ut_endpoint_directory", UtProfileStoragePolicy.endpointPreferencesName(legacy))
        assertNull(UtProfileStoragePolicy.endpointMasterKeyAlias(legacy))
    }

    @Test fun additionalProfilesReceiveIndependentUtNamespacesAndKeys() {
        val first = profile(false)
        val second = profile(false)
        assertNotEquals(
            UtProfileStoragePolicy.rootDirectoryName(first),
            UtProfileStoragePolicy.rootDirectoryName(second)
        )
        assertNotEquals(
            UtProfileStoragePolicy.endpointPreferencesName(first),
            UtProfileStoragePolicy.endpointPreferencesName(second)
        )
        assertNotEquals(
            UtProfileStoragePolicy.endpointMasterKeyAlias(first),
            UtProfileStoragePolicy.endpointMasterKeyAlias(second)
        )
        assertTrue(UtProfileStoragePolicy.rootDirectoryName(first).endsWith(first.profileId.value))
    }

    @Test fun missingContextRetainsLegacyCompatibility() {
        assertEquals("ut", UtProfileStoragePolicy.rootDirectoryName(null))
        assertEquals("ut_endpoint_directory", UtProfileStoragePolicy.endpointPreferencesName(null))
        assertNull(UtProfileStoragePolicy.endpointMasterKeyAlias(null))
    }

    @Test fun rootDirectoryUsesTheSelectedProfileNamespace() {
        val filesDir = File("test-files")
        val additional = profile(false)
        assertEquals(
            File(filesDir, "ut_profile_${additional.profileId.value}"),
            UtProfileStoragePolicy.rootDirectory(filesDir, additional)
        )
    }
}
