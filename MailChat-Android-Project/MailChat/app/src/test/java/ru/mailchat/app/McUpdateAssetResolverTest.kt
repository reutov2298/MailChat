package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McUpdateAssetResolverTest {
    @Test
    fun findsAssetByActualGitHubFilename() {
        val assets = listOf(
            McReleaseAssetDescriptor(
                name = "app-debug.apk",
                label = "MC-1.1.41-build74.apk",
                url = "https://api.github.com/assets/74"
            )
        )
        assertEquals(
            "https://api.github.com/assets/74",
            McUpdateAssetResolver.findAsset(assets, "app-debug.apk")?.url
        )
    }

    @Test
    fun findsHistoricalBuild74ByAssetLabelWhenManifestUsesLabel() {
        val assets = listOf(
            McReleaseAssetDescriptor(
                name = "app-debug.apk",
                label = "MC-1.1.41-build74.apk",
                url = "https://api.github.com/assets/74"
            )
        )
        val found = McUpdateAssetResolver.findAsset(assets, "MC-1.1.41-build74.apk")
        assertNotNull(found)
        assertEquals("app-debug.apk", found?.name)
    }

    @Test
    fun prefersActualFilenameOverMatchingLabel() {
        val assets = listOf(
            McReleaseAssetDescriptor("wrong.apk", "release.apk", "url-label"),
            McReleaseAssetDescriptor("release.apk", "other.apk", "url-name")
        )
        assertEquals("url-name", McUpdateAssetResolver.findAsset(assets, "release.apk")?.url)
    }

    @Test
    fun rejectsMissingOrBlankAssetName() {
        assertNull(McUpdateAssetResolver.findAsset(emptyList(), "missing.apk"))
        assertNull(McUpdateAssetResolver.findAsset(emptyList(), " "))
    }

    @Test
    fun build73CanSeeBuild74AndBuild74CanSeeBuild75() {
        assertTrue(McUpdateVersionPolicy.isNewerThan(73, 74))
        assertTrue(McUpdateVersionPolicy.isNewerThan(74, 75))
        assertTrue(!McUpdateVersionPolicy.isNewerThan(74, 74))
        assertTrue(!McUpdateVersionPolicy.isNewerThan(75, 74))
    }
}
