package ru.mailchat.ut

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.mailchat.app.ProfileContext
import ru.mailchat.app.ProfileId
import ru.mailchat.app.ProfileRecord
import ru.mailchat.app.UtProfileStoragePolicy
import ru.mailchat.ut.api.IncomingTransfer
import ru.mailchat.ut.api.OutboundTransfer
import ru.mailchat.ut.api.StoredTransfer
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.core.FileDeduplicationStore
import ru.mailchat.ut.core.FileUtInboxStore
import ru.mailchat.ut.core.FileUtOutboxStore
import ru.mailchat.ut.core.EnqueueResult
import ru.mailchat.ut.core.InboxPersistResult
import java.io.File

class UtProfileDurableStorageIsolationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val now = 1_800_000_000_000L

    private fun profile(legacy: Boolean): ProfileContext {
        val id = ProfileId.create()
        return ProfileContext(
            ProfileRecord(
                id = id,
                utNamespace = "ut-${id.value}",
                displayName = if (legacy) "Legacy" else "Additional",
                createdAt = now,
                updatedAt = now,
                usesLegacyIdentityStorage = legacy
            )
        )
    }

    @Test
    fun outboxInboxAndDeduplicationAreIsolatedAcrossProfilesAndLegacyOwner() {
        val filesDir = temporaryFolder.newFolder("profile-ut")
        val first = profile(legacy = false)
        val second = profile(legacy = false)
        val legacy = profile(legacy = true)
        val transferId = TransferId("same-transfer-0001")
        val sender = "node-peer-0001"

        fun root(profile: ProfileContext) =
            UtProfileStoragePolicy.rootDirectory(filesDir, profile)

        val firstOutbox = FileUtOutboxStore(File(root(first), "outbox"))
        val secondOutbox = FileUtOutboxStore(File(root(second), "outbox"))
        val legacyOutbox = FileUtOutboxStore(File(root(legacy), "outbox"))
        val firstTransfer = StoredTransfer(
            OutboundTransfer(transferId, "node-recipient-01", byteArrayOf(1, 2, 3), now, now + 60_000L),
            updatedAtMs = now
        )
        val secondTransfer = firstTransfer.copy(
            request = firstTransfer.request.copy(payload = byteArrayOf(7, 8, 9))
        )

        assertEquals(EnqueueResult.INSERTED, firstOutbox.enqueue(firstTransfer))
        assertEquals(EnqueueResult.INSERTED, secondOutbox.enqueue(secondTransfer))
        assertEquals(EnqueueResult.INSERTED, legacyOutbox.enqueue(firstTransfer))
        assertArrayEquals(byteArrayOf(1, 2, 3), firstOutbox.get(transferId)!!.request.payload)
        assertArrayEquals(byteArrayOf(7, 8, 9), secondOutbox.get(transferId)!!.request.payload)
        assertEquals(1, legacyOutbox.count())

        val firstInbox = FileUtInboxStore(File(root(first), "inbox"))
        val secondInbox = FileUtInboxStore(File(root(second), "inbox"))
        val inbound = IncomingTransfer(transferId, sender, byteArrayOf(4, 5, 6), now, "ip.p2p")
        assertEquals(InboxPersistResult.INSERTED, firstInbox.persist(inbound))
        assertNull(secondInbox.get(sender, transferId))

        val firstDedup = FileDeduplicationStore(File(root(first), "dedup"))
        val secondDedup = FileDeduplicationStore(File(root(second), "dedup"))
        val legacyDedup = FileDeduplicationStore(File(root(legacy), "dedup"))
        firstDedup.record(sender, transferId, now + 60_000L)
        assertTrue(firstDedup.contains(sender, transferId, now))
        assertFalse(secondDedup.contains(sender, transferId, now))
        assertFalse(legacyDedup.contains(sender, transferId, now))
    }
}
