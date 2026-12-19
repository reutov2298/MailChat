package ru.mailchat.app

import org.junit.Assert.*
import org.junit.Test

class ProfileManagerTest {
    private class MemoryProfileStore(
        private var snapshot: ProfileStoreSnapshot = ProfileStoreSnapshot(emptyList(), null)
    ) : ProfileStore {
        override fun read(): ProfileStoreSnapshot = snapshot
        override fun write(snapshot: ProfileStoreSnapshot): Boolean {
            this.snapshot = snapshot
            return true
        }
    }

    @Test fun profileByIdResolvesCapturedOwnerEvenAfterActiveProfileChanges() {
        val manager = ProfileManager(MemoryProfileStore(), clock = { 100L })
        val first = manager.createProfile("Первый")
        val second = manager.createProfile("Второй")
        manager.activate(second.profileId)
        assertEquals(first.profileId, manager.profileById(first.profileId)?.profileId)
        assertEquals(second.profileId, manager.activeProfile()?.profileId)
    }

    @Test fun firstProfileBecomesActiveAndOwnsLegacyIdentity() {
        val manager = ProfileManager(MemoryProfileStore(), clock = { 100L })
        val first = manager.createProfile("Первый")
        val second = manager.createProfile("Второй")
        assertEquals(first.profileId, manager.activeProfile()?.profileId)
        assertTrue(first.usesLegacyIdentityStorage)
        assertFalse(second.usesLegacyIdentityStorage)
        assertNotEquals(first.profileId, second.profileId)
        assertNotEquals(first.utNamespace, second.utNamespace)
        assertEquals(2, manager.profiles().size)
    }

    @Test fun creatingAdditionalProfileKeepsCurrentProfileActiveAndLegacyOwnerUnchanged() {
        val manager = ProfileManager(MemoryProfileStore(), clock = { 100L })
        val legacy = manager.ensureActiveProfile()
        val additional = manager.createProfile("Рабочий")

        assertEquals(legacy.profileId, manager.activeProfile()?.profileId)
        assertEquals(legacy.profileId, manager.legacyOwner()?.profileId)
        assertTrue(legacy.usesLegacyIdentityStorage)
        assertFalse(additional.usesLegacyIdentityStorage)
        assertEquals("Рабочий", manager.profileById(additional.profileId)?.profile?.displayName)
        assertNotEquals(legacy.profileId, additional.profileId)
        assertNotEquals(legacy.utNamespace, additional.utNamespace)
        assertEquals(2, manager.profiles().size)
    }

    @Test fun creatingAdditionalProfileDoesNotActivateItWhenCatalogHasNoSelection() {
        val manager = ProfileManager(MemoryProfileStore(), clock = { 100L })
        val legacy = manager.ensureActiveProfile()
        manager.deactivate()

        val additional = manager.createProfile("Новый")

        assertNull(manager.activeProfile())
        assertEquals(legacy.profileId, manager.legacyOwner()?.profileId)
        assertFalse(additional.usesLegacyIdentityStorage)
        assertEquals(2, manager.profiles().size)
        assertEquals(legacy.profileId, manager.ensureActiveProfile().profileId)
    }

    @Test fun activationChangesOnlyCatalogSelection() {
        val manager = ProfileManager(MemoryProfileStore(), clock = { 100L })
        val first = manager.createProfile("Первый")
        val second = manager.createProfile("Второй")
        assertEquals(second.profileId, manager.activate(second.profileId).profileId)
        assertEquals(second.profileId, manager.activeProfile()?.profileId)
        assertEquals(first.profileId, manager.profiles().first().id)
        assertTrue(manager.profiles().first().usesLegacyIdentityStorage)
    }

    @Test fun renamePreservesStableIdsAndCreationTime() {
        val manager = ProfileManager(MemoryProfileStore(), clock = { 100L })
        val created = manager.createProfile("Старое имя")
        val renamed = manager.rename(created.profileId, "Новое имя")
        assertEquals("Новое имя", renamed.displayName)
        assertEquals(created.profileId, renamed.id)
        assertEquals(created.utNamespace, renamed.utNamespace)
        assertEquals(100L, renamed.createdAt)
        assertTrue(renamed.usesLegacyIdentityStorage)
    }

