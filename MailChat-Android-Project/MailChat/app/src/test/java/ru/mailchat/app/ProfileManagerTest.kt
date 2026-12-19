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

    @Test fun firstProfileBecomesActiveAndGetsIndependentIds() {
        val manager = ProfileManager(MemoryProfileStore()) { 100L }
        val first = manager.createProfile("Первый")
        val second = manager.createProfile("Второй")

        assertEquals(first.profileId, manager.activeProfile()?.profileId)
        assertNotEquals(first.profileId, second.profileId)
        assertNotEquals(first.utNamespace, second.utNamespace)
        assertEquals(2, manager.profiles().size)
    }

    @Test fun activationChangesOnlyCatalogSelection() {
        val manager = ProfileManager(MemoryProfileStore()) { 100L }
        val first = manager.createProfile("Первый")
        val second = manager.createProfile("Второй")

        assertEquals(second.profileId, manager.activate(second.profileId).profileId)
        assertEquals(second.profileId, manager.activeProfile()?.profileId)
        assertEquals(first.profileId, manager.profiles().first().id)
    }

    @Test fun renamePreservesStableIdsAndCreationTime() {
        val manager = ProfileManager(MemoryProfileStore()) { 100L }
        val created = manager.createProfile("Старое имя")
        val renamed = manager.rename(created.profileId, "Новое имя")

        assertEquals("Новое имя", renamed.displayName)
        assertEquals(created.profileId, renamed.id)
        assertEquals(created.utNamespace, renamed.utNamespace)
        assertEquals(100L, renamed.createdAt)
    }

    @Test fun activeProfileCannotBeDeletedUntilDeactivated() {
        val manager = ProfileManager(MemoryProfileStore()) { 100L }
        val profile = manager.createProfile("Профиль")

        try {
            manager.delete(profile.profileId)
            fail("Expected active profile deletion to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected: active profile lifecycle is not yet wired to background workers.
        }

        manager.deactivate()
        manager.delete(profile.profileId)
        assertTrue(manager.profiles().isEmpty())
        assertNull(manager.activeProfile())
    }

    @Test fun blankNamesAreRejected() {
        val manager = ProfileManager(MemoryProfileStore())
        try {
            manager.createProfile("   ")
            fail("Expected blank name to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test fun invalidActiveProfileSnapshotIsRejected() {
        val id = ProfileId.create()
        try {
            ProfileStoreSnapshot(emptyList(), id)
            fail("Expected invalid snapshot to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
