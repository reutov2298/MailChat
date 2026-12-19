package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class McProfileLaunchIntentPolicyTest {
    private val notificationAction = "ru.mailchat.app.action.OPEN_PROFILE_NOTIFICATION"

    @Test fun appliesProfileExtraOnlyToExplicitNotificationAction() {
        assertEquals(
            "profile-secondary",
            McProfileLaunchIntentPolicy.notificationProfileId(
                notificationAction,
                "profile-secondary",
                notificationAction
            )
        )
    }

    @Test fun ignoresStaleProfileExtraOnNormalLaunchOrRecreation() {
        assertNull(
            McProfileLaunchIntentPolicy.notificationProfileId(
                null,
                "profile-secondary",
                notificationAction
            )
        )
        assertNull(
            McProfileLaunchIntentPolicy.notificationProfileId(
                "android.intent.action.MAIN",
                "profile-secondary",
                notificationAction
            )
        )
    }

    @Test fun ignoresBlankNotificationExtra() {
        assertNull(
            McProfileLaunchIntentPolicy.notificationProfileId(
                notificationAction,
                "   ",
                notificationAction
            )
        )
    }
}
