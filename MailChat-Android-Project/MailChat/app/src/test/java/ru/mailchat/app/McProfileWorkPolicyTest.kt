package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class McProfileWorkPolicyTest {
    @Test
    fun legacyWorkNamesRemainBackwardCompatible() {
        assertEquals("mc_background_mail_sync_adaptive", McProfileWorkPolicy.syncWorkName(null))
        assertEquals("mc_background_mail_sync_profiled", McProfileWorkPolicy.syncWorkTag(null))
        assertEquals(1001, McProfileWorkPolicy.incomingNotificationId(null))
        assertEquals("mc_incoming", McProfileWorkPolicy.incomingNotificationChannelId(null))
        val legacyOwner = ProfileId.create().value
        assertEquals(1001, McProfileWorkPolicy.incomingNotificationId(legacyOwner, legacyOwner = true))
        assertEquals("mc_incoming", McProfileWorkPolicy.incomingNotificationChannelId(legacyOwner, legacyOwner = true))
    }

    @Test
    fun profileWorkNamesAndTagsAreIndependent() {
        val first = ProfileId.create().value
        val second = ProfileId.create().value
        assertEquals("mc_background_mail_sync_adaptive_profile_$first", McProfileWorkPolicy.syncWorkName(first))
        assertEquals("mc_background_mail_sync_profile_$first", McProfileWorkPolicy.syncWorkTag(first))
        assertNotEquals(McProfileWorkPolicy.syncWorkName(first), McProfileWorkPolicy.syncWorkName(second))
        assertNotEquals(McProfileWorkPolicy.syncWorkTag(first), McProfileWorkPolicy.syncWorkTag(second))
    }

    @Test
    fun incomingNotificationsHaveProfileSpecificIdentityAndChannel() {
        val first = ProfileId.create().value
        val second = ProfileId.create().value
        assertNotEquals(McProfileWorkPolicy.incomingNotificationId(first), McProfileWorkPolicy.incomingNotificationId(second))
        assertNotEquals(McProfileWorkPolicy.incomingNotificationChannelId(first), McProfileWorkPolicy.incomingNotificationChannelId(second))
        assertEquals("mc_incoming_$first", McProfileWorkPolicy.incomingNotificationChannelId(first))
    }
}
