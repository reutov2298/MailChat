package ru.mailchat.app

import android.content.Context
import android.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class McP2PSessionProfileIsolationTest {
    private fun context(): Context = RuntimeEnvironment.getApplication() as Context

    private fun profile(): ProfileContext {
        val now = System.currentTimeMillis().coerceAtLeast(1L)
        return ProfileContext(
            ProfileRecord(
                id = ProfileId.create(),
                utNamespace = "ut-test",
                displayName = "Test",
                createdAt = now,
                updatedAt = now,
                usesLegacyIdentityStorage = false
            )
        )
    }

    @Test
    fun requestClaimsAreIndependentAcrossProfilesAndPersistAcrossStoreInstances() {
        val context = context()
        val first = profile()
        val second = profile()
        val sessionId = UUID.randomUUID().toString()

        assertTrue(McP2PSessionStore(context, first).claimRequest(sessionId, "foreground"))
        assertTrue(McP2PSessionStore(context, second).claimRequest(sessionId, "worker"))
        assertFalse(McP2PSessionStore(context, first).claimRequest(sessionId, "worker"))
        assertFalse(McP2PSessionStore(context, second).claimRequest(sessionId, "foreground"))
    }

    @Test
    fun monitorStateIsVisibleOnlyInsideItsOwningProfile() {
        val context = context()
        val first = profile()
        val second = profile()
        val sessionId = UUID.randomUUID().toString()

        McP2PSessionStore(context, first).saveMonitorState(
            sessionId = sessionId,
            peerEmail = "peer@example.com",
            role = "initiator",
            stage = "connected",
            statusText = "connected",
            startedAt = 1L,
            transport = "IPv4/UDP"
        )

        assertNotNull(McP2PSessionStore(context, first).monitorState("peer@example.com"))
        assertNull(McP2PSessionStore(context, second).monitorState("peer@example.com"))
    }

    @Test
    fun handshakeReplayLedgerIsIndependentPerProfile() {
        val context = context()
        val first = profile()
        val second = profile()
        val sessionId = UUID.randomUUID().toString()
        val nonce = Base64.encodeToString(ByteArray(32) { it.toByte() }, Base64.NO_WRAP)

        assertTrue(McP2PSessionStore(context, first).claimHandshakeOffer(
            sessionId, "peer@example.com", nonce
        ))
        assertFalse(McP2PSessionStore(context, first).claimHandshakeOffer(
            sessionId, "peer@example.com", nonce
        ))
        assertTrue(McP2PSessionStore(context, second).claimHandshakeOffer(
            sessionId, "peer@example.com", nonce
        ))
        assertEquals(
            "mc_p2p_sessions_profile_${first.profileId.value}",
            McP2PSessionStoragePolicy.preferencesName(first)
        )
    }
}
