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
    fun isNewerThan(installedVersionCode: Int, candidateVersionCode: Int): Boolean =
        candidateVersionCode > installedVersionCode
}
