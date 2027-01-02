package ru.mailchat.app

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.android.apksig.ApkVerifier
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal fun mcUpdateProgressPercent(downloadedBytes: Long, totalBytes: Long): Int {
    if (totalBytes <= 0L) return 0
    return ((downloadedBytes.coerceIn(0L, totalBytes).toDouble() / totalBytes.toDouble()) * 100.0)
        .toInt().coerceIn(0, 100)
}

data class McUpdateEntry(
    val versionName: String,
    val versionCode: Int,
    val added: List<String>,
    val fixed: List<String>,
    val changed: List<String>
)

data class McUpdateResult(
    val history: List<McUpdateEntry>,
    val latestVersionName: String,
    val latestVersionCode: Int,
    val apkFile: File
)

class McUpdateManager(context: Context) {
    companion object {
        const val ACTION_OPEN_UPDATE = "ru.mailchat.app.OPEN_UPDATE"
        private const val REPOSITORY = "reutov2298/MailChat-Releases"
        private const val PREFS = "mc_diagnostics"
        private const val KEY_PENDING_UPDATE = "pending_mc_update"
        private const val KEY_AUTO_UPDATE = "automatic_updates_enabled"
        private const val KEY_AUTO_UPDATE_INTERVAL_MINUTES = "automatic_update_interval_minutes"
        private const val KEY_NOTIFIED_UPDATE_VERSION = "notified_update_version_code"
        private const val KEY_INSTALL_EXPECTED_BUILD = "install_expected_build"
        private const val CHANNEL_ID = "mc_updates"
        private const val NOTIFICATION_ID = 7301
    }

    private val app = context.applicationContext
    private val logger = McLogger(app)
    private val client = OkHttpClient.Builder()
        .callTimeout(90, TimeUnit.SECONDS)
        .connectTimeout(20, TimeUnit.SECONDS)
        .build()

