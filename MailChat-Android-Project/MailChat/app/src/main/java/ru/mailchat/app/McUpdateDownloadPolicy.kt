package ru.mailchat.app

import kotlinx.coroutines.sync.Mutex

/**
 * Process-wide gate shared by manual checks, activity instances and WorkManager workers.
 * WorkManager uses the app's default process, so all in-process callers join this gate.
 */
internal object McUpdateOperationGate {
    val mutex = Mutex()
}

internal data class McUpdateContentRange(
    val start: Long,
    val endInclusive: Long,
    val totalBytes: Long?
)

internal object McUpdateDownloadPolicy {
    private val contentRangePattern = Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)")

    fun shouldAppend(httpStatusCode: Int): Boolean = httpStatusCode == 206

    fun parseContentRange(header: String?): McUpdateContentRange? {
        val match = header?.let { contentRangePattern.matchEntire(it.trim()) } ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].takeIf { it != "*" }?.toLongOrNull()
        if (match.groupValues[3] != "*" && total == null) return null
        return McUpdateContentRange(start, end, total)
    }

    fun isValidResumeRange(range: McUpdateContentRange, existingBytes: Long): Boolean =
        existingBytes >= 0L &&
            range.start == existingBytes &&
            range.endInclusive >= range.start &&
            (range.totalBytes == null ||
                (range.totalBytes > range.endInclusive && existingBytes < range.totalBytes))

    fun receivedExpectedRangeEnd(range: McUpdateContentRange, totalDownloadedBytes: Long): Boolean =
        totalDownloadedBytes == range.endInclusive + 1L
}
