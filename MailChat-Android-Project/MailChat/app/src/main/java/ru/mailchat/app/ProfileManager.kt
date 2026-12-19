package ru.mailchat.app

import java.util.UUID

class ProfileManager(
    private val store: ProfileStore,
    private val beforeDelete: (ProfileContext) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val afterDelete: (ProfileContext) -> List<String> = { emptyList() }
) {
    @Synchronized
    fun profiles(): List<ProfileRecord> = store.read().profiles

    /** Resolve an operation's captured owner; never substitutes the currently active profile. */
    @Synchronized
    fun profileById(profileId: ProfileId): ProfileContext? =
        store.read().profiles.singleOrNull { it.id == profileId }?.let(::ProfileContext)

    /** Resolve the sole owner of pre-profile storage for legacy jobs without ProfileId. */
    @Synchronized
    fun legacyOwner(): ProfileContext? =
        store.read().profiles.singleOrNull { it.usesLegacyIdentityStorage }?.let(::ProfileContext)

    @Synchronized
    fun activeProfile(): ProfileContext? {
        val snapshot = store.read()
        val activeId = snapshot.activeProfileId ?: return null
        val profile = snapshot.profiles.singleOrNull { it.id == activeId }
            ?: error("Active MC profile is missing from catalog")
        return ProfileContext(profile)
    }

    /**
     * Ensures startup always binds to a catalog profile. On an installation without a
     * catalog, the first profile adopts the historical stores in place as legacy owner.
     * Repeated calls are idempotent and never create a second default profile.
     */
    @Synchronized
    fun ensureActiveProfile(defaultName: String = "Основной профиль"): ProfileContext {
        val snapshot = store.read()
        if (snapshot.profiles.isEmpty()) return createProfile(defaultName)

        snapshot.activeProfileId?.let { activeId ->
            val active = snapshot.profiles.singleOrNull { it.id == activeId }
                ?: error("Active MC profile is missing from catalog")
            return ProfileContext(active)
        }

        // A catalog with profiles but no active selection must not fall back to global
        // legacy constructors. Prefer the explicit legacy owner, otherwise oldest profile.
        val selected = snapshot.profiles.singleOrNull { it.usesLegacyIdentityStorage }
            ?: snapshot.profiles.minWith(compareBy<ProfileRecord>({ it.createdAt }, { it.id.value }))
        return activate(selected.id)
    }

    @Synchronized
    fun createProfile(displayName: String, avatarUri: String? = null): ProfileContext {
        val name = normalizeName(displayName)
        val now = clock().coerceAtLeast(1L)
        val snapshot = store.read()
        val id = ProfileId.create()
        val profile = ProfileRecord(
            id = id,
            utNamespace = "ut-" + UUID.randomUUID().toString(),
            displayName = name,
            avatarUri = avatarUri?.trim()?.takeIf { it.isNotEmpty() },
            createdAt = now,
            updatedAt = now,
            // The first catalog profile adopts the old stores in place; no key/data copy occurs.
            usesLegacyIdentityStorage = snapshot.profiles.isEmpty()
        )
        val next = ProfileStoreSnapshot(
            profiles = snapshot.profiles + profile,
            activeProfileId = snapshot.activeProfileId
                ?: if (snapshot.profiles.isEmpty()) id else null
        )
        check(store.write(next)) { "Не удалось сохранить каталог профилей MC" }
        return ProfileContext(profile)
    }

    @Synchronized
    fun activate(profileId: ProfileId): ProfileContext {
        val snapshot = store.read()
        val profile = snapshot.profiles.singleOrNull { it.id == profileId }
            ?: throw NoSuchElementException("MC profile not found")
        if (snapshot.activeProfileId != profileId) {
            check(store.write(snapshot.copy(activeProfileId = profileId))) {
                "Не удалось переключить активный профиль MC"
            }
        }
        return ProfileContext(profile)
    }

    @Synchronized
    fun rename(profileId: ProfileId, displayName: String): ProfileRecord {
        val name = normalizeName(displayName)
        val snapshot = store.read()
        val index = snapshot.profiles.indexOfFirst { it.id == profileId }
        if (index < 0) throw NoSuchElementException("MC profile not found")
        val updated = snapshot.profiles[index].copy(
            displayName = name,
            updatedAt = clock().coerceAtLeast(snapshot.profiles[index].updatedAt)
        )
        val profiles = snapshot.profiles.toMutableList().also { it[index] = updated }
        check(store.write(snapshot.copy(profiles = profiles))) {
            "Не удалось сохранить имя профиля MC"
        }
        return updated
    }

    @Synchronized
    fun delete(profileId: ProfileId): List<String> {
        val snapshot = store.read()
        require(snapshot.activeProfileId != profileId) {
            "Сначала деактивируйте профиль MC перед удалением"
        }
        val profile = snapshot.profiles.singleOrNull { it.id == profileId }
            ?: throw NoSuchElementException("MC profile not found")
        require(!profile.usesLegacyIdentityStorage) {
            "Профиль-владелец прежней MC-идентичности нельзя удалить до отдельной миграции"
        }
        // Cancel queued/running profile work before removing the catalog record.
        beforeDelete(ProfileContext(profile))
        val next = snapshot.copy(profiles = snapshot.profiles.filterNot { it.id == profileId })
        check(store.write(next)) { "Не удалось удалить профиль MC из каталога" }
        // Destructive storage cleanup runs only after the catalog no longer exposes this profile.
        return afterDelete(ProfileContext(profile))
    }

    @Synchronized
    fun deactivate() {
        val snapshot = store.read()
        if (snapshot.activeProfileId != null) {
            check(store.write(snapshot.copy(activeProfileId = null))) {
                "Не удалось деактивировать профиль MC"
            }
        }
    }

    private fun normalizeName(value: String): String =
        value.trim().also { require(it.isNotEmpty()) { "Имя профиля не может быть пустым" } }
}
