package ru.mailchat.app

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class McLogger(context: Context) {
    companion object { private val fileLock = Any() }
    private val file = File(context.filesDir, "mc.log")
    private val pendingDir = File(context.filesDir, "diagnostics-pending")

    @Volatile
    var onErrorLogged: (() -> Unit)? = null

    @Synchronized
    fun add(message: String) = add("INFO", message)

    @Synchronized
    fun debug(message: String) = add("DEBUG", message)

    @Synchronized
    fun info(message: String) = add("INFO", message)

    @Synchronized
    fun warn(message: String) = add("WARN", message)

    @Synchronized
    fun error(message: String) = add("ERROR", message)

    @Synchronized
    fun server(message: String) = add("SERVER", message)

    @Synchronized
    fun add(level: String, message: String) {
        var shouldScheduleUpload = false
        synchronized(fileLock) {
            val safeLevel = level.uppercase(Locale.ROOT).takeIf {
                it in setOf("DEBUG", "INFO", "WARN", "ERROR", "SERVER")
            } ?: "INFO"
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault()).format(Date())
            file.appendText("$stamp [$safeLevel] $message\n", Charsets.UTF_8)

            if (file.length() > 512 * 1024) {
                val tail = file.readLines().takeLast(1500).joinToString("\n", postfix = "\n")
                file.writeText(tail, Charsets.UTF_8)
            }
            shouldScheduleUpload = safeLevel == "ERROR"
        }
        if (shouldScheduleUpload) runCatching { onErrorLogged?.invoke() }
    }

    /** Atomically moves the active log into a durable upload queue. */
    fun rotateForUpload(): File? = synchronized(fileLock) {
        if (!file.exists() || file.length() == 0L) return@synchronized null
        if (!pendingDir.exists() && !pendingDir.mkdirs()) return@synchronized null
        val pending = File(
            pendingDir,
            "mc-${System.currentTimeMillis()}-${java.util.UUID.randomUUID().toString().take(8)}.log"
        )
        if (!file.renameTo(pending)) return@synchronized null
        runCatching { file.createNewFile() }
        pending
    }

    fun pendingUploadFiles(): List<File> = synchronized(fileLock) {
        pendingDir.listFiles()
            ?.filter { it.isFile && it.extension.equals("log", ignoreCase = true) }
            ?.sortedBy { it.lastModified() }
            .orEmpty()
    }

    fun deletePendingUpload(file: File) = synchronized(fileLock) {
        if (file.parentFile?.canonicalFile == pendingDir.canonicalFile) {
            file.delete()
        }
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
