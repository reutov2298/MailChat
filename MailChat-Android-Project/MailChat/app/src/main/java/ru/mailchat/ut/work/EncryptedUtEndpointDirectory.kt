package ru.mailchat.ut.work

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import ru.mailchat.app.ProfileContext
import ru.mailchat.app.UtProfileStoragePolicy
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.core.UtEndpointDirectory

/** Encrypted provider address book owned by UT, separate from MC chat storage. */
class EncryptedUtEndpointDirectory(
    context: Context,
    private val profileContext: ProfileContext? = null
) : UtEndpointDirectory {
    private val lock = Any()
    private val preferences by lazy {
        val app = context.applicationContext
        val alias = UtProfileStoragePolicy.endpointMasterKeyAlias(profileContext)
        val builder = if (alias == null) MasterKey.Builder(app) else MasterKey.Builder(app, alias)
        val key = builder.setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            app, UtProfileStoragePolicy.endpointPreferencesName(profileContext), key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun put(recipientNodeId: String, endpoint: AdapterEndpoint) = synchronized(lock) {
        require(recipientNodeId.isNotBlank() && recipientNodeId.length <= 256)
        require(endpoint.adapterId.isNotBlank() && endpoint.endpointId.isNotBlank() && endpoint.opaqueAddress.isNotBlank())
        val root = read()
        val list = root.optJSONArray(recipientNodeId) ?: JSONArray()
        val next = JSONArray()
        for (index in 0 until list.length()) {
            val item = list.optJSONObject(index) ?: continue
            if (item.optString("adapterId") != endpoint.adapterId ||
                item.optString("endpointId") != endpoint.endpointId
            ) next.put(item)
        }
        next.put(JSONObject()
            .put("adapterId", endpoint.adapterId)
            .put("endpointId", endpoint.endpointId)
            .put("opaqueAddress", endpoint.opaqueAddress)
            .put("expiresAtMs", endpoint.expiresAtMs ?: JSONObject.NULL))
        root.put(recipientNodeId, next)
        check(preferences.edit().putString(KEY, root.toString()).commit())
    }

    fun remove(recipientNodeId: String, adapterId: String, endpointId: String): Boolean = synchronized(lock) {
        val root = read()
        val list = root.optJSONArray(recipientNodeId) ?: return@synchronized false
        val next = JSONArray()
        var removed = false
        for (index in 0 until list.length()) {
            val item = list.optJSONObject(index) ?: continue
            if (item.optString("adapterId") == adapterId && item.optString("endpointId") == endpointId) {
                removed = true
            } else next.put(item)
        }
        if (next.length() == 0) root.remove(recipientNodeId) else root.put(recipientNodeId, next)
        if (removed) check(preferences.edit().putString(KEY, root.toString()).commit())
        removed
    }

    override suspend fun findEndpoints(recipientNodeId: String, adapterId: String): List<AdapterEndpoint> =
        synchronized(lock) {
            val root = read()
            val list = root.optJSONArray(recipientNodeId) ?: return@synchronized emptyList()
            val now = System.currentTimeMillis()
            val result = mutableListOf<AdapterEndpoint>()
            val retained = JSONArray()
            for (index in 0 until list.length()) {
                val item = list.optJSONObject(index) ?: continue
                val expiry = if (item.isNull("expiresAtMs")) null else item.optLong("expiresAtMs")
                if (expiry != null && expiry <= now) continue
                retained.put(item)
                if (item.optString("adapterId") == adapterId) {
                    result += AdapterEndpoint(
                        adapterId,
                        item.optString("endpointId"),
                        item.optString("opaqueAddress"),
                        expiry
                    )
                }
            }
            if (retained.length() == 0) root.remove(recipientNodeId) else root.put(recipientNodeId, retained)
            preferences.edit().putString(KEY, root.toString()).apply()
            result
        }

    private fun read(): JSONObject = runCatching {
        JSONObject(preferences.getString(KEY, "{}") ?: "{}")
    }.getOrDefault(JSONObject())

    companion object {
        private const val KEY = "endpoints_v1"
    }
}
