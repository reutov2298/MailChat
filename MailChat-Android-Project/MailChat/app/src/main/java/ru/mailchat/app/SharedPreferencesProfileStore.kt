package ru.mailchat.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class SharedPreferencesProfileStore(context: Context) : ProfileStore {
    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    @Synchronized
    override fun read(): ProfileStoreSnapshot {
        val raw = prefs.getString(KEY_CATALOG, null)
            ?: return ProfileStoreSnapshot(emptyList(), null)
        val root = JSONObject(raw)
        val version = root.optInt("schemaVersion", 0)
        require(version == 1 || version == SCHEMA_VERSION) {
            "Unsupported MC profile catalog schema: $version"
        }

        val profilesJson = root.optJSONArray("profiles") ?: JSONArray()
        val profiles = buildList {
            for (index in 0 until profilesJson.length()) {
                val item = profilesJson.getJSONObject(index)
                add(
                    ProfileRecord(
                        id = ProfileId.parse(item.getString("id")),
                        utNamespace = item.getString("utNamespace"),
                        displayName = item.getString("displayName"),
                        avatarUri = if (item.isNull("avatarUri")) null else item.getString("avatarUri").takeIf { it.isNotBlank() },
                        createdAt = item.getLong("createdAt"),
                        updatedAt = item.getLong("updatedAt"),
                        usesLegacyIdentityStorage = if (version >= 2) {
                            item.optBoolean("usesLegacyIdentityStorage", false)
                        } else {
                            false
                        }
                    )
                )
            }
        }
        val active = if (root.isNull("activeProfileId")) null
            else root.getString("activeProfileId").takeIf { it.isNotBlank() }?.let(ProfileId::parse)

        // Schema v1 predates the explicit owner flag. Preserve the existing identity by
        // assigning it to the oldest existing profile, then atomically persist schema v2.
        val snapshot = if (version == 1 && profiles.isNotEmpty()) {
            val ownerIndex = profiles.indices.minBy { profiles[it].createdAt }
            ProfileStoreSnapshot(
                profiles = profiles.mapIndexed { index, profile ->
                    profile.copy(usesLegacyIdentityStorage = index == ownerIndex)
                },
                activeProfileId = active
            )
        } else {
            ProfileStoreSnapshot(profiles, active)
        }
        if (version == 1 && !write(snapshot)) {
            throw IllegalStateException("Не удалось безопасно обновить каталог профилей MC")
        }
        return snapshot
    }

    @Synchronized
    override fun write(snapshot: ProfileStoreSnapshot): Boolean {
        val profilesJson = JSONArray()
        snapshot.profiles.forEach { profile ->
            profilesJson.put(
                JSONObject()
                    .put("id", profile.id.value)
                    .put("utNamespace", profile.utNamespace)
                    .put("displayName", profile.displayName)
                    .put("avatarUri", profile.avatarUri ?: JSONObject.NULL)
                    .put("createdAt", profile.createdAt)
                    .put("updatedAt", profile.updatedAt)
                    .put("usesLegacyIdentityStorage", profile.usesLegacyIdentityStorage)
            )
        }
        val root = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("profiles", profilesJson)
            .put("activeProfileId", snapshot.activeProfileId?.value ?: JSONObject.NULL)

        return prefs.edit().putString(KEY_CATALOG, root.toString()).commit()
    }

    companion object {
        private const val PREFS_NAME = "mc_profile_catalog"
        private const val KEY_CATALOG = "catalog_v1"
        private const val SCHEMA_VERSION = 2
    }
}
