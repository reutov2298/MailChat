package ru.mailchat.app

/** Pure policies shared by foreground sync, background scheduling and account persistence. */
internal object McSyncBehaviorPolicy {
    fun shouldPlayIncomingSound(messageType: String, alreadyExists: Boolean): Boolean =
        messageType == "text" && !alreadyExists

    fun backgroundDelaySeconds(
        screenInteractive: Boolean,
        minimizedSeconds: Int,
        closedSeconds: Int
    ): Long = if (screenInteractive) {
        minimizedSeconds.coerceIn(5, 86_400).toLong()
    } else {
        closedSeconds.coerceIn(60, 604_800).toLong()
    }

    fun accountChanged(previousEmail: String, nextEmail: String): Boolean =
        !previousEmail.trim().equals(nextEmail.trim(), ignoreCase = true)
}
