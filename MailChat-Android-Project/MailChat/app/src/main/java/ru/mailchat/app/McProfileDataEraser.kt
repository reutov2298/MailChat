package ru.mailchat.app

import android.content.Context
import java.security.KeyStore

/**
 * Removes only storage namespaces owned by one non-legacy profile.
 *
 * Work and runtime shutdown must happen before this eraser is invoked. Every path is
 * derived from the immutable ProfileId; legacy/global stores are deliberately excluded.
 */
internal object McProfileDataEraser {
    fun erase(context: Context, profile: ProfileContext): List<String> {
        require(!profile.usesLegacyIdentityStorage) {
            "Отказ от удаления хранилищ владельца прежней идентичности MC"
        }
        val app = context.applicationContext
        val failures = mutableListOf<String>()

        val preferences = listOf(
            McProfileStoragePolicy.preferencesName(profile),
            McAuthStoragePolicy.preferencesName(profile),
            McIdentityStoragePolicy.preferencesName(profile),
            McP2PSessionStoragePolicy.preferencesName(profile),
            UtProfileStoragePolicy.endpointPreferencesName(profile)
        )
        preferences.forEach { name ->
            try {
                // A missing file is already erased; Android reports false in that case.
                app.deleteSharedPreferences(name)
            } catch (error: Exception) {
                failures += "preferences:$name:${error.javaClass.simpleName}"
            }
        }

        val utDirectory = UtProfileStoragePolicy.rootDirectory(app.filesDir, profile)
        try {
            if (utDirectory.exists() && !utDirectory.deleteRecursively()) {
                failures += "files:${utDirectory.name}:delete_failed"
            }
        } catch (error: Exception) {
            failures += "files:${utDirectory.name}:${error.javaClass.simpleName}"
        }

        val aliases = listOfNotNull(
            McAuthStoragePolicy.masterKeyAlias(profile),
            McIdentityStoragePolicy.masterKeyAlias(profile),
            UtProfileStoragePolicy.endpointMasterKeyAlias(profile)
        )
        if (aliases.isNotEmpty()) {
            try {
                val keyStore = KeyStore.getInstance("AndroidKeyStore")
                keyStore.load(null)
                aliases.forEach { alias ->
                    try {
                        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
                    } catch (error: Exception) {
                        failures += "keystore:$alias:${error.javaClass.simpleName}"
                    }
                }
            } catch (error: Exception) {
                failures += "keystore_provider:${error.javaClass.simpleName}"
            }
        }
        return failures
    }
}
