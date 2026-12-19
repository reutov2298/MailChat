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
    fun extractsBuildNumberFromTestReleaseTag() {
        assertEquals(110, McUpdateVersionPolicy.buildCodeFromReleaseTag("mc-v1.1.77-build110-test"))
        assertEquals(88, McUpdateVersionPolicy.buildCodeFromReleaseTag("mc-v1.1.55-build88-test"))
        assertEquals(123, McUpdateVersionPolicy.buildCodeFromReleaseTag("release_build123"))
    }

    @Test
    fun rejectsReleaseTagsWithoutAValidBuildNumber() {
        assertNull(McUpdateVersionPolicy.buildCodeFromReleaseTag("mc-v1.1.77-test"))
        assertNull(McUpdateVersionPolicy.buildCodeFromReleaseTag("mc-v1.1.77-buildX-test"))
        assertNull(McUpdateVersionPolicy.buildCodeFromReleaseTag("mc-v1.1.77-build999999999999-test"))
    }

    @Test
    fun oldOrCurrentReleaseTagsCanBeFilteredWithoutReadingManifest() {
        val installedBuild = 110
        val oldBuild = McUpdateVersionPolicy.buildCodeFromReleaseTag("mc-v1.1.55-build88-test")!!
        val currentBuild = McUpdateVersionPolicy.buildCodeFromReleaseTag("mc-v1.1.77-build110-test")!!
        val nextBuild = McUpdateVersionPolicy.buildCodeFromReleaseTag("mc-v1.1.78-build111-test")!!
        assertTrue(!McUpdateVersionPolicy.isNewerThan(installedBuild, oldBuild))
        assertTrue(!McUpdateVersionPolicy.isNewerThan(installedBuild, currentBuild))
        assertTrue(McUpdateVersionPolicy.isNewerThan(installedBuild, nextBuild))
    }

    @Test
    fun build73CanSeeBuild74AndBuild74CanSeeBuild75() {
        assertTrue(McUpdateVersionPolicy.isNewerThan(73, 74))
        assertTrue(McUpdateVersionPolicy.isNewerThan(74, 75))
        assertTrue(!McUpdateVersionPolicy.isNewerThan(74, 74))
        assertTrue(!McUpdateVersionPolicy.isNewerThan(75, 74))
    }
}
