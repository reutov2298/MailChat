package ru.mailchat.app

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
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
        private const val KEY_LAST_UPLOAD_AT = "last_successful_upload_at"
        private const val KEY_QUEUE_FILES = "queue_observed_files"
        private const val KEY_QUEUE_BYTES = "queue_observed_bytes"
        private const val KEY_QUEUE_PROGRESS_AT = "queue_last_progress_at"
        private const val KEY_MODE = "diagnostics_mode"
        private const val MODE_BUILT_IN = "BUILT_IN"
        private const val MODE_CUSTOM = "CUSTOM"
        private const val MODE_DISABLED = "DISABLED"
        internal var testTokenOverride: String? = null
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

    internal var apiBaseUrl: String = "https://api.github.com"
    internal var httpClient: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(30, TimeUnit.SECONDS)
        .build()
    internal var testToken: String? = null
    internal var testInstallationId: String? = null
    internal var testLastSuccessfulUploadAt: Long = 0L
    private var testQueueFiles: Int = -1
    private var testQueueBytes: Long = -1L
    private var testQueueProgressAt: Long = 0L

    private fun storedMode(): String {
        if (testToken != null || testTokenOverride != null) return MODE_CUSTOM
        val saved = prefs.getString(KEY_MODE, null)
        if (saved != null) return saved
        // New release always starts with the embedded credential; old manual PATs are obsolete.
        val migrated = if (BuildConfig.DIAGNOSTICS_GITHUB_TOKEN.isNotBlank()) MODE_BUILT_IN
            else MODE_DISABLED
        prefs.edit().remove("github_token").putString(KEY_MODE, migrated).apply()
        return migrated
    }

    fun mode(): String = storedMode()

    private fun token(): String? {
        (testToken ?: testTokenOverride)?.let { return it }
        return when (storedMode()) {
            MODE_BUILT_IN -> BuildConfig.DIAGNOSTICS_GITHUB_TOKEN.takeIf { it.isNotBlank() }
            MODE_CUSTOM -> prefs.getString("github_token", null)
            else -> null
        }
    }

    fun useBuiltIn() {
        prefs.edit().putString(KEY_MODE, MODE_BUILT_IN).apply()
        McDiagnosticsScheduler.enable(appContext)
    }

    fun disable() {
        prefs.edit().putString(KEY_MODE, MODE_DISABLED).apply()
        McDiagnosticsScheduler.disable(appContext)
    }

    fun useCustomMode() {
        prefs.edit().putString(KEY_MODE, MODE_CUSTOM).apply()
        McDiagnosticsScheduler.enable(appContext)
    }

    val installationId: String
        get() {
            testInstallationId?.let { return it }
            val existing = prefs.getString("installation_id", null)
            if (!existing.isNullOrBlank()) return existing
            val created = UUID.randomUUID().toString().replace("-", "").take(12)
            prefs.edit().putString("installation_id", created).apply()
            return created
        }

    fun isConnected(): Boolean = !token().isNullOrBlank()

    fun lastSuccessfulUploadAt(): Long =
        if (testToken != null) testLastSuccessfulUploadAt else prefs.getLong(KEY_LAST_UPLOAD_AT, 0L)

    fun recordSuccessfulUpload() {
        val now = System.currentTimeMillis()
        if (testToken != null) testLastSuccessfulUploadAt = now
        else prefs.edit().putLong(KEY_LAST_UPLOAD_AT, now).apply()
    }

    /** Returns how long a non-empty queue has remained without measurable progress. */
    fun recordQueueObservation(fileCount: Int, totalBytes: Long, now: Long = System.currentTimeMillis()): Long {
        val previousFiles = if (testToken != null) testQueueFiles else prefs.getInt(KEY_QUEUE_FILES, -1)
        val previousBytes = if (testToken != null) testQueueBytes else prefs.getLong(KEY_QUEUE_BYTES, -1L)
        val previousProgressAt = if (testToken != null) testQueueProgressAt else prefs.getLong(KEY_QUEUE_PROGRESS_AT, 0L)
        val progressAt = DiagnosticsQueueProgressPolicy.nextProgressAt(
            previousFiles, previousBytes, previousProgressAt, fileCount, totalBytes, now
        )
        if (testToken != null) {
            testQueueFiles = fileCount
            testQueueBytes = totalBytes
            testQueueProgressAt = progressAt
        } else {
            prefs.edit()
                .putInt(KEY_QUEUE_FILES, fileCount)
                .putLong(KEY_QUEUE_BYTES, totalBytes)
                .putLong(KEY_QUEUE_PROGRESS_AT, progressAt)
                .apply()
        }
        return DiagnosticsQueueProgressPolicy.stalledAgeMs(fileCount, progressAt, now)
    }

    suspend fun connect(tokenValue: String) = withContext(Dispatchers.IO) {
        val token = tokenValue.trim()
        require(token.startsWith("github_pat_") || token.startsWith("ghp_")) {
            "Введите GitHub Personal Access Token"
        }
        val request = Request.Builder()
            .url("$apiBaseUrl/repos/$REPOSITORY")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("GitHub HTTP ${response.code}: проверьте токен и доступ к приватному репозиторию")
            }
        }
        prefs.edit().putString("github_token", token).putString(KEY_MODE, MODE_CUSTOM).apply()
        McDiagnosticsScheduler.enable(appContext)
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
        prefs.edit().remove("github_token").putString(KEY_MODE, MODE_DISABLED).apply()
        McDiagnosticsScheduler.disable(appContext)
    }

    /**
     * Uses the queue filename as a stable remote identity. If GitHub accepted a previous
     * request but the response was lost, a retry verifies the existing file instead of
     * creating another random path and duplicating the same log.
     */
    suspend fun upload(
        logText: String,
        appVersion: String,
        versionCode: Int,
        queueFileName: String = "manual-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}.log"
    ): String = withContext(Dispatchers.IO) {
        val token = token()
            ?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Сначала подключите GitHub в настройках")

        val safeLog = ("[MC app=$appVersion build=$versionCode device=$installationId]\n" +
            redact(logText)).take(450_000)
        if (safeLog.isBlank()) throw IllegalArgumentException("Журнал пуст")

        val filePath = DiagnosticsUploadPolicy.remotePath(installationId, queueFileName)
        var uploadText = safeLog
        var expectedSha: String? = null
        var lastConflict: String? = null
        repeat(3) { attempt ->
            val encoded = Base64.getEncoder().encodeToString(uploadText.toByteArray(StandardCharsets.UTF_8))
            val payloadJson = JSONObject()
                .put("message", "MC diagnostics: installation $installationId")
                .put("content", encoded)
                .put("branch", "main")
            if (!expectedSha.isNullOrBlank()) payloadJson.put("sha", expectedSha)
            val payload = payloadJson.toString()
            val request = Request.Builder()
                .url("$apiBaseUrl/repos/$REPOSITORY/contents/$filePath")
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .put(payload.toRequestBody("application/vnd.github+json; charset=utf-8".toMediaType()))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val responseText = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val htmlUrl = runCatching {
                        JSONObject(responseText).optJSONObject("content")?.optString("html_url")
                    }.getOrNull()
                    return@withContext if (htmlUrl.isNullOrBlank()) "HTTP ${response.code}: журнал загружен: $filePath"
                    else "HTTP ${response.code}: журнал загружен: $htmlUrl"
                }
                if (response.code == 409 || response.code == 422) {
                    // Re-read the exact path and its current blob SHA after a concurrent ref update.
                    val remote = readExistingFile(token, filePath)
                    if (remote != null && (sameUploadPayload(remote.content, uploadText) || remote.content.endsWith(safeLog))) {
                        return@withContext "HTTP 200: already stored $filePath"
                    }
                    if (remote != null) {
                        // Preserve both payloads rather than overwrite a concurrent writer.
                        uploadText = remote.content.trimEnd() + "\n\n" + safeLog
                        expectedSha = remote.sha
                        lastConflict = "HTTP ${response.code}: refreshed blob SHA ${remote.sha.take(12)}; retrying merged content"
                        traceUploadConflict(attempt + 1, filePath, remote.sha)
                    } else {
                        expectedSha = null
                        lastConflict = "HTTP ${response.code}: target path absent after refetch"
                        if (attempt < 2) {
                            traceUploadConflict(attempt + 1, filePath, null)
                            delay(350L * (attempt + 1))
                        }
                    }
                } else {
                    throw IOException("GitHub HTTP ${response.code}: ${responseText.take(300)}")
                }
            }
        }
        throw IOException("GitHub upload conflict after 3 attempts: ${lastConflict ?: "unknown conflict"}")
    }

    private fun sameUploadPayload(existing: String, expected: String): Boolean {
        val existingHeader = existing.substringBefore('\n')
        val expectedBody = expected.substringAfter('\n', "")
        val existingBody = existing.substringAfter('\n', "")
        return existingHeader.contains("device=$installationId]") && existingBody == expectedBody
    }

    private data class ExistingRemoteFile(val sha: String, val content: String)

    private fun traceUploadConflict(attempt: Int, path: String, sha: String?) {
        android.util.Log.w("MCDiagnostics", "DIAGNOSTICS_UPLOAD_CONFLICT_RETRY attempt=$attempt path=$path currentSha=${sha ?: "absent"}")
    }

    private fun readExistingFile(token: String, filePath: String): ExistingRemoteFile? {
        val request = Request.Builder()
            .url("$apiBaseUrl/repos/$REPOSITORY/contents/$filePath")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (response.code == 404) return null
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("GitHub verification HTTP ${response.code}: ${body.take(200)}")
            }
            val encoded = JSONObject(body).optString("content").replace("\n", "")
            if (encoded.isBlank()) return null
            val sha = JSONObject(body).optString("sha")
            if (sha.isBlank()) return null
            return ExistingRemoteFile(sha, String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8))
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
