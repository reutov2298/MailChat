package ru.mailchat.app

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class McLogger(context: Context) {
    companion object {
        private val fileLock = Any()
        private const val MAX_ACTIVE_LOG_BYTES = 512L * 1024L
    }

    private val file = File(context.filesDir, "mc.log")
    private val pendingDir = File(context.filesDir, "diagnostics-pending")

    @Volatile
    var onErrorLogged: (() -> Unit)? = null

    @Synchronized fun add(message: String) = add("INFO", message)
    @Synchronized fun debug(message: String) = add("DEBUG", message)
    @Synchronized fun info(message: String) = add("INFO", message)
    @Synchronized fun warn(message: String) = add("WARN", message)
    @Synchronized fun error(message: String) = add("ERROR", message)
    @Synchronized fun server(message: String) = add("SERVER", message)

    @Synchronized
    fun add(level: String, message: String) {
        var shouldScheduleUpload = false
        synchronized(fileLock) {
            val safeLevel = level.uppercase(Locale.ROOT).takeIf {
                it in setOf("DEBUG", "INFO", "WARN", "ERROR", "SERVER")
            } ?: "INFO"
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date())
            file.appendText("$stamp [$safeLevel] $message\n", Charsets.UTF_8)

            // Never truncate an active journal: move the complete file into the durable queue.
            if (file.length() > MAX_ACTIVE_LOG_BYTES) {
                val rotated = rotateActiveLocked()
                shouldScheduleUpload = true
                if (rotated != null) {
                    val rotationStamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date())
                    file.appendText(
                        "$rotationStamp [INFO] DIAGNOSTICS_FILE_ROTATED file=${rotated.name} " +
                            "bytes=${rotated.length()} reason=ACTIVE_SIZE_LIMIT\n",
                        Charsets.UTF_8
                    )
                }
            }
            if (safeLevel == "ERROR") shouldScheduleUpload = true
        }
        if (shouldScheduleUpload) runCatching { onErrorLogged?.invoke() }
    }

    /** Atomically moves the active log into a durable upload queue. */
    fun rotateForUpload(): File? = synchronized(fileLock) { rotateActiveLocked() }

    private fun rotateActiveLocked(): File? {
        if (!file.exists() || file.length() == 0L) return null
        if (!pendingDir.exists() && !pendingDir.mkdirs()) return null
        val pending = File(
            pendingDir,
            "mc-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}.log"
        )
        if (!file.renameTo(pending)) return null
        // If creation fails, later appendText() recreates the active journal; pending remains safe.
        runCatching { file.createNewFile() }
        return pending
    }

    fun pendingUploadFiles(): List<File> = synchronized(fileLock) {
        pendingDir.listFiles()
            ?.filter { it.isFile && it.extension.equals("log", ignoreCase = true) }
            ?.sortedBy { it.lastModified() }
            .orEmpty()
    }

    fun pendingUploadBytes(): Long = synchronized(fileLock) {
        pendingDir.listFiles()?.filter { it.isFile && it.extension.equals("log", true) }
            ?.sumOf { it.length() } ?: 0L
    }

    fun oldestPendingAgeMs(now: Long = System.currentTimeMillis()): Long = synchronized(fileLock) {
        val oldest = pendingDir.listFiles()
            ?.filter { it.isFile && it.extension.equals("log", true) }
            ?.minOfOrNull { it.lastModified() } ?: return@synchronized 0L
        (now - oldest).coerceAtLeast(0L)
    }

    /** Never deletes an unacknowledged queue file. Returns true only after absence is verified. */
    fun deletePendingUpload(file: File): Boolean = synchronized(fileLock) {
        if (!isQueueFile(file)) return@synchronized false
        val marker = acknowledgementFile(file)
        if (!file.exists()) {
            if (marker.exists()) marker.delete()
            return@synchronized !file.exists()
        }
        if (!isPendingUploadAcknowledged(file)) return@synchronized false
        val deleted = file.delete()
        val absent = !file.exists()
        if (absent && marker.exists()) marker.delete()
        deleted && absent || absent
    }

    /** Persist a content-bound acknowledgement before any local deletion is attempted. */
    fun markPendingUploadAcknowledged(file: File, content: String): Boolean = synchronized(fileLock) {
        if (!isQueueFile(file) || !file.isFile) return@synchronized false
        val actualDigest = sha256(file.readBytes())
        if (actualDigest != sha256(content.toByteArray(Charsets.UTF_8))) return@synchronized false
        val marker = acknowledgementFile(file)
        val temporary = File(pendingDir, marker.name + ".tmp")
        return@synchronized try {
            if (!pendingDir.exists() && !pendingDir.mkdirs()) return@synchronized false
            FileOutputStream(temporary).use { output ->
                output.write(actualDigest.toByteArray(Charsets.US_ASCII))
                output.fd.sync()
            }
            if (marker.exists() && !marker.delete()) return@synchronized false
            if (!temporary.renameTo(marker)) return@synchronized false
            marker.isFile && marker.readText(Charsets.US_ASCII) == actualDigest
        } catch (_: Exception) {
            runCatching { temporary.delete() }
            false
        }
    }

    /** Acknowledgement is valid only while it matches the exact queued file contents. */
    fun isPendingUploadAcknowledged(file: File): Boolean = synchronized(fileLock) {
        if (!isQueueFile(file) || !file.isFile) return@synchronized false
        val marker = acknowledgementFile(file)
        if (!marker.isFile) return@synchronized false
        val expected = runCatching { marker.readText(Charsets.US_ASCII).trim() }.getOrNull()
            ?: return@synchronized false
        expected.isNotBlank() && expected == sha256(file.readBytes())
    }

    /** Never deletes an unacknowledged queue file. Returns true only after absence is verified. */
    fun deletePendingUpload(file: File): Boolean = synchronized(fileLock) {
        if (!isQueueFile(file)) return@synchronized false
        val marker = acknowledgementFile(file)
        if (!file.exists()) {
            if (marker.exists()) marker.delete()
            return@synchronized !file.exists()
        }
        if (!isPendingUploadAcknowledged(file)) return@synchronized false
        val deleted = file.delete()
        val absent = !file.exists()
        if (absent && marker.exists()) marker.delete()
        deleted && absent || absent
    }

    private fun isQueueFile(file: File): Boolean = runCatching {
        file.parentFile?.canonicalFile == pendingDir.canonicalFile &&
            file.extension.equals("log", ignoreCase = true)
    }.getOrDefault(false)

    private fun acknowledgementFile(file: File): File = File(pendingDir, file.name + ".uploaded")

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

    @Synchronized
    fun read(): String = synchronized(fileLock) {
        if (file.exists()) file.readText(Charsets.UTF_8) else ""
    }

    @Synchronized
    fun clear() = synchronized(fileLock) {
        file.writeText("", Charsets.UTF_8)
        add("INFO", "Журнал очищен")
    }

    fun sizeBytes(): Long = synchronized(fileLock) { file.length() }
}
