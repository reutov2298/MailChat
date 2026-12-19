package ru.mailchat.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Durable profile catalog. The catalog contains profile metadata only; OAuth tokens,
 * identity keys and message data remain in their own profile-scoped stores.
 *
 * A second SharedPreferences file keeps the last committed catalog independently from
 * the primary file. Recovery never manufactures a profile when both copies are unusable.
 */
class SharedPreferencesProfileStore(context: Context) : ProfileStore {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val backupPrefs = appContext.getSharedPreferences(BACKUP_PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    override fun read(): ProfileStoreSnapshot {
        val raw = prefs.getString(KEY_CATALOG, null)
        if (raw == null) {
            val backupRaw = backupPrefs.getString(KEY_CATALOG, null)
                ?: return ProfileStoreSnapshot(emptyList(), null)
            val backupSnapshot = try {
                parseCatalog(backupRaw)
            } catch (error: Exception) {
                throw IllegalStateException(
                    "Основной каталог MC отсутствует, а резервная копия повреждена; данные не изменены",
                    error
                )
            }
            val recovered = ProfileStoreSnapshot(
                ProfileCatalogMigrationPolicy.ensureLegacyOwner(backupSnapshot.profiles),
                backupSnapshot.activeProfileId
            )
            val normalized = serializeCatalog(recovered)
            check(prefs.edit().putString(KEY_CATALOG, normalized).commit()) {
                "Не удалось восстановить отсутствующий каталог профилей MC"
            }
            check(backupPrefs.edit().putString(KEY_CATALOG, normalized).commit()) {
                "Не удалось обновить резервную копию каталога профилей MC"
            }
            return recovered
        }

        val sourceVersion = try {
            JSONObject(raw).optInt("schemaVersion", 0)
        } catch (_: Exception) {
            -1
        }
        val snapshot = try {
            parseCatalog(raw)
        } catch (error: UnsupportedProfileCatalogSchemaException) {
            // A newer app may have written this catalog. Never roll it back to an older backup.
            throw error
        } catch (error: Exception) {
            val backupRaw = backupPrefs.getString(KEY_CATALOG, null)
                ?: throw IllegalStateException(
                    "Каталог профилей MC повреждён, резервная копия отсутствует; данные не изменены",
                    error
                )
            val recoveredRaw = try {
                parseCatalog(backupRaw)
            } catch (backupError: Exception) {
                throw IllegalStateException(
                    "Основной и резервный каталоги профилей MC повреждены; данные не изменены",
                    backupError
                )
            }
            val recovered = ProfileStoreSnapshot(
                ProfileCatalogMigrationPolicy.ensureLegacyOwner(recoveredRaw.profiles),
                recoveredRaw.activeProfileId
            )
            val normalized = serializeCatalog(recovered)
            check(prefs.edit().putString(KEY_CATALOG, normalized).commit()) {
                "Не удалось восстановить каталог профилей MC из резервной копии"
            }
            check(backupPrefs.edit().putString(KEY_CATALOG, normalized).commit()) {
                "Не удалось обновить резервную копию каталога профилей MC"
            }
            return recovered
        }

        // v1 predates the owner marker. Repair catalogs missing it deterministically:
        // the oldest profile adopts the historical stores in place, without copying secrets.
        val migratedProfiles = ProfileCatalogMigrationPolicy.ensureLegacyOwner(snapshot.profiles)
        val migrated = ProfileStoreSnapshot(migratedProfiles, snapshot.activeProfileId)
        val normalized = serializeCatalog(migrated)
        if (sourceVersion == 1 || migrated != snapshot || raw != normalized) {
            if (!write(migrated)) {
                throw IllegalStateException("Не удалось безопасно обновить каталог профилей MC")
            }
        } else if (backupPrefs.getString(KEY_CATALOG, null) != normalized) {
            // A valid primary catalog is authoritative. Seed a missing backup or repair a
            // stale/damaged backup before returning, so upgraded installations gain recovery.
            check(backupPrefs.edit().putString(KEY_CATALOG, normalized).commit()) {
                "Не удалось создать или обновить резервную копию каталога профилей MC"
            }
        }
        return migrated
    }

    @Synchronized
    override fun write(snapshot: ProfileStoreSnapshot): Boolean {
        val raw = serializeCatalog(snapshot)
        // Write the independent recovery copy first. If the primary commit fails, its old
        // valid value remains authoritative; if it is later damaged, this copy can restore it.
        if (!backupPrefs.edit().putString(KEY_CATALOG, raw).commit()) return false
        return prefs.edit().putString(KEY_CATALOG, raw).commit()
    }

    private fun parseCatalog(raw: String): ProfileStoreSnapshot {
        val root = try {
            JSONObject(raw)
        } catch (error: JSONException) {
            throw error
        }
        val version = root.optInt("schemaVersion", 0)
        if (version != 1 && version != SCHEMA_VERSION) {
            throw UnsupportedProfileCatalogSchemaException(version)
        }

        val profilesJson = root.optJSONArray("profiles")
            ?: throw JSONException("Missing profiles array")
        val profiles = buildList {
            for (index in 0 until profilesJson.length()) {
                val item = profilesJson.optJSONObject(index)
                    ?: throw JSONException("Invalid profile at index $index")
                add(
                    ProfileRecord(
                        id = ProfileId.parse(item.getString("id")),
                        utNamespace = item.getString("utNamespace"),
                        displayName = item.getString("displayName"),
                        avatarUri = if (item.isNull("avatarUri")) null
                            else item.getString("avatarUri").takeIf { it.isNotBlank() },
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
        return ProfileStoreSnapshot(profiles, active)
    }

    private fun serializeCatalog(snapshot: ProfileStoreSnapshot): String {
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
        return JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("profiles", profilesJson)
            .put("activeProfileId", snapshot.activeProfileId?.value ?: JSONObject.NULL)
            .toString()
    }

    private class UnsupportedProfileCatalogSchemaException(version: Int) :
        IllegalStateException("Unsupported MC profile catalog schema: $version")

    companion object {
        private const val PREFS_NAME = "mc_profile_catalog"
        private const val BACKUP_PREFS_NAME = "mc_profile_catalog_backup"
        private const val KEY_CATALOG = "catalog_v1"
        private const val SCHEMA_VERSION = 2
    }
}
