package ru.mailchat.app

/** Pure policies for bounded, idempotent diagnostics queue processing. */
internal object DiagnosticsUploadPolicy {
    const val MAX_FILES_PER_RUN = 20

    fun batch(files: List<String>): List<String> = files.take(MAX_FILES_PER_RUN)

    fun hasRemainingFiles(totalFiles: Int, processedFiles: Int): Boolean =
        totalFiles > processedFiles

    fun shouldContinueBatch(remainingFiles: Int, failedDeletions: Int): Boolean =
        remainingFiles > 0 && failedDeletions == 0

    fun remotePath(installationId: String, queueFileName: String): String {
        val safeInstallationId = installationId
            .replace(Regex("[^A-Za-z0-9_-]"), "_")
            .trim('.', '_')
        val safeFileName = queueFileName
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.', '_')
        require(safeInstallationId.isNotBlank()) { "installationId is blank" }
        require(safeFileName.isNotBlank() && safeFileName.endsWith(".log")) { "Invalid queue file name" }
        return "logs/$safeInstallationId/$safeFileName"
    }
}

internal object DiagnosticsQueueProgressPolicy {
    fun nextProgressAt(
        previousFiles: Int,
        previousBytes: Long,
        previousProgressAt: Long,
        currentFiles: Int,
        currentBytes: Long,
        now: Long
    ): Long {
        val queueWasResetOrReduced = currentFiles == 0 ||
            previousFiles < 0 ||
            previousProgressAt <= 0L ||
            (previousFiles == 0 && currentFiles > 0) ||
            currentFiles < previousFiles ||
            currentBytes < previousBytes
        return if (queueWasResetOrReduced) now else previousProgressAt
    }

    fun stalledAgeMs(currentFiles: Int, progressAt: Long, now: Long): Long =
        if (currentFiles <= 0 || progressAt <= 0L) 0L else (now - progressAt).coerceAtLeast(0L)
}
