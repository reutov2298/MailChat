package ru.mailchat.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import net.openid.appauth.*
import java.util.concurrent.ConcurrentHashMap

class McAuth private constructor(
    private val context: Context,
    private val preferencesName: String,
    private val masterKeyAlias: String?,
    private val profileMarker: String,
    private val allowUnmarkedLegacyCallback: Boolean
) {
    constructor(context: Context) : this(context, null)

    constructor(context: Context, profileContext: ProfileContext?) : this(
        context.applicationContext,
        McAuthStoragePolicy.preferencesName(profileContext),
        McAuthStoragePolicy.masterKeyAlias(profileContext),
        profileContext?.profileId?.value ?: LEGACY_PROFILE_MARKER,
        profileContext == null || profileContext.usesLegacyIdentityStorage
    )

    companion object {
        const val EXTRA_PROFILE_ID = "ru.mailchat.app.EXTRA_OAUTH_PROFILE_ID"
        private const val LEGACY_PROFILE_MARKER = "legacy"

        // Activity and WorkManager instances for the same profile share refresh coordination.
        // Different profiles never wait on or receive one another's token callbacks.
        private class RefreshCoordinator {
            val lock = Any()
            var inProgress = false
            val waiters = mutableListOf<(String?, String?) -> Unit>()
        }

        private val refreshCoordinators = ConcurrentHashMap<String, RefreshCoordinator>()
    }

    private val refreshCoordinator: RefreshCoordinator
        get() = refreshCoordinators.getOrPut(preferencesName) { RefreshCoordinator() }

    private val service = AuthorizationService(context)
    private val config = AuthorizationServiceConfiguration(
        Uri.parse(GmailConfig.AUTHORIZATION_ENDPOINT), Uri.parse(GmailConfig.TOKEN_ENDPOINT)
    )
    private val prefs by lazy {
        val key = if (masterKeyAlias == null) {
            // Keep the historical default alias for legacy installations.
            MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        } else {
            MasterKey.Builder(context, masterKeyAlias)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
        }
        EncryptedSharedPreferences.create(
            context, preferencesName, key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun start(activity: MainActivity) {
        require(GmailConfig.CLIENT_ID.isNotBlank() && !GmailConfig.CLIENT_ID.startsWith("REPLACE")) {
            "Не настроен Google OAuth Client ID. Добавьте GOOGLE_OAUTH_CLIENT_ID в GitHub Actions Variables."
        }
        val request = AuthorizationRequest.Builder(config, GmailConfig.CLIENT_ID,
            ResponseTypeValues.CODE, Uri.parse(GmailConfig.REDIRECT_URI))
            .setScope(GmailConfig.SCOPE)
            .let { builder ->
                val verifier = CodeVerifierUtil.generateRandomCodeVerifier()
                builder.setCodeVerifier(verifier, CodeVerifierUtil.deriveCodeVerifierChallenge(verifier), CodeVerifierUtil.getCodeVerifierChallengeMethod())
                builder.build()
            }
        val callbackIntent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_PROFILE_ID, profileMarker)
        val requestCode = if (profileMarker == LEGACY_PROFILE_MARKER) 0
            else (profileMarker.hashCode() and 0x7fffffff).coerceAtLeast(1)
        val pending = PendingIntent.getActivity(context, requestCode, callbackIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        service.performAuthorizationRequest(request, pending)
    }

    fun handle(intent: Intent, callback: (String?, String?) -> Unit): Boolean {
        val response = AuthorizationResponse.fromIntent(intent)
        val error = AuthorizationException.fromIntent(intent)
        if (response == null && error == null) return false

        val callbackProfile = intent.getStringExtra(EXTRA_PROFILE_ID)
        if (!McAuthCallbackProfilePolicy.accepts(
                profileMarker,
                callbackProfile,
                allowUnmarkedLegacyCallback
            )
        ) {
            callback(null, "Ответ OAuth относится к другому профилю MC; авторизация не сохранена")
            return true
        }
        if (response == null) {
            callback(null, error?.errorDescription ?: "Ошибка OAuth")
            return true
        }
        service.performTokenRequest(response.createTokenExchangeRequest()) { tokenResponse, tokenError ->
            if (tokenResponse != null) {
                val state = AuthState(response, tokenResponse, tokenError)
                val saved = runCatching {
                    prefs.edit().putString("auth_state", state.jsonSerializeString()).commit()
                }.getOrDefault(false)
                if (saved) callback(tokenResponse.accessToken, null)
                else callback(null, "Не удалось надёжно сохранить авторизацию этого профиля")
            } else {
                callback(null, tokenError?.errorDescription ?: "Не удалось получить токен")
            }
        }
        return true
    }

    fun accessToken(forceRefresh: Boolean = false, callback: (String?, String?) -> Unit) {
        val coordinator = refreshCoordinator
        val shouldStart = synchronized(coordinator.lock) {
            coordinator.waiters.add(callback)
            if (coordinator.inProgress) false else {
                coordinator.inProgress = true
                true
            }
        }
        if (!shouldStart) return

        fun finish(access: String?, error: String?) {
            val callbacks = synchronized(coordinator.lock) {
                coordinator.inProgress = false
                coordinator.waiters.toList().also { coordinator.waiters.clear() }
            }
            callbacks.forEach { waiter -> runCatching { waiter(access, error) } }
        }

        try {
            val json = prefs.getString("auth_state", null)
            if (json == null) {
                finish(null, "Аккаунт Google не подключён")
                return
            }
            val state = AuthState.jsonDeserialize(json)
            if (forceRefresh) state.needsTokenRefresh = true
            state.performActionWithFreshTokens(service) { access, _, ex ->
                if (access != null) {
                    // Persist the updated refresh/access-token state before waking profile-local callers.
                    val saved = prefs.edit().putString("auth_state", state.jsonSerializeString()).commit()
                    if (saved) finish(access, null)
                    else finish(null, "Не удалось сохранить обновлённую авторизацию профиля")
                } else {
                    finish(null, ex?.errorDescription ?: ex?.message ?: "Не удалось обновить авторизацию")
                }
            }
        } catch (e: Exception) {
            finish(null, e.message ?: "Ошибка сохранённой авторизации")
        }
    }

    fun isConnected(): Boolean = prefs.getString("auth_state", null) != null
    fun disconnect() { prefs.edit().clear().commit() }
    fun close() { service.dispose() }
}
