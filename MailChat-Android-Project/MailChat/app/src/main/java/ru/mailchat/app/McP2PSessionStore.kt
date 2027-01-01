package ru.mailchat.app

import android.content.Context
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/**
 * Durable deduplication shared by the foreground sync and WorkManager handlers.
 * The claim is committed before either handler performs network work.
 */
internal object McP2PSessionStoragePolicy {
    const val LEGACY_PREFERENCES = "mc_p2p_sessions"
    private const val PROFILE_PREFIX = "mc_p2p_sessions_profile_"

    fun preferencesName(profile: ProfileContext?): String {
        if (profile == null || profile.usesLegacyIdentityStorage) return LEGACY_PREFERENCES
        return PROFILE_PREFIX + profile.profileId.value
    }
}

class McP2PSessionStore(context: Context, profile: ProfileContext? = null) {
    private val prefs = context.applicationContext.getSharedPreferences(
        McP2PSessionStoragePolicy.preferencesName(profile),
        Context.MODE_PRIVATE
    )

    fun claimRequest(sessionId: String, source: String): Boolean = claim("request", sessionId, source)
    fun claimResponse(sessionId: String, source: String): Boolean = claim("response", sessionId, source)
    fun completeRequest(sessionId: String) = complete("request", sessionId)
    fun completeResponse(sessionId: String) = complete("response", sessionId)
    fun releaseRequest(sessionId: String) = release("request", sessionId)
    fun releaseResponse(sessionId: String) = release("response", sessionId)

    /** Persistently rejects replayed signed offers, including after process restart. */
    fun claimHandshakeOffer(sessionId: String, peerEmail: String, nonce: String): Boolean = synchronized(LOCK) {
        if (runCatching { UUID.fromString(sessionId) }.isFailure) return@synchronized false
        val nonceBytes = runCatching { Base64.getDecoder().decode(nonce) }.getOrNull()
            ?: return@synchronized false
        if (nonceBytes.size != 32) return@synchronized false
        val identity = listOf(sessionId, peerEmail.trim().lowercase(), nonce).joinToString("\n")
        val key = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val now = System.currentTimeMillis()
        val consumedRaw = prefs.getString(HANDSHAKE_OFFERS_KEY, null)
        val consumed = try {
            if (consumedRaw == null) JSONObject() else JSONObject(consumedRaw)
        } catch (error: Exception) {
            throw IllegalStateException(
                "P2P handshake replay ledger is damaged; refusing offer",
                error
            )
        }
        if (consumed.has(key)) return@synchronized false
        val cutoff = now - HANDSHAKE_OFFER_RETENTION_MS
        consumed.keys().asSequence().toList().forEach { oldKey ->
            if (consumed.optLong(oldKey, 0L) < cutoff) consumed.remove(oldKey)
        }
        if (consumed.length() >= MAX_HANDSHAKE_OFFERS) {
            val oldest = consumed.keys().asSequence().sortedBy { consumed.optLong(it, 0L) }
                .take(consumed.length() - MAX_HANDSHAKE_OFFERS + 1).toList()
            oldest.forEach { consumed.remove(it) }
        }
        consumed.put(key, now)
        prefs.edit().putString(HANDSHAKE_OFFERS_KEY, consumed.toString()).commit()
    }

    fun saveMonitorState(
        sessionId: String,
        peerEmail: String,
        role: String,
        stage: String,
        statusText: String,
        startedAt: Long,
        transport: String = "",
        rttMs: Long? = null,
        packetsSent: Int = 0,
        packetsReceived: Int = 0,
        lostPackets: Int = 0,
        bytesSent: Long = 0L,
        bytesReceived: Long = 0L,
        sendBytesPerSecond: Long = 0L,
        receiveBytesPerSecond: Long = 0L
    ) = synchronized(LOCK) {
        val state = JSONObject()
            .put("sessionId", sessionId)
            .put("peerEmail", peerEmail.trim().lowercase())
            .put("role", role)
            .put("stage", stage)
            .put("status", statusText.take(500))
            .put("startedAt", startedAt)
            .put("transport", transport)
            .put("rttMs", rttMs ?: JSONObject.NULL)
            .put("packetsSent", packetsSent)
            .put("packetsReceived", packetsReceived)
            .put("lostPackets", lostPackets)
            .put("bytesSent", bytesSent.coerceAtLeast(0L))
            .put("bytesReceived", bytesReceived.coerceAtLeast(0L))
            .put("sendBytesPerSecond", sendBytesPerSecond.coerceAtLeast(0L))
            .put("receiveBytesPerSecond", receiveBytesPerSecond.coerceAtLeast(0L))
            .put("updatedAt", System.currentTimeMillis())
        check(prefs.edit().putString(MONITOR_STATE_KEY, state.toString()).commit()) {
            "Не удалось сохранить состояние P2P-монитора"
        }
    }

