package ru.mailchat.ut.core

import ru.mailchat.ut.api.IncomingTransfer
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.UtLimits
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/** Durable inbox. A record is visible only after its complete payload is atomically committed. */
class FileUtInboxStore(private val directory: File) : UtInboxStore {
    companion object {
        private const val MAGIC = 0x55544942
        private const val VERSION = 1
        private const val MAX_STRING = 512
        private const val MAX_RECORDS_SCAN = 100_000
    }
    private val lock = Any()
    init {
        require(directory.exists() || directory.mkdirs()) { "Cannot create UT Inbox directory" }
        require(directory.isDirectory) { "UT Inbox path is not a directory" }
    }

    override fun persist(transfer: IncomingTransfer): InboxPersistResult = synchronized(lock) {
        validate(transfer)
        val target = fileFor(transfer.senderNodeId, transfer.transferId)
        if (target.exists()) {
            val existing = read(target).first
            check(existing.payload.contentEquals(transfer.payload)) { "Conflicting UT inbox transfer identity" }
            check(existing.adapterId == transfer.adapterId) { "Conflicting UT inbox adapter identity" }
            return@synchronized InboxPersistResult.ALREADY_EXISTS
        }
        write(target, transfer, false)
        InboxPersistResult.INSERTED
    }

    override fun get(senderNodeId: String, transferId: TransferId): IncomingTransfer? = synchronized(lock) {
        val file = fileFor(senderNodeId, transferId)
        if (!file.isFile) null else read(file).first
    }

    override fun listPending(limit: Int): List<IncomingTransfer> = synchronized(lock) {
        require(limit >= 0)
        if (limit == 0) return@synchronized emptyList()
        files().map(::read).filter { !it.second }.map { it.first }
            .sortedBy { it.receivedAtMs }.take(limit)
    }

    override fun markDelivered(senderNodeId: String, transferId: TransferId): Boolean = synchronized(lock) {
        val file = fileFor(senderNodeId, transferId)
        if (!file.isFile) return@synchronized false
        val (transfer, delivered) = read(file)
        if (delivered) return@synchronized true
        write(file, transfer, true)
        true
    }

    override fun countPending(): Int = synchronized(lock) { files().count { !read(it).second } }

    private fun files(): List<File> = (directory.listFiles { f -> f.isFile && f.name.endsWith(".uti") } ?: emptyArray())
        .take(MAX_RECORDS_SCAN)

    private fun validate(t: IncomingTransfer) {
        require(t.senderNodeId.isNotBlank() && t.senderNodeId.length <= 256)
        require(t.adapterId.isNotBlank() && t.adapterId.length <= 128)
        require(t.receivedAtMs > 0)
        require(t.payload.isNotEmpty() && t.payload.size <= UtLimits.MAX_OUTBOUND_PAYLOAD_BYTES)
    }

    private fun fileFor(sender: String, id: TransferId): File =
        File(directory, sha256(sender + "\u0000" + id.value) + ".uti")

    private fun write(target: File, t: IncomingTransfer, delivered: Boolean) {
        val temp = File(directory, target.name + "." + UUID.randomUUID() + ".tmp")
        try {
            FileOutputStream(temp).use { raw ->
                val out = DataOutputStream(BufferedOutputStream(raw))
                out.writeInt(MAGIC); out.writeInt(VERSION)
                out.writeString(t.senderNodeId); out.writeString(t.transferId.value)
                out.writeLong(t.receivedAtMs); out.writeString(t.adapterId)
                out.writeBoolean(delivered); out.writeInt(t.payload.size); out.write(t.payload)
                out.flush(); raw.fd.sync(); out.close()
            }
            try { Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally { if (temp.exists()) temp.delete() }
    }

    private fun read(file: File): Pair<IncomingTransfer, Boolean> =
        DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
            require(input.readInt() == MAGIC) { "Invalid UT Inbox record" }
            require(input.readInt() == VERSION) { "Unsupported UT Inbox schema" }
            val sender = input.readString()
            val id = TransferId(input.readString())
            val received = input.readLong()
            val adapter = input.readString()
            val delivered = input.readBoolean()
            val size = input.readInt()
            require(size in 1..UtLimits.MAX_OUTBOUND_PAYLOAD_BYTES) { "Invalid UT Inbox payload size" }
            val payload = ByteArray(size); input.readFully(payload)
            require(input.read() == -1) { "Trailing UT Inbox record data" }
            IncomingTransfer(id, sender, payload, received, adapter) to delivered
        }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun DataOutputStream.writeString(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8); require(bytes.size <= MAX_STRING)
        writeInt(bytes.size); write(bytes)
    }
    private fun DataInputStream.readString(): String {
        val size = readInt(); require(size in 1..MAX_STRING)
        val bytes = ByteArray(size); readFully(bytes); return bytes.toString(Charsets.UTF_8)
    }
}