    // APK downloads are independent from short GitHub API calls.
    private val downloadClient = OkHttpClient.Builder()
        .callTimeout(30, TimeUnit.MINUTES)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.MINUTES)
        .build()

    private val prefs by lazy {
        val key = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            app, PREFS, key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun automaticEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_UPDATE, true)
    fun autoUpdateIntervalMinutes(): Int = prefs.getInt(KEY_AUTO_UPDATE_INTERVAL_MINUTES, 15).coerceIn(15, 525600)
    fun setAutoUpdateIntervalMinutes(minutes: Int) {
        require(minutes in 15..525600)
        prefs.edit().putInt(KEY_AUTO_UPDATE_INTERVAL_MINUTES, minutes).apply()
        logger.info("MC_UPDATE_INTERVAL_SAVED intervalMinutes=" + minutes)
        schedulePeriodic()
    }
    fun setAutomaticEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_UPDATE, enabled).apply()
        logger.info("MC_UPDATE_AUTOMATIC_ENABLED enabled=" + enabled)
        if (enabled) schedulePeriodic()
        else androidx.work.WorkManager.getInstance(app).cancelUniqueWork("mc-automatic-update-check")
    }
    fun schedulePeriodic() {
        if (!automaticEnabled()) { logger.info("MC_UPDATE_SCHEDULE_SKIPPED reason=disabled"); return }
        val interval = autoUpdateIntervalMinutes()
        val request = androidx.work.PeriodicWorkRequestBuilder<McUpdateWorker>(interval.toLong(), TimeUnit.MINUTES)
            .setConstraints(androidx.work.Constraints.Builder().setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build())
            .build()
        androidx.work.WorkManager.getInstance(app).enqueueUniquePeriodicWork(
            "mc-automatic-update-check", androidx.work.ExistingPeriodicWorkPolicy.UPDATE, request
        )
        logger.info("MC_UPDATE_SCHEDULED workId=" + request.id + " intervalMinutes=" + interval + " networkConstraint=CONNECTED")
    }
    fun recordInstallOutcomeOnAppStart() {
        val expected = prefs.getInt(KEY_INSTALL_EXPECTED_BUILD, 0)
        if (expected <= 0) return
        val installed = BuildConfig.VERSION_CODE >= expected
        val outcome = if (installed) "installed" else "installer_returned_without_update"
        logger.info("MC_UPDATE_INSTALL_RESULT result=" + outcome + " expectedBuild=" + expected + " installedBuild=" + BuildConfig.VERSION_CODE)
        prefs.edit().remove(KEY_INSTALL_EXPECTED_BUILD).apply()
    }

    suspend fun checkAndDownload(
        source: String = "manual",
        onDownloadProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): McUpdateResult? = withContext(Dispatchers.IO) { McUpdateOperationGate.mutex.withLock {
        val checkStartedAt = System.currentTimeMillis()
        logger.info("MC_UPDATE_CHECK_START source=" + source + " installedVersion=" + BuildConfig.VERSION_NAME + " installedBuild=" + BuildConfig.VERSION_CODE)
        val releases = mutableListOf<JSONObject>()
        var page = 1
        while (page <= 10) {
            val body = try {
                apiRequest("https://api.github.com/repos/$REPOSITORY/releases?per_page=100&page=$page")
            } catch (e: Exception) {
                throw IOException("Этап: получение списка GitHub Releases (страница $page): " + e.message, e)
            }
            val array = JSONArray(body)
            if (array.length() == 0) break
            for (i in 0 until array.length()) {
                val release = array.getJSONObject(i)
                if (!release.optBoolean("draft", false)) releases += release
            }
            if (array.length() < 100) break
            page++
        }

        logger.info("MC_UPDATE_RELEASES_FETCHED source=" + source + " releases=" + releases.size + " pages=" + page)
        val currentCode = BuildConfig.VERSION_CODE
        // Release tags carry the build number, so discard old releases before touching their assets.
        // This avoids downloading manifests for every historical Test Release.
        val candidateReleases = releases.mapNotNull { release ->
            val tag = release.optString("tag_name")
            val tagBuild = McUpdateVersionPolicy.buildCodeFromReleaseTag(tag)
            if (tagBuild == null) {
                logger.warn("MC_UPDATE_RELEASE_SKIPPED tag=" + tag + " reason=unparseable_build_tag")
                return@mapNotNull null
            }
            if (!McUpdateVersionPolicy.isNewerThan(currentCode, tagBuild)) {
                logger.info("MC_UPDATE_RELEASE_SKIPPED tag=" + tag + " tagBuild=" + tagBuild +
                    " installedBuild=" + currentCode + " reason=not_newer")
                return@mapNotNull null
            }
            logger.info("MC_UPDATE_RELEASE_CANDIDATE tag=" + tag + " tagBuild=" + tagBuild)
            release to tagBuild
        }.sortedBy { it.second }

        logger.info("MC_UPDATE_RELEASE_CANDIDATES source=" + source + " count=" + candidateReleases.size +
            " installedBuild=" + currentCode)
        val parsed = candidateReleases.mapNotNull { (release, tagBuild) ->
            val tag = release.optString("tag_name")
            val assets = release.optJSONArray("assets")
            if (assets == null) {
                logger.warn("MC_UPDATE_RELEASE_SKIPPED tag=" + tag + " reason=assets_missing")
                return@mapNotNull null
            }
            var manifestAsset: JSONObject? = null
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                when (asset.optString("name")) {
                    "mc-update.json" -> manifestAsset = asset
                }
            }
            val manifest = manifestAsset
            if (manifest == null) {
                logger.warn("MC_UPDATE_RELEASE_SKIPPED tag=" + tag + " tagBuild=" + tagBuild +
                    " reason=manifest_missing")
                return@mapNotNull null
            }
            logger.info("MC_UPDATE_MANIFEST_FETCH_START tag=" + tag + " tagBuild=" + tagBuild)
            val manifestText = try {
                downloadAssetText(manifest)
            } catch (e: Exception) {
                throw IOException("Этап: чтение манифеста релиза " + tag + ": " + e.message, e)
            }
            val json = try {
                JSONObject(manifestText)
            } catch (e: Exception) {
                throw IOException("Этап: разбор манифеста релиза " + tag + ": некорректный JSON", e)
            }
            val code = json.optInt("versionCode", -1)
            logger.info("MC_UPDATE_RELEASE_MANIFEST tag=" + tag + " tagBuild=" + tagBuild + " manifestBuild=" + code)
            if (code != tagBuild) {
                logger.warn("MC_UPDATE_RELEASE_SKIPPED tag=" + tag + " tagBuild=" + tagBuild +
                    " manifestBuild=" + code + " reason=tag_manifest_build_mismatch")
                return@mapNotNull null
            }
            if (!McUpdateVersionPolicy.isNewerThan(currentCode, code)) return@mapNotNull null
            val apkName = json.optString("apkAsset").trim()
            val releaseAssets = (0 until assets.length()).map { i ->
                val asset = assets.getJSONObject(i)
                McReleaseAssetDescriptor(
                    name = asset.optString("name"),
                    label = asset.optString("label"),
                    url = asset.optString("browser_download_url")
                )
            }
            val matchedApk = McUpdateAssetResolver.findAsset(releaseAssets, apkName)
                ?: throw IOException(
                    "Этап: поиск APK. В релизе build $code не найден asset '$apkName'. " +
                        "Проверены имя файла и подпись asset."
                )
            McUpdateManifest(
                versionName = json.optString("versionName", release.optString("name")),
                versionCode = code,
                sha256 = json.optString("sha256").lowercase(),
                // McReleaseAssetDescriptor.url is populated from browser_download_url.
                apkAssetUrl = matchedApk.url,
                added = json.arrayStrings("added"),
                fixed = json.arrayStrings("fixed"),
                changed = json.arrayStrings("changed")
            )
        }.distinctBy { it.versionCode }.sortedBy { it.versionCode }

        if (parsed.isEmpty()) {
            val oldPending = pendingUpdate()
            if (oldPending != null && oldPending.latestVersionCode <= currentCode) {
                prefs.edit().remove(KEY_PENDING_UPDATE).apply()
                oldPending.apkFile.delete()
            }
            logger.info("MC_UPDATE_CHECK_COMPLETE source=" + source + " result=no_update elapsedMs=" + (System.currentTimeMillis() - checkStartedAt))
            return@withContext null
        }
        val latest = parsed.last()
        logger.info("MC_UPDATE_FOUND source=" + source + " version=" + latest.versionName + " build=" + latest.versionCode + " releasesToInstall=" + parsed.size)
        val alreadyDownloaded = pendingUpdate()
        if (alreadyDownloaded?.latestVersionCode == latest.versionCode && alreadyDownloaded.apkFile.isFile) {
            logger.info("MC_UPDATE_DOWNLOAD_REUSED build=" + latest.versionCode + " bytes=" + alreadyDownloaded.apkFile.length())
            return@withContext alreadyDownloaded
        }
        require(latest.sha256.matches(Regex("[a-f0-9]{64}"))) {
            "В манифесте обновления отсутствует корректная SHA-256 контрольная сумма"
        }
        val updateDir = File(app.filesDir, "updates").apply { mkdirs() }
        val temp = File(updateDir, "mc-update-${latest.versionCode}.apk.part")
        val finalApk = File(updateDir, "mc-update-${latest.versionCode}.apk")
        val downloadStartedAt = System.currentTimeMillis()
        logger.info("MC_UPDATE_DOWNLOAD_START build=" + latest.versionCode)
        val downloadedAsset = try {
            downloadAssetToFile(latest.apkAssetUrl, temp, latest.sha256, onDownloadProgress)
        } catch (e: Exception) {
            // Keep the version-specific partial file: the next check resumes it with HTTP Range.
            throw IOException("Этап: скачивание APK build " + latest.versionCode + ": " + e.message, e)
        }
        logger.info("MC_UPDATE_DOWNLOAD_COMPLETE build=" + latest.versionCode + " bytes=" + downloadedAsset.bytes + " elapsedMs=" + (System.currentTimeMillis() - downloadStartedAt))
        val actualHash = downloadedAsset.sha256
        val hashMatches = actualHash.equals(latest.sha256, true)
        logger.info("MC_UPDATE_SHA256_CHECK build=" + latest.versionCode + " expected=" + latest.sha256 + " actual=" + actualHash + " passed=" + hashMatches)
        if (!hashMatches) {
            temp.delete()
            throw SecurityException("SHA-256 APK не совпадает с манифестом. Установка отменена.")
        }
        try {
            verifyPackageAndSignature(temp, latest.versionCode, latest.versionName)
        } catch (e: Exception) {
            // A package/signature failure must not leave a full rejected APK to be resumed.
            temp.delete()
            throw e
        }
        // The temporary APK has passed both integrity and package-signature validation.
        // Only now may an older artifact for this build be replaced.
        if (finalApk.exists() && !finalApk.delete()) {
            throw IOException("Не удалось заменить предыдущий файл обновления")
        }
        if (!temp.renameTo(finalApk)) {
            temp.delete()
            throw IOException("Не удалось сохранить загруженное обновление")
        }
        val history = parsed.map {
            McUpdateEntry(it.versionName, it.versionCode, it.added, it.fixed, it.changed)
        }
        val result = McUpdateResult(history, latest.versionName, latest.versionCode, finalApk)
        prefs.edit().putString(KEY_PENDING_UPDATE, encodePending(result)).apply()
        logger.info("MC_UPDATE_PENDING_SAVED version=" + result.latestVersionName + " build=" + result.latestVersionCode + " bytes=" + finalApk.length() + " elapsedMs=" + (System.currentTimeMillis() - checkStartedAt))
        result
    } }

    fun pendingUpdate(): McUpdateResult? {
        val raw = prefs.getString(KEY_PENDING_UPDATE, null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            val apk = File(json.getString("apkPath"))
            if (!apk.isFile || apk.length() == 0L) return null
            val entries = json.getJSONArray("history")
            val history = (0 until entries.length()).map { i ->
                val item = entries.getJSONObject(i)
                McUpdateEntry(item.getString("versionName"), item.getInt("versionCode"),
                    item.arrayStrings("added"), item.arrayStrings("fixed"), item.arrayStrings("changed"))
            }
            McUpdateResult(history, json.getString("latestVersionName"), json.getInt("latestVersionCode"), apk)
        }.getOrNull()
    }

    fun installPending(activity: Activity): String? {
        val pending = pendingUpdate() ?: return "Сначала проверьте наличие обновлений"
        logger.info("MC_UPDATE_INSTALL_FLOW_START build=" + pending.latestVersionCode)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            logger.warn("MC_UPDATE_INSTALL_PERMISSION_REQUIRED build=" + pending.latestVersionCode)
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
            )
            return "Разрешите установку приложений для MC, затем вернитесь и нажмите «Установить» ещё раз."
        }
        prefs.edit().putInt(KEY_INSTALL_EXPECTED_BUILD, pending.latestVersionCode).apply()
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", pending.apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        logger.info("MC_UPDATE_INSTALLER_LAUNCH build=" + pending.latestVersionCode + " bytes=" + pending.apkFile.length())
        activity.startActivity(intent)
        return null
    }

    fun showUpdateNotificationOnce(result: McUpdateResult): Boolean {
        if (prefs.getInt(KEY_NOTIFIED_UPDATE_VERSION, 0) == result.latestVersionCode) {
            logger.info("MC_UPDATE_NOTIFICATION_SKIPPED reason=already_notified build=" + result.latestVersionCode)
            return false
        }
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Обновления MC", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        if (!NotificationManagerCompat.from(app).areNotificationsEnabled() ||
            (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE)) {
            logger.warn("MC_UPDATE_NOTIFICATION_SKIPPED reason=notifications_disabled build=" + result.latestVersionCode)
            return false
        }
        val open = Intent(app, MainActivity::class.java).setAction(ACTION_OPEN_UPDATE)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            app, NOTIFICATION_ID, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(app, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Доступно обновление MC")
                .setContentText("Версия ${result.latestVersionName}, сборка ${result.latestVersionCode}")
                .setStyle(NotificationCompat.BigTextStyle().bigText("Изменения готовы к просмотру. Нажмите, чтобы ознакомиться и установить обновление."))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
        )
        prefs.edit().putInt(KEY_NOTIFIED_UPDATE_VERSION, result.latestVersionCode).apply()
        logger.info("MC_UPDATE_NOTIFICATION_SHOWN build=" + result.latestVersionCode + " oncePerVersion=true")
        return true
    }

    private fun verifyPackageAndSignature(apk: File, expectedCode: Int, expectedName: String) {
        logger.info("MC_UPDATE_APK_VALIDATION_START build=" + expectedCode + " bytes=" + apk.length())
        val archive = app.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
            ?: throw SecurityException("Загруженный файл не является корректным APK")
        if (archive.packageName != app.packageName) throw SecurityException("APK предназначен для другого приложения")
        val archiveCode = androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(archive)
        if (archiveCode != expectedCode.toLong()) throw SecurityException("Номер сборки APK не совпадает с манифестом обновления")
        if (archiveCode <= BuildConfig.VERSION_CODE.toLong()) throw SecurityException("Версия APK не новее установленной")
        if (archive.versionName != expectedName) throw SecurityException("Версия APK не совпадает с манифестом обновления")

        // Verify APK Signing Block directly, independent of PackageManager archive metadata.
        val verification = try {
            ApkVerifier.Builder(apk).build().verify()
        } catch (e: Exception) {
            logger.error("MC_UPDATE_APKSIG_ERROR build=" + expectedCode + " type=" + e.javaClass.simpleName)
            throw SecurityException("Не удалось проверить криптографическую подпись APK", e)
        }
        if (!verification.isVerified) {
            logger.error("MC_UPDATE_APKSIG_REJECTED build=" + expectedCode +
                " errors=" + verification.errors.joinToString(";").take(500))
            throw SecurityException("Криптографическая подпись APK недействительна")
        }
        logger.info("MC_UPDATE_APKSIG_VERIFIED build=" + expectedCode + " signerCount=" + verification.signerCertificates.size)
        val archiveSigners = verification.signerCertificates.map { certificate ->
            MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                .joinToString("") { "%02x".format(it) }
        }.toSet()

        // Verify the installed base APK with the same parser. Do not depend on
        // signingInfo/signatures fields supplied by device-specific PackageManager.
        val installedApk = File(app.applicationInfo.sourceDir)
        if (!installedApk.isFile) {
            logger.error("MC_UPDATE_INSTALLED_APK_MISSING pathAvailable=false")
            throw SecurityException("Не удалось проверить подпись установленной MC")
        }
        val installedVerification = try {
            ApkVerifier.Builder(installedApk).build().verify()
        } catch (e: Exception) {
            logger.error("MC_UPDATE_INSTALLED_APKSIG_ERROR type=" + e.javaClass.simpleName)
            throw SecurityException("Не удалось проверить подпись установленной MC", e)
        }
        if (!installedVerification.isVerified) {
            logger.error("MC_UPDATE_INSTALLED_APKSIG_REJECTED errors=" +
                installedVerification.errors.joinToString(";").take(500))
            throw SecurityException("Подпись установленной MC недействительна")
        }
        val installedSigners = installedVerification.signerCertificates.map { certificate ->
            MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                .joinToString("") { "%02x".format(it) }
        }.toSet()

        val installedSignerSha256 = installedSigners.sorted().joinToString(",")
        val archiveSignerSha256 = archiveSigners.sorted().joinToString(",")
        if (installedSigners.isEmpty() || archiveSigners.isEmpty() || archiveSigners != installedSigners) {
            logger.error("MC_UPDATE_SIGNATURE_CHECK build=" + expectedCode +
                " passed=false installedSignerSha256=" + installedSignerSha256 +
                " archiveSignerSha256=" + archiveSignerSha256 +
                " verifier=apksig sdk=" + Build.VERSION.SDK_INT)
            throw SecurityException("Подпись APK не совпадает с установленной MC. Установка отменена.")
        }
        logger.info("MC_UPDATE_SIGNATURE_CHECK build=" + expectedCode +
            " passed=true installedSignerSha256=" + installedSignerSha256 +
            " archiveSignerSha256=" + archiveSignerSha256 +
            " verifier=apksig sdk=" + Build.VERSION.SDK_INT)
        logger.info("MC_UPDATE_APK_VALIDATION_COMPLETE version=" + expectedName + " build=" + expectedCode)
    }

    private fun apiRequest(url: String): String {
        val request = Request.Builder().url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .get().build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val reason = when (response.code) {
                    401 -> "GitHub API отклонил запрос к публичному репозиторию обновлений."
                    403, 404 -> "Публичный репозиторий обновлений MailChat-Releases недоступен."
                    else -> "GitHub вернул HTTP ${response.code}: ${body.take(180)}"
                }
                throw IOException(reason)
            }
            return body
        }
    }

    private fun downloadAssetBytes(url: String): ByteArray {
        val request = Request.Builder().url(url)
            .header("Accept", "application/octet-stream")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Не удалось скачать файл GitHub Release: HTTP ${response.code}")
            return response.body?.bytes() ?: throw IOException("GitHub вернул пустой файл")
        }
    }

    private fun downloadAssetText(asset: JSONObject): String =
        String(downloadAssetBytes(asset.optString("browser_download_url")), Charsets.UTF_8)

    private data class DownloadedAsset(val bytes: Long, val sha256: String)

    private suspend fun downloadAssetToFile(
        url: String,
        destination: File,
        expectedSha256: String,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): DownloadedAsset {
        val maxAttempts = 5
        var lastFailure: IOException? = null

        for (attempt in 1..maxAttempts) {
            val existingBytes = if (destination.isFile) destination.length() else 0L
            val requestBuilder = Request.Builder().url(url)
                .header("Accept", "application/octet-stream")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .get()
            if (existingBytes > 0L) {
                requestBuilder.header("Range", "bytes=$existingBytes-")
            }

            try {
                downloadClient.newCall(requestBuilder.build()).execute().use { response ->
                    if (response.code == 416) {
                        // A stale/invalid partial file must never be treated as a completed APK.
                        destination.delete()
                        throw IOException("Сервер отклонил диапазон продолжения загрузки (HTTP 416); повтор с начала")
                    }
                    if (!response.isSuccessful) {
                        val message = "Не удалось скачать файл GitHub Release: HTTP ${response.code}"
                        if (response.code == 408 || response.code == 429 || response.code >= 500) {
                            throw IOException(message)
                        }
                        throw IllegalStateException(message)
                    }

                    val body = response.body ?: throw IOException("GitHub вернул пустой файл")
                    val append = McUpdateDownloadPolicy.shouldAppend(response.code)
                    val rangeTotal: Long
                    if (append) {
                        val contentRange = McUpdateDownloadPolicy.parseContentRange(response.header("Content-Range"))
                        if (contentRange == null) {
                            destination.delete()
                            throw IOException("Некорректный или отсутствующий Content-Range; частичная загрузка сброшена")
                        }
                        if (!McUpdateDownloadPolicy.isValidResumeRange(contentRange, existingBytes)) {
                            destination.delete()
                            throw IOException("Некорректный или отсутствующий Content-Range; частичная загрузка сброшена")
                        }
                        rangeTotal = contentRange.totalBytes ?: -1L
                    } else {
                        // Some servers ignore Range and return 200; safely restart instead of appending.
                        rangeTotal = body.contentLength()
                    }

                    var downloadedBytes = if (append) existingBytes else 0L
                    var lastReportedPercent = -1
                    var lastReportedBytes = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(destination, append).use { output ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                downloadedBytes += count
                                val percent = if (rangeTotal > 0L) {
                                    ((downloadedBytes.toDouble() / rangeTotal.toDouble()) * 100.0)
                                        .toInt().coerceIn(0, 100)
                                } else -1
                                val shouldReport = if (rangeTotal > 0L) percent != lastReportedPercent
                                    else downloadedBytes - lastReportedBytes >= 256 * 1024
                                if (shouldReport) {
                                    onProgress(downloadedBytes, rangeTotal)
                                    lastReportedPercent = percent
                                    lastReportedBytes = downloadedBytes
                                }
                            }
                            output.flush()
                        }
                    }
                    if (downloadedBytes <= 0L) throw IOException("GitHub вернул пустой файл")
                    if (append) {
                        val parsedRange = McUpdateDownloadPolicy.parseContentRange(response.header("Content-Range"))!!
                        if (!McUpdateDownloadPolicy.receivedExpectedRangeEnd(parsedRange, downloadedBytes)) {
                            if (downloadedBytes > parsedRange.endInclusive + 1L) destination.delete()
                            throw IOException("Размер принятого диапазона не совпадает с Content-Range")
                        }
                    }
                    if (rangeTotal > 0L && downloadedBytes != rangeTotal) {
                        if (downloadedBytes > rangeTotal) destination.delete()
                        throw IOException("Загрузка APK неполная: получено $downloadedBytes из $rangeTotal байт")
                    }
                    onProgress(downloadedBytes, if (rangeTotal > 0L) rangeTotal else downloadedBytes)

                    // Hash the complete on-disk file, including bytes from earlier attempts.
                    val digest = MessageDigest.getInstance("SHA-256")
                    destination.inputStream().buffered().use { input ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            digest.update(buffer, 0, count)
                        }
                    }
                    val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actualSha256.equals(expectedSha256, true)) {
                        destination.delete()
                        throw IOException("SHA-256 загруженного APK не совпал; повреждённая частичная загрузка удалена для повтора")
                    }
                    return DownloadedAsset(destination.length(), actualSha256)
                }
            } catch (e: IOException) {
                lastFailure = e
                if (attempt == maxAttempts) break
                logger.warn("MC_UPDATE_DOWNLOAD_RETRY attempt=$attempt nextAttempt=${attempt + 1} partialBytes=${if (destination.isFile) destination.length() else 0L} reason=" + e.message)
                // Exponential backoff: 1, 2, 4, then 8 seconds.
                Thread.sleep(1000L shl (attempt - 1))
            }
        }
        val finalMessage = if (lastFailure?.message?.contains("SHA-256", ignoreCase = true) == true) {
            "SHA-256 APK не совпадает с манифестом после $maxAttempts попыток. Повреждённый файл удалён, установка отменена."
        } else {
            "Не удалось завершить загрузку после $maxAttempts попыток; корректная частичная загрузка сохранена, повреждённый файл удалён"
        }
        throw IOException(finalMessage, lastFailure)
    }

    private fun encodePending(result: McUpdateResult): String {
        val history = JSONArray()
        result.history.forEach { entry ->
            history.put(JSONObject()
                .put("versionName", entry.versionName)
                .put("versionCode", entry.versionCode)
                .put("added", JSONArray(entry.added))
                .put("fixed", JSONArray(entry.fixed))
                .put("changed", JSONArray(entry.changed)))
        }
        return JSONObject().put("history", history)
            .put("latestVersionName", result.latestVersionName)
            .put("latestVersionCode", result.latestVersionCode)
            .put("apkPath", result.apkFile.absolutePath).toString()
    }

    private fun JSONObject.arrayStrings(key: String): List<String> {
        val array = optJSONArray(key) ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    }

    private data class McUpdateManifest(
        val versionName: String,
        val versionCode: Int,
        val sha256: String,
        val apkAssetUrl: String,
        val added: List<String>,
        val fixed: List<String>,
        val changed: List<String>
    )
}