    @Test fun renamingInactiveProfileDoesNotChangeActiveProfileOrStorageNamespace() {
        val manager = ProfileManager(MemoryProfileStore(), clock = { 100L })
        val legacy = manager.ensureActiveProfile()
        val additional = manager.createProfile("До переименования")
        manager.activate(legacy.profileId)

        val renamed = manager.rename(additional.profileId, "После переименования")

        assertEquals(legacy.profileId, manager.activeProfile()?.profileId)
        assertEquals(additional.profileId, renamed.id)
        assertEquals(additional.utNamespace, renamed.utNamespace)
        assertFalse(renamed.usesLegacyIdentityStorage)
        assertEquals("После переименования", manager.profileById(additional.profileId)?.profile?.displayName)
    }

    @Test fun legacyOwnerResolutionDoesNotFollowActiveProfile() {
        val manager = ProfileManager(MemoryProfileStore(), clock = { 100L })
        val legacy = manager.createProfile("Основной")
        val additional = manager.createProfile("Дополнительный")
        manager.activate(additional.profileId)

        assertEquals(legacy.profileId, manager.legacyOwner()?.profileId)
        assertEquals(additional.profileId, manager.activeProfile()?.profileId)
    }

    @Test fun activeProfileCannotBeDeletedUntilDeactivated() {
        val manager = ProfileManager(MemoryProfileStore(), clock = { 100L })
        val legacyOwner = manager.createProfile("Старый профиль")
        val other = manager.createProfile("Другой профиль")
        try {
            manager.delete(legacyOwner.profileId)
            fail("Expected active profile deletion to be rejected")
        } catch (_: IllegalArgumentException) { }
        manager.deactivate()
        try {
            manager.delete(legacyOwner.profileId)
            fail("Expected legacy identity owner deletion to be rejected")
        } catch (_: IllegalArgumentException) { }
        manager.delete(other.profileId)
        assertEquals(listOf(legacyOwner.profileId), manager.profiles().map { it.id })
        assertNull(manager.activeProfile())
    }

    @Test fun deletingProfileRunsCancellationHookBeforeCatalogRemoval() {
        val store = MemoryProfileStore()
        var cancelledProfile: ProfileId? = null
        var profileStillExistsDuringCancellation = false
        val manager = ProfileManager(
            store,
            beforeDelete = { context ->
                cancelledProfile = context.profileId
                profileStillExistsDuringCancellation = store.read().profiles.any { it.id == context.profileId }
            },
            clock = { 100L }
        )
        val owner = manager.createProfile("Владелец")
        val removable = manager.createProfile("Удаляемый")
        manager.activate(owner.profileId)
        manager.delete(removable.profileId)
        assertEquals(removable.profileId, cancelledProfile)
        assertTrue(profileStillExistsDuringCancellation)
        assertNull(manager.profileById(removable.profileId))
    }

    @Test fun afterDeleteCleanupRunsOnlyAfterCatalogEntryIsRemoved() {
        val store = MemoryProfileStore()
        var cleanupSawProfilePresent = true
        var cleanedProfile: ProfileId? = null
        val manager = ProfileManager(
            store,
            clock = { 100L },
            afterDelete = { context ->
                cleanedProfile = context.profileId
                cleanupSawProfilePresent = store.read().profiles.any { it.id == context.profileId }
                emptyList()
            }
        )
        val owner = manager.createProfile("Владелец")
        val removable = manager.createProfile("Удаляемый")
        manager.delete(removable.profileId)

        assertEquals(removable.profileId, cleanedProfile)
        assertFalse(cleanupSawProfilePresent)
        assertEquals(listOf(owner.profileId), manager.profiles().map { it.id })
    }

    @Test fun deleteReturnsStorageCleanupFailuresAfterRemovingProfile() {
        val manager = ProfileManager(
            MemoryProfileStore(),
            clock = { 100L },
            afterDelete = { listOf("ut-files:delete_failed") }
        )
        val owner = manager.createProfile("Владелец")
        val removable = manager.createProfile("Удаляемый")
        manager.activate(owner.profileId)

        val failures = manager.delete(removable.profileId)

        assertEquals(listOf("ut-files:delete_failed"), failures)
        assertNull(manager.profileById(removable.profileId))
        assertEquals(listOf(owner.profileId), manager.profiles().map { it.id })
    }

