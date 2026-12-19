package ru.mailchat.ut.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import ru.mailchat.ut.api.DeliveryPolicy
import ru.mailchat.ut.api.OutboundTransfer
import ru.mailchat.ut.api.StoredTransfer
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.TransferPriority
import ru.mailchat.ut.api.TransferState
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.UUID

class FileUtOutboxStorePresentationTest {
    @Test
    fun plaintextPresentationSurvivesDurableOutboxRoundTrip() {
        val directory = Files.createTempDirectory("mc-ut-outbox-v3").toFile()
        try {
            val store = FileUtOutboxStore(directory)
            val transfer = OutboundTransfer(
                transferId = TransferId(UUID.randomUUID().toString()),
                recipientNodeId = "peer-node",
                payload = byteArrayOf(1, 2, 3),
                priority = TransferPriority.NORMAL,
                policy = DeliveryPolicy.SINGLE,
                preferredAdapterId = "gmail",
                presentationText = "Привет! Это читаемый текст письма."
            )
            assertEquals(EnqueueResult.INSERTED, store.enqueue(StoredTransfer(request = transfer)))
            val restored = store.get(transfer.transferId)
            assertNotNull(restored)
            assertEquals(transfer.presentationText, restored!!.request.presentationText)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun legacySchema2OutboxRecordRemainsReadable() {
        val directory = Files.createTempDirectory("mc-ut-outbox-v2").toFile()
        try {
            val transferId = TransferId(UUID.randomUUID().toString())
            val file = File(directory, "${transferId.value}.utx")
            DataOutputStream(FileOutputStream(file)).use { output ->
                output.writeInt(0x55544F42)
                output.writeInt(2)
                output.writeString(transferId.value)
                output.writeString("peer-node")
                output.writeLong(System.currentTimeMillis())
                output.writeLong(System.currentTimeMillis() + 60_000L)
                output.writeString(TransferPriority.NORMAL.name)
                output.writeString(DeliveryPolicy.SINGLE.name)
                output.writeBoolean(true)
                output.writeString("gmail")
                output.writeInt(3)
                output.write(byteArrayOf(1, 2, 3))
                output.writeString(TransferState.QUEUED.name)
                output.writeInt(0)
                output.writeLong(System.currentTimeMillis())
                output.writeBoolean(false)
                output.writeBoolean(false)
                output.writeInt(0)
                output.writeBoolean(false)
            }
            val restored = FileUtOutboxStore(directory).get(transferId)
            assertNotNull(restored)
            assertNull(restored!!.request.presentationText)
            assertEquals(byteArrayOf(1, 2, 3).toList(), restored.request.payload.toList())
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun DataOutputStream.writeString(value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }
}