    fun monitorState(peerEmail: String): JSONObject? = synchronized(LOCK) {
        val state = runCatching { JSONObject(prefs.getString(MONITOR_STATE_KEY, "{}") ?: "{}") }.getOrNull()
            ?: return@synchronized null
        if (!state.optString("peerEmail").equals(peerEmail.trim(), true)) return@synchronized null
        state
    }

    private fun claim(phase: String, sessionId: String, source: String): Boolean = synchronized(LOCK) {
        if (runCatching { UUID.fromString(sessionId) }.isFailure) return@synchronized false
        val now = System.currentTimeMillis()
        val states = readStates()
        val key = phase + ":" + sessionId
        val current = states.optJSONObject(key)
        val status = current?.optString("status")
        val updatedAt = current?.optLong("updatedAt", 0L) ?: 0L
        val legacy = prefs.getStringSet("handled_requests", emptySet())?.toSet().orEmpty()
        if (phase == "request" && sessionId in legacy) return@synchronized false
        if (!McP2PSessionClaimPolicy.shouldClaim(status, updatedAt, now)) return@synchronized false
        states.put(key, JSONObject().put("status", "IN_PROGRESS").put("updatedAt", now).put("source", source.take(32)))
        trim(states)
        prefs.edit().putString(STATE_KEY, states.toString()).commit()
    }

    private fun complete(phase: String, sessionId: String) = synchronized(LOCK) {
        val states = readStates()
        states.put(phase + ":" + sessionId, JSONObject().put("status", "DONE").put("updatedAt", System.currentTimeMillis()))
        trim(states)
        val editor = prefs.edit().putString(STATE_KEY, states.toString())
        if (phase == "request") {
            val legacy = prefs.getStringSet("handled_requests", emptySet())?.toMutableSet() ?: mutableSetOf()
            legacy.add(sessionId)
            editor.putStringSet("handled_requests", legacy.toList().takeLast(MAX_SESSIONS).toSet())
        }
        editor.commit()
    }

    private fun release(phase: String, sessionId: String) = synchronized(LOCK) {
        val states = readStates()
        val key = phase + ":" + sessionId
        if (states.optJSONObject(key)?.optString("status") == "IN_PROGRESS") {
            states.put(key, JSONObject().put("status", "FAILED").put("updatedAt", System.currentTimeMillis()))
            prefs.edit().putString(STATE_KEY, states.toString()).commit()
        }
    }

    private fun readStates(): JSONObject {
        val raw = prefs.getString(STATE_KEY, null) ?: return JSONObject()
        return try {
            JSONObject(raw)
        } catch (error: Exception) {
            throw IllegalStateException(
                "P2P session claim ledger is damaged; refusing operation",
                error
            )
        }
    }

    private fun trim(states: JSONObject) {
        val keys = states.keys().asSequence().toList()
        if (keys.size <= MAX_SESSIONS * 2) return
        val oldest = keys.sortedBy { states.optJSONObject(it)?.optLong("updatedAt", 0L) ?: 0L }
        oldest.take(keys.size - MAX_SESSIONS * 2).forEach { states.remove(it) }
    }

    companion object {
        private const val STATE_KEY = "session_states_v2"
        private const val MONITOR_STATE_KEY = "monitor_state_v1"
        private const val HANDSHAKE_OFFERS_KEY = "consumed_handshake_offers_v1"
        private const val MAX_HANDSHAKE_OFFERS = 512
        private const val HANDSHAKE_OFFER_RETENTION_MS = 7L * 24L * 60L * 60L * 1000L
        private const val MAX_SESSIONS = 100
        private val LOCK = Any()
    }
}

internal object McP2PSessionClaimPolicy {
    const val IN_PROGRESS_LEASE_MS = 120_000L

    fun shouldClaim(status: String?, updatedAt: Long, now: Long): Boolean = when (status) {
        null, "FAILED" -> true
        "IN_PROGRESS" -> now - updatedAt > IN_PROGRESS_LEASE_MS
        "DONE" -> false
        else -> true
    }
}


/** Deterministic arbitration when both peers initiate P2P at nearly the same time. */
internal object McP2PSessionCollisionPolicy {
    fun shouldKeepLocalInitiator(localEmail: String, remoteEmail: String): Boolean {
        val local = localEmail.trim().lowercase()
        val remote = remoteEmail.trim().lowercase()
        return local.isNotBlank() && remote.isNotBlank() && local < remote
    }
}
