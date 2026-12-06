package ru.mailchat.app

import android.content.Context
import java.io.File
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
                            "bytes=${rotated.length()} reason=ACTIVE_SIZE_LIMIT\\n",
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

    fun deletePendingUpload(file: File): Boolean = synchronized(fileLock) {
        if (file.parentFile?.canonicalFile == pendingDir.canonicalFile) file.delete() else false
    }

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
