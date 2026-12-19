package ru.mailchat.app

/**
 * Manual profile switching stays unavailable until two-device isolation acceptance passes.
 * Notification-driven activation remains profile-scoped and is handled separately.
 */
internal object McProfileUiPolicy {
    const val MANUAL_SWITCHING_ENABLED = false
}
