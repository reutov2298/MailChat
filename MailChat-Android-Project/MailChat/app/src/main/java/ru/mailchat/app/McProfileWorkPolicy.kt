package ru.mailchat.app

import android.app.NotificationManager
import android.content.Context
import android.os.Build

/** Stable ownership rules for profile-scoped WorkManager chains and notifications. */
internal object McProfileWorkPolicy {
    const val INPUT_PROFILE_ID = "mc_profile_id"
    const val LEGACY_SYNC_WORK_NAME = "mc_background_mail_sync_adaptive"
    private const val PROFILE_SYNC_WORK_PREFIX = "mc_background_mail_sync_adaptive_"

    fun syncWorkName(profile: ProfileContext): String =
        if (profile.usesLegacyIdentityStorage) LEGACY_SYNC_WORK_NAME
        else PROFILE_SYNC_WORK_PREFIX + profile.profileId.value

    /** Jobs created before profile isolation have no input ID and belong only to legacy owner. */
    fun resolveProfile(profiles: List<ProfileRecord>, requestedProfileId: String?): ProfileRecord? {
        if (requestedProfileId.isNullOrBlank()) {
            return profiles.singleOrNull { it.usesLegacyIdentityStorage }
        }
        val id = runCatching { ProfileId.parse(requestedProfileId) }.getOrNull() ?: return null
        return profiles.singleOrNull { it.id == id }
    }
}

/** Notifications use Android's (tag, id) identity pair, unique per MC profile. */
internal object McProfileNotifications {
    const val NOTIFICATION_ID = 1001
    const val EXTRA_PROFILE_ID = "ru.mailchat.app.extra.PROFILE_ID"
    const val OPEN_FROM_NOTIFICATION_ACTION = "ru.mailchat.app.OPEN_FROM_NOTIFICATION"
    private const val CHANNEL_PREFIX = "mc_incoming_"
    private const val TAG_PREFIX = "mc_profile_"

    fun channelId(profileId: ProfileId): String =
        CHANNEL_PREFIX + profileId.value.replace("-", "")

    fun tag(profileId: ProfileId): String = TAG_PREFIX + profileId.value

    fun cancel(context: Context, profile: ProfileContext) {
        val manager = context.applicationContext
            .getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(tag(profile.profileId), NOTIFICATION_ID)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.deleteNotificationChannel(channelId(profile.profileId))
        }
    }
}
