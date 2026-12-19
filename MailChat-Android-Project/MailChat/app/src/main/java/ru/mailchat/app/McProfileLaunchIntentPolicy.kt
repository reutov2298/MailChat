package ru.mailchat.app

/**
 * Notification extras are one-shot launch data, not persistent Activity state.
 * A profile may be selected from an extra only when the Intent has the explicit
 * profile-notification action. This prevents stale extras from affecting recreate().
 */
internal object McProfileLaunchIntentPolicy {
    fun notificationProfileId(
        action: String?,
        extraProfileId: String?,
        expectedNotificationAction: String
    ): String? = extraProfileId?.takeIf {
        action == expectedNotificationAction && it.isNotBlank()
    }
}
