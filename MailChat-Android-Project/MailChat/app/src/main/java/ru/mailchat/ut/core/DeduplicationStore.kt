package ru.mailchat.ut.core

import ru.mailchat.ut.api.TransferId
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/** Durable transport-level deduplication key: authenticated sender identity + transferId. */
interface DeduplicationStore {
    fun contains(senderNodeId: String, transferId: TransferId, nowMs: Long): Boolean
    fun record(senderNodeId: String, transferId: TransferId, expiresAtMs: Long)
    fun prune(nowMs: Long): Int
}

class FileDeduplicationStore(private val directory: File) : DeduplicationStore {
    private val lock = Any()
    init {
        require(directory.exists() || directory.mkdirs()) { "Cannot create UT dedup directory" }
        require(directory.isDirectory)
    }
    override fun contains(senderNodeId: String, transferId: TransferId, nowMs: Long): Boolean = synchronized(lock) {
        val file = fileFor(senderNodeId, transferId)
        if (!file.isFile) return@synchronized false
        val expiry = readExpiry(file)
        if (expiry <= nowMs) { file.delete(); false } else true
    }
    override fun record(senderNodeId: String, transferId: TransferId, expiresAtMs: Long): Unit = synchronized(lock) {
        require(senderNodeId.isNotBlank() && senderNodeId.length <= 256)
        require(expiresAtMs > 0)
        val target = fileFor(senderNodeId, transferId)
        if (target.isFile) {
            require(readExpiry(target) == expiresAtMs) { "Conflicting UT dedup expiry" }
            return@synchronized
        }
        val temp = File(directory, target.name + "." + UUID.randomUUID() + ".tmp")
        try {
            FileOutputStream(temp).use { raw ->
                val out = DataOutputStream(BufferedOutputStream(raw))
                out.writeInt(0x55544444); out.writeInt(1); out.writeLong(expiresAtMs)
                out.flush(); raw.fd.sync(); out.close()
            }
            try { Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE) }
            catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath())
            } catch (_: java.nio.file.FileAlreadyExistsException) { }
        } finally { if (temp.exists()) temp.delete() }
    }
    override fun prune(nowMs: Long): Int = synchronized(lock) {
        var removed = 0
        (directory.listFiles { f -> f.isFile && f.name.endsWith(".dedup") } ?: emptyArray()).forEach {
            if (readExpiry(it) <= nowMs && it.delete()) removed++
        }
        removed
    }
    private fun fileFor(sender: String, id: TransferId): File {
        val key = sender + "\u0000" + id.value
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(directory, "$hash.dedup")
    }
    private fun readExpiry(file: File): Long = DataInputStream(BufferedInputStream(FileInputStream(file))).use {
        require(it.readInt() == 0x55544444 && it.readInt() == 1) { "Invalid UT dedup record" }
        val expiry = it.readLong(); require(it.read() == -1); expiry
    }
}
