package ru.mailchat.app

/** Three-minute post-send polling schedule shared by foreground and background sync. */
internal object McFastPollPolicy {
    const val WINDOW_MS = 180_000L

    fun intervalSeconds(startedAtMillis: Long, nowMillis: Long = System.currentTimeMillis()): Int? {
        if (startedAtMillis <= 0L) return null
        val elapsed = (nowMillis - startedAtMillis).coerceAtLeast(0L)
        return when {
            elapsed < 60_000L -> 5
            elapsed < 120_000L -> 10
            elapsed < WINDOW_MS -> 20
            else -> null
        }
    }
}