    @Test fun failedPreDeletionCancellationKeepsProfileCatalogEntryAndSkipsStorageCleanup() {
        val store = MemoryProfileStore()
        var cleanupCalled = false
        val manager = ProfileManager(
            store,
            beforeDelete = { throw IllegalStateException("work cancellation failed") },
            clock = { 100L },
            afterDelete = {
                cleanupCalled = true
                emptyList()
            }
        )
        val owner = manager.createProfile("Владелец")
        val removable = manager.createProfile("Удаляемый")
        manager.activate(owner.profileId)

        try {
            manager.delete(removable.profileId)
            fail("Expected cancellation failure")
        } catch (_: IllegalStateException) { }

        assertNotNull(manager.profileById(removable.profileId))
        assertFalse(cleanupCalled)
        assertEquals(2, manager.profiles().size)
    }

    @Test fun migratedCatalogKeepsSelectedProfileAndLegacyOwnerSeparate() {
        val oldestId = ProfileId.parse("00000000-0000-0000-0000-000000000001")
        val selectedId = ProfileId.parse("00000000-0000-0000-0000-000000000002")
        val oldest = ProfileRecord(
            oldestId, "ut-oldest", "Старый", createdAt = 10L, updatedAt = 10L, usesLegacyIdentityStorage = true
        )
        val selected = ProfileRecord(
            selectedId, "ut-selected", "Выбранный", createdAt = 20L, updatedAt = 20L
        )
        val store = MemoryProfileStore(ProfileStoreSnapshot(listOf(selected, oldest), selectedId))
        val manager = ProfileManager(store, clock = { 100L })

        val active = manager.ensureActiveProfile()

        assertEquals(selectedId, active.profileId)
        assertEquals(oldestId, manager.legacyOwner()?.profileId)
        assertTrue(manager.legacyOwner()?.usesLegacyIdentityStorage == true)
        assertEquals(selectedId, manager.activeProfile()?.profileId)
        assertEquals(2, manager.profiles().size)
    }

    @Test fun blankNamesAreRejected() {
        val manager = ProfileManager(MemoryProfileStore())
        try {
            manager.createProfile("   ")
            fail("Expected blank name to be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun invalidActiveProfileSnapshotIsRejected() {
        try {
            ProfileStoreSnapshot(emptyList(), ProfileId.create())
            fail("Expected invalid snapshot to be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun duplicateLegacyIdentityOwnersAreRejected() {
        val first = ProfileRecord(ProfileId.create(), "ut-a", "A", createdAt = 1L, updatedAt = 1L, usesLegacyIdentityStorage = true)
        val second = ProfileRecord(ProfileId.create(), "ut-b", "B", createdAt = 1L, updatedAt = 1L, usesLegacyIdentityStorage = true)
        try {
            ProfileStoreSnapshot(listOf(first, second), null)
            fail("Expected duplicate legacy identity owners to be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun startupCreatesOneActiveLegacyOwnerAndIsIdempotent() {
        val manager = ProfileManager(MemoryProfileStore(), clock = { 100L })
        val first = manager.ensureActiveProfile()
        val secondCall = manager.ensureActiveProfile()
        assertEquals(first.profileId, secondCall.profileId)
        assertTrue(first.usesLegacyIdentityStorage)
        assertEquals("Основной профиль", first.profile.displayName)
        assertEquals(1, manager.profiles().size)
        assertEquals(first.profileId, manager.activeProfile()?.profileId)
    }

    @Test fun startupKeepsAnAlreadySelectedProfile() {
        val manager = ProfileManager(MemoryProfileStore(), clock = { 100L })
        val legacy = manager.createProfile("Основной")
        val selected = manager.createProfile("Рабочий")
        manager.activate(selected.profileId)
        val startup = manager.ensureActiveProfile()
        assertEquals(selected.profileId, startup.profileId)
        assertEquals(2, manager.profiles().size)
        assertTrue(manager.profiles().first().usesLegacyIdentityStorage)
    }

    @Test fun startupRestoresLegacyOwnerWhenCatalogHasNoActiveSelection() {
        val manager = ProfileManager(MemoryProfileStore(), clock = { 100L })
        val legacy = manager.createProfile("Основной")
        manager.createProfile("Второй")
        manager.deactivate()
        val startup = manager.ensureActiveProfile()
        assertEquals(legacy.profileId, startup.profileId)
        assertTrue(startup.usesLegacyIdentityStorage)
        assertEquals(legacy.profileId, manager.activeProfile()?.profileId)
    }

    @Test fun profileIdsMustBeCanonicalUuids() {
        val id = ProfileId.create()
        assertEquals(id, ProfileId.parse(id.value))
        try {
            ProfileId.parse("not-a-uuid")
            fail("Expected malformed ID to be rejected")
        } catch (_: IllegalArgumentException) { }
    }
}
