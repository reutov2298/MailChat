package ru.mailchat.ut.adapters.gmail

import android.content.Context
import kotlinx.coroutines.suspendCancellableCoroutine
import ru.mailchat.app.McAuth
import ru.mailchat.app.ProfileContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class GmailAuthenticationException(message: String) : Exception(message)

fun interface GmailAccessTokenProvider {
    suspend fun accessToken(forceRefresh: Boolean): String
    suspend fun accessToken(): String = accessToken(forceRefresh = false)
}

/** Reuses the owning profile's encrypted AppAuth state; credentials never enter adapter endpoints or logs. */
class McAuthGmailAccessTokenProvider(
    context: Context,
    profileContext: ProfileContext? = null
) : GmailAccessTokenProvider, AutoCloseable {
    private val auth = McAuth(context.applicationContext, profileContext)

    override suspend fun accessToken(forceRefresh: Boolean): String =
        suspendCancellableCoroutine { continuation ->
            auth.accessToken(forceRefresh) callback@{ access, error ->
                if (!continuation.isActive) return@callback
                if (!access.isNullOrBlank()) continuation.resume(access)
                else continuation.resumeWithException(
                    GmailAuthenticationException(error ?: "Google account is not connected")
                )
            }
        }

    override fun close() {
        auth.close()
    }
}
