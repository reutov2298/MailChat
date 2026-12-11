package ru.mailchat.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Background notification probe. Full message import/decryption remains in MainActivity's
 * existing sync path; this worker reads only Gmail History and selected message headers.
 */
class McSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val auth = McAuth(applicationContext)
        val repo = McRepository(applicationContext)
        val logger = McLogger(applicationContext)
        logger.onErrorLogged = { McDiagnosticsScheduler.scheduleImmediate(applicationContext) }
        val workStartedAt = System.currentTimeMillis()
        logger.info("WORK_STARTED worker=McSyncWorker attempt=$runAttemptCount id=$id")
        repo.fastPollIntervalSeconds()?.let { logger.info("FAST_POLL_CHECK source=BACKGROUND intervalSeconds=$it") }
        val lockOwner = UUID.randomUUID().toString()
        var lockAcquired = false
        var lockHeartbeatJob: Job? = null
        return try {
            if (repo.isAppForeground()) {
                logger.info("WORK_SKIPPED worker=McSyncWorker reason=APP_FOREGROUND")
                return Result.success()
            }
            if (!repo.acquireSyncLock(lockOwner)) {
                logger.info("WORK_SKIPPED worker=McSyncWorker reason=SYNC_LOCK_BUSY")
                return Result.success()
            }
            lockAcquired = true
            lockHeartbeatJob = CoroutineScope(currentCoroutineContext()).launch {
                while (isActive) {
                    delay(SyncLockLeasePolicy.HEARTBEAT_INTERVAL_MS)
                    if (!repo.renewSyncLock(lockOwner)) {
                        logger.error("Потеряна блокировка фоновой проверки; операция будет остановлена")
                        throw IllegalStateException("Блокировка фоновой проверки передана другой операции")
                    }
                }
            }

            var token = suspendCancellableCoroutine<String?> { continuation ->
                auth.accessToken { access, _ ->
                    if (continuation.isActive) continuation.resume(access)
                }
            } ?: run {
                logger.info("WORK_SKIPPED worker=McSyncWorker reason=GOOGLE_ACCOUNT_NOT_CONNECTED")
                return Result.success()
            }

            val gmail = GmailTransport().apply {
                onRequestStarted = { }
                onServerRequest = { logger.server("Запрос Gmail API (лёгкая проверка): $it") }
                onDiagnostic = { logger.debug(it) }
            }

            suspend fun <T> gmailCall(block: suspend (String) -> T): T {
                return try {
                    block(token)
                } catch (e: GmailTransport.GmailApiException) {
                    if (e.statusCode != 401) throw e
                    logger.warn("Лёгкая проверка получила HTTP 401; обновляем токен Google")
                    token = suspendCancellableCoroutine { continuation ->
                        auth.accessToken(forceRefresh = true) { access, _ ->
                            if (continuation.isActive) continuation.resume(access)
                        }
                    } ?: throw IllegalStateException("Не удалось обновить токен Google")
                    block(token)
                }
            }

            var cursor = repo.notificationHistoryId()
            if (cursor.isBlank()) {
                cursor = repo.historyId()
                if (cursor.isBlank()) {
                    cursor = gmailCall { fresh ->
                        withContext(Dispatchers.IO) { gmail.profile(fresh).historyId }
                    }
                }
                if (cursor.isNotBlank()) repo.setNotificationHistoryId(cursor)
                logger.info("Установлена начальная точка лёгкой проверки Gmail; старые письма не уведомляются")
                logger.info("WORK_COMPLETED worker=McSyncWorker result=INITIAL_CURSOR_SET durationMs=${System.currentTimeMillis() - workStartedAt}")
                return Result.success()
            }

            val changes = try {
                gmailCall { fresh -> withContext(Dispatchers.IO) { gmail.history(fresh, cursor) } }
            } catch (e: GmailTransport.GmailApiException) {
                if (e.statusCode != 404) throw e
                val recoveredCursor = gmailCall { fresh ->
                    withContext(Dispatchers.IO) { gmail.profile(fresh).historyId }
                }
                repo.setNotificationHistoryId(recoveredCursor)
                logger.warn("Лёгкая проверка: notification historyId истёк; точка восстановлена без уведомлений о старых письмах")
                logger.info("WORK_COMPLETED worker=McSyncWorker result=CURSOR_RECOVERED durationMs=${System.currentTimeMillis() - workStartedAt}")
                return Result.success()
            }

            var notificationCount = 0
            var replyCandidateCount = 0
            var skippedAlreadyProcessed = 0
            var skippedAlreadyScanned = 0
            var skippedNotMc = 0
            var missingBeforeMetadata = 0
            val distinctIds = changes.messageIds.distinct()
            val ownEmail = repo.myEmail().trim().lowercase()
            val knownContacts = repo.chats().map { it.email.trim().lowercase() }.toSet()

            for (gmailId in distinctIds) {
                if (repo.isNotificationSeen(gmailId)) {
                    skippedAlreadyScanned++
                    continue
                }
                // Full sync and the notification probe use separate cursors but share
                // the durable processed-ID ledger. Never notify for a message already imported.
                if (repo.isProcessed(gmailId) && !repo.isSelfSentGmailId(gmailId)) {
                    repo.markNotificationSeen(gmailId)
                    skippedAlreadyProcessed++
                    continue
                }

                val metadata = try {
                    gmailCall { fresh ->
                        withContext(Dispatchers.IO) { gmail.getMessageMetadata(fresh, gmailId) }
                    }
                } catch (e: GmailTransport.GmailApiException) {
                    if (e.statusCode == 404) {
                        repo.markNotificationSeen(gmailId)
                        missingBeforeMetadata++
                        continue
                    }
                    throw e
                }

                val headers = metadata.headers
                val senderFromHeader = extractEmailAddress(metadata.from).lowercase()
                val protocolSender = extractEmailAddress(headers["x-mc-sender"].orEmpty()).lowercase()
                val recipient = extractEmailAddress(headers["x-mc-recipient"].orEmpty()).lowercase()
                val actualRecipient = extractEmailAddress(headers["to"].orEmpty()).lowercase()
                val protocol = headers["x-mc-protocol"].orEmpty()
                val messageId = headers["x-mc-message-id"].orEmpty()
                val hasSignature = headers["x-mc-signature"].orEmpty().isNotBlank()
                val hasPublicKey = headers["x-mc-public-key"].orEmpty().isNotBlank()

                // Headers are only a preliminary signal. Require sender/header agreement,
                // the current mailbox as recipient, a known contact, and signature fields.
                // Full cryptographic verification still happens in the normal sync path.
                val isMcCandidate = !metadata.trashed &&
                    protocol in setOf("2", "3") &&
                    messageId.isNotBlank() &&
                    senderFromHeader.isNotBlank() &&
                    senderFromHeader == protocolSender &&
                    recipient == ownEmail &&
                    actualRecipient == ownEmail &&
                    (senderFromHeader in knownContacts || senderFromHeader == ownEmail) &&
                    hasSignature && hasPublicKey

                // Remember every inspected ID, not only MC candidates, so repeated history
                // windows do not trigger duplicate metadata requests.
                if (isMcCandidate) {
                    // Persist the candidate before advancing the deduplication marker or History cursor.
                    repo.enqueuePendingNotification(gmailId)
                    notificationCount++
                    if (senderFromHeader != ownEmail) replyCandidateCount++
                    logger.info("NOTIFICATION_DETECTED source=GMAIL_HISTORY")
                } else {
                    skippedNotMc++
                }
                repo.markNotificationSeen(gmailId)
            }

            // Messages imported by the foreground sync no longer need a notification.
            val pendingIds = repo.pendingNotificationIds()
            val alreadyImported = pendingIds.filter { repo.isProcessed(it) && !repo.isSelfSentGmailId(it) }
            repo.acknowledgePendingNotifications(alreadyImported)
            val notificationsToPost = pendingIds - alreadyImported.toSet()
            if (notificationsToPost.isNotEmpty()) {
                logger.info("NOTIFICATION_POST_ATTEMPT pendingCount=${notificationsToPost.size}")
                if (showIncomingNotification(notificationsToPost.size, logger)) {
                    // Reusing the stable summary ID makes a retry update the same card, not create a duplicate.
                    if (notificationsToPost.any(repo::isSelfSentGmailId)) {
                        logger.info("SELF_CHAT_NOTIFICATION_POSTED count=${notificationsToPost.size}")
                    }
                    repo.acknowledgePendingNotifications(notificationsToPost)
                }
            }
            if (replyCandidateCount > 0 && repo.fastPollIntervalSeconds() != null) {
                logger.info("FAST_POLL_REPLY_RECEIVED source=BACKGROUND count=$replyCandidateCount")
            }
            if (changes.historyId.isNotBlank()) repo.setNotificationHistoryId(changes.historyId)
            logger.info(
                "Лёгкая проверка завершена: в окне History=${distinctIds.size}; уже проверено=$skippedAlreadyScanned; " +
                    "уже импортировано полной синхронизацией=$skippedAlreadyProcessed; " +
                    "не MC/корзина=$skippedNotMc; исчезло до metadata (404)=$missingBeforeMetadata; " +
                    "новых кандидатов MC=$notificationCount; тело писем не загружалось"
            )
            logger.info("WORK_COMPLETED worker=McSyncWorker durationMs=${System.currentTimeMillis() - workStartedAt}")
            Result.success()
        } catch (e: CancellationException) {
            logger.info("WORK_CANCELLED worker=McSyncWorker durationMs=${System.currentTimeMillis() - workStartedAt}")
            throw e
        } catch (e: Exception) {
            logger.error("WORK_FAILED worker=McSyncWorker class=${e.javaClass.simpleName} reason=${e.message.orEmpty().take(200)}")
            logger.warn("WORK_RETRY worker=McSyncWorker nextAttempt=${runAttemptCount + 1}")
            Result.retry()
        } finally {
            logger.debug("WORK_FINALLY worker=McSyncWorker durationMs=${System.currentTimeMillis() - workStartedAt}")
            lockHeartbeatJob?.cancel()
            if (lockAcquired) repo.releaseSyncLock(lockOwner)
            auth.close()
            McSyncScheduler.scheduleNext(applicationContext)
        }
    }

    private fun extractEmailAddress(value: String): String {
        val bracketed = Regex("<([^>]+)>").find(value)?.groupValues?.getOrNull(1)
        return (bracketed ?: value).trim().trim('"', 39.toChar()).substringBefore(',').trim()
    }

    private fun showIncomingNotification(count: Int, logger: McLogger): Boolean {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "mc_incoming"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Входящие сообщения MC",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Уведомления о новых сообщениях MC"
            }
            manager.createNotificationChannel(channel)
            if (manager.getNotificationChannel(channelId)?.importance == NotificationManager.IMPORTANCE_NONE) {
                logger.warn("NOTIFICATION_BLOCKED reason=CHANNEL_DISABLED pendingCount=$count")
                return false
            }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            applicationContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            logger.warn("NOTIFICATION_PERMISSION_MISSING permission=POST_NOTIFICATIONS pendingCount=$count")
            return false
        }
        if (!manager.areNotificationsEnabled()) {
            logger.warn("NOTIFICATION_BLOCKED reason=APP_NOTIFICATIONS_DISABLED pendingCount=$count")
            return false
        }

        val openApp = Intent(applicationContext, MainActivity::class.java).apply {
            action = "ru.mailchat.app.OPEN_FROM_NOTIFICATION"
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            1001,
            openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = android.app.Notification.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("MC")
            .setContentText(if (count == 1) "Новое сообщение" else "Новых сообщений: $count")
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        return try {
            manager.notify(1001, notification)
            logger.info("NOTIFICATION_POSTED channel=$channelId pendingCount=$count notificationId=1001")
            true
        } catch (e: SecurityException) {
            logger.warn("NOTIFICATION_FAILED class=${e.javaClass.simpleName} reason=${e.message.orEmpty().take(160)}")
            false
        } catch (e: RuntimeException) {
            logger.error("NOTIFICATION_FAILED class=${e.javaClass.simpleName} reason=${e.message.orEmpty().take(160)}")
            false
        }
    }
}
