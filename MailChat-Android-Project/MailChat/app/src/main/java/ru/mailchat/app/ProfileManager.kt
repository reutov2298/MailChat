package ru.mailchat.app

import java.util.UUID

/**
 * Coordinates profile catalog operations.
 *
 * This step introduces the profile model and catalog only. It intentionally does not
 * migrate or redirect legacy MC stores; that work is staged for steps 9.3–9.9.
 */
class ProfileManager(
    private val store: ProfileStore,
    private val clock: () -> Long = System::currentTimeMillis
) {
    @Synchronized
    fun profiles(): List<ProfileRecord> = store.read().profiles

    @Synchronized
    fun activeProfile(): ProfileContext? {
        val snapshot = store.read()
        val activeId = snapshot.activeProfileId ?: return null
        val profile = snapshot.profiles.singleOrNull { it.id == activeId }
            ?: error("Active MC profile is missing from catalog")
        return ProfileContext(profile)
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
            updatedAt = now
        )
        val next = ProfileStoreSnapshot(
            profiles = snapshot.profiles + profile,
            activeProfileId = snapshot.activeProfileId ?: id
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
            updatedAt = clock().coerceAtLeast(snapshot.profiles[index].createdAt)
        )
        val profiles = snapshot.profiles.toMutableList().also { it[index] = updated }
        check(store.write(snapshot.copy(profiles = profiles))) {
            "Не удалось сохранить имя профиля MC"
        }
        return updated
    }

    /**
     * Active profiles must be explicitly deactivated before deletion.
     * This prevents accidental implicit switching while background work is not yet
     * profile-aware (that lifecycle is implemented in step 9.7).
     */
    @Synchronized
    fun delete(profileId: ProfileId) {
        val snapshot = store.read()
        require(snapshot.activeProfileId != profileId) {
            "Сначала деактивируйте профиль MC перед удалением"
        }
        if (snapshot.profiles.none { it.id == profileId }) {
            throw NoSuchElementException("MC profile not found")
        }
        val next = snapshot.copy(profiles = snapshot.profiles.filterNot { it.id == profileId })
        check(store.write(next)) { "Не удалось удалить профиль MC из каталога" }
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
