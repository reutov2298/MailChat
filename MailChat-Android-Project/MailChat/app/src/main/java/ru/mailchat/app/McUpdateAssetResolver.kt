package ru.mailchat.app

data class McReleaseAssetDescriptor(
    val name: String,
    val label: String,
    val url: String
)

internal object McUpdateAssetResolver {
    fun findAsset(assets: List<McReleaseAssetDescriptor>, expectedName: String): McReleaseAssetDescriptor? {
        val expected = expectedName.trim()
        if (expected.isEmpty()) return null
        return assets.firstOrNull { it.name.equals(expected, ignoreCase = true) }
            ?: assets.firstOrNull { it.label.equals(expected, ignoreCase = true) }
    }
}

internal object McUpdateVersionPolicy {
    private val releaseBuildPattern = Regex("(?:^|[-_])build([0-9]+)(?:[-_]|$)", RegexOption.IGNORE_CASE)

    fun buildCodeFromReleaseTag(tag: String): Int? =
        releaseBuildPattern.find(tag)?.groupValues?.getOrNull(1)?.toIntOrNull()

    fun isNewerThan(installedVersionCode: Int, candidateVersionCode: Int): Boolean =
        candidateVersionCode > installedVersionCode
}
