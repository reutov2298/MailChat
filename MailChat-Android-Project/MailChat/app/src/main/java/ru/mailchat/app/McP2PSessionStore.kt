package ru.mailchat.app

import android.content.Context
import org.json.JSONObject
import java.util.UUID

/**
 * Durable deduplication shared by the foreground sync and WorkManager handlers.
 * The claim is committed before either handler performs network work.
 */
class McP2PSessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("mc_p2p_sessions", Context.MODE_PRIVATE)

    fun claimRequest(sessionId: String, source: String): Boolean = claim("request", sessionId, source)
    fun claimResponse(sessionId: String, source: String): Boolean = claim("response", sessionId, source)
    fun completeRequest(sessionId: String) = complete("request", sessionId)
    fun completeResponse(sessionId: String) = complete("response", sessionId)
    fun releaseRequest(sessionId: String) = release("request", sessionId)
    fun releaseResponse(sessionId: String) = release("response", sessionId)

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

    private fun readStates(): JSONObject =
        runCatching { JSONObject(prefs.getString(STATE_KEY, "{}") ?: "{}") }.getOrDefault(JSONObject())

    private fun trim(states: JSONObject) {
        val keys = states.keys().asSequence().toList()
        if (keys.size <= MAX_SESSIONS * 2) return
        val oldest = keys.sortedBy { states.optJSONObject(it)?.optLong("updatedAt", 0L) ?: 0L }
        oldest.take(keys.size - MAX_SESSIONS * 2).forEach { states.remove(it) }
    }

    companion object {
        private const val STATE_KEY = "session_states_v2"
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
