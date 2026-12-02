package ru.mailchat.app

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Temporary GitHub log uploader for MC development builds. */
class McDiagnostics(context: Context) {
    companion object {
        private const val REPOSITORY = "reutov2298/MailChat-Diagnostics"
        private const val PREFS = "mc_diagnostics"
    }

    private val appContext = context.applicationContext
    private val prefs by lazy {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            PREFS,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private val client = OkHttpClient.Builder()
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    val installationId: String
        get() {
            val existing = prefs.getString("installation_id", null)
            if (!existing.isNullOrBlank()) return existing
            val created = UUID.randomUUID().toString().replace("-", "").take(12)
            prefs.edit().putString("installation_id", created).apply()
            return created
        }

    fun isConnected(): Boolean = !prefs.getString("github_token", null).isNullOrBlank()

    suspend fun connect(tokenValue: String) = withContext(Dispatchers.IO) {
        val token = tokenValue.trim()
        require(token.startsWith("github_pat_") || token.startsWith("ghp_")) {
            "Введите GitHub Personal Access Token"
        }
        val request = Request.Builder()
            .url("https://api.github.com/repos/$REPOSITORY")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("GitHub HTTP ${response.code}: проверьте токен и доступ к приватному репозиторию")
            }
        }
        prefs.edit().putString("github_token", token).apply()
        McDiagnosticsScheduler.scheduleImmediate(appContext)
    }

    /** Returns the previous app version when this launch follows an update. */
    fun recordAppStart(appVersion: String, versionCode: Int): String? {
        val previousCode = prefs.getInt("last_version_code", -1)
        val previousName = prefs.getString("last_version_name", "").orEmpty()
        prefs.edit()
            .putInt("last_version_code", versionCode)
            .putString("last_version_name", appVersion)
            .apply()
        return if (previousCode > 0 && (previousCode != versionCode || previousName != appVersion)) {
            "$previousName (build $previousCode)"
        } else null
    }

    fun markCrash() {
        prefs.edit().putBoolean("pending_crash", true).commit()
    }

    fun consumeCrashMarker(): Boolean {
        val crashed = prefs.getBoolean("pending_crash", false)
        if (crashed) prefs.edit().remove("pending_crash").commit()
        return crashed
    }

    fun disconnect() {
        prefs.edit().remove("github_token").apply()
    }

    suspend fun upload(logText: String, appVersion: String, versionCode: Int): String =
        withContext(Dispatchers.IO) {
            val token = prefs.getString("github_token", null)
                ?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Сначала подключите GitHub в настройках")

            val safeLog = ("[MC app=$appVersion build=$versionCode device=$installationId]\n" +
                redact(logText)).take(450_000)
            if (safeLog.isBlank()) throw IllegalArgumentException("Журнал пуст")

            val utc = SimpleDateFormat("yyyy/MM/dd/yyyyMMdd-HHmmss", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date())
            val sessionId = UUID.randomUUID().toString().replace("-", "").take(8)
            val filePath = "logs/$installationId/$utc-$sessionId.log"
            val encoded = Base64.getEncoder().encodeToString(safeLog.toByteArray(StandardCharsets.UTF_8))
            val payload = JSONObject()
                .put("message", "MC diagnostics: installation $installationId")
                .put("content", encoded)
                .put("branch", "main")
                .toString()

            val request = Request.Builder()
                .url("https://api.github.com/repos/$REPOSITORY/contents/$filePath")
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .put(payload.toRequestBody("application/vnd.github+json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                val responseText = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("GitHub HTTP ${response.code}: ${responseText.take(300)}")
                }
                val htmlUrl = runCatching {
                    JSONObject(responseText).optJSONObject("content")?.optString("html_url")
                }.getOrNull()
                if (htmlUrl.isNullOrBlank()) "HTTP ${response.code}: журнал загружен: $filePath"
                else "HTTP ${response.code}: журнал загружен: $htmlUrl"
            }
        }

    private fun redact(value: String): String {
        var safe = value
        safe = safe.replace(Regex("(?i)[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}"), "[EMAIL]")
        safe = safe.replace(Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/-]+=*"), "Bearer [REDACTED]")
        safe = safe.replace(Regex("gh[pousr]_[A-Za-z0-9_]{20,}"), "[REDACTED_TOKEN]")
        safe = safe.replace(
            Regex("(?i)(access_token|refresh_token|id_token|client_secret|authorization)(\\s*[:=]\\s*)[^\\s,;]+"),
            "\$1\$2[REDACTED]"
        )
        return safe
    }
}
