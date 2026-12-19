package ru.mailchat.app

/**
 * Manual profile switching is enabled for controlled profile lifecycle acceptance. Cross-device isolation acceptance remains outstanding.
 * Notification-driven activation remains profile-scoped and is handled separately.
 */
internal object McProfileUiPolicy {
    const val MANUAL_SWITCHING_ENABLED = true
}
