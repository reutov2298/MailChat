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
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import ru.mailchat.ut.adapters.gmail.GmailAdapter
import ru.mailchat.ut.adapters.gmail.GmailAdapterException

/**
 * Background notification probe. All Gmail API access is routed through GmailAdapter
 * inside UT. Full MC import/decryption and all P2P control-event handling remain in the
 * foreground UT Inbox consumer; legacy direct Gmail P2P handlers are not retained here.
 */
class McSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val logger = McLogger(applicationContext)
        val profileManager = ProfileManager(SharedPreferencesProfileStore(applicationContext))
        val requestedProfileId = inputData.getString(McProfileWorkPolicy.INPUT_PROFILE_ID)
        val resolvedRecord = McProfileWorkPolicy.resolveProfile(profileManager.profiles(), requestedProfileId)
        val profileContext = resolvedRecord?.let { profileManager.profileById(it.id) }
            ?: if (requestedProfileId.isNullOrBlank() && profileManager.profiles().isEmpty()) {
                runCatching { profileManager.ensureActiveProfile() }.getOrNull()
            } else null
        if (profileContext == null) {
            logger.error("WORK_REJECTED worker=McSyncWorker reason=PROFILE_NOT_FOUND requestedProfileId=${requestedProfileId ?: "legacy_missing"}")
            return Result.failure(workDataOf(McProfileWorkPolicy.INPUT_PROFILE_ID to requestedProfileId.orEmpty()))
        }
        val repo = McRepository(applicationContext, profileContext)
        val diagnostics = McDiagnostics(applicationContext)
        logger.onErrorLogged = { McDiagnosticsScheduler.scheduleImmediate(applicationContext) }
        val workStartedAt = System.currentTimeMillis()
        logger.info("WORK_STARTED worker=McSyncWorker attempt=$runAttemptCount id=$id profileId=${profileContext.profileId.value}")
        repo.fastPollIntervalSeconds()?.let { logger.info("FAST_POLL_CHECK source=BACKGROUND intervalSeconds=$it") }
        val lockOwner = UUID.randomUUID().toString()
        var lockAcquired = false
        var lockHeartbeatJob: Job? = null
        return try {
            val quotaWaitMs = GmailAdapter.globalQuotaCooldownRemainingMs()
            if (quotaWaitMs > 0L) {
                logger.warn("GMAIL_QUOTA_WORK_SKIPPED remainingSeconds=${(quotaWaitMs + 999L) / 1000L}; scheduler will resume after cooldown")
                return Result.success(workDataOf(McProfileWorkPolicy.INPUT_PROFILE_ID to profileContext.profileId.value))
            }
            if (repo.isAppForeground()) {
                logger.info("WORK_SKIPPED worker=McSyncWorker reason=APP_FOREGROUND")
                return Result.success(workDataOf(McProfileWorkPolicy.INPUT_PROFILE_ID to profileContext.profileId.value))
            }
            if (!repo.acquireSyncLock(lockOwner)) {
                logger.info("WORK_SKIPPED worker=McSyncWorker reason=SYNC_LOCK_BUSY")
                return Result.success(workDataOf(McProfileWorkPolicy.INPUT_PROFILE_ID to profileContext.profileId.value))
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

            if (!McUtFeatureFlags.isRuntimeEnabled(applicationContext)) {
                logger.info("WORK_SKIPPED worker=McSyncWorker reason=UT_RUNTIME_DISABLED")
                return Result.success(workDataOf(McProfileWorkPolicy.INPUT_PROFILE_ID to profileContext.profileId.value))
            }
            val app = applicationContext as? McApplication
                ?: throw IllegalStateException("UT Runtime unavailable in background worker")
            val runtime = app.ensureUtRuntimeStarted(profileContext)
                ?: throw IllegalStateException("Unable to start UT Runtime in background worker")
            val gmailAdapter = runtime.adapter(GmailAdapter.ADAPTER_ID) as? GmailAdapter
                ?: throw IllegalStateException("Gmail UT adapter is not registered")
            val quotaWaitMs = gmailAdapter.quotaCooldownRemainingMs()
            if (quotaWaitMs > 0L) {
                logger.info("WORK_SKIPPED worker=McSyncWorker reason=GMAIL_QUOTA_COOLDOWN remainingMs=$quotaWaitMs")
                return Result.success(workDataOf(McProfileWorkPolicy.INPUT_PROFILE_ID to profileContext.profileId.value))
            }

            val ownEmail = repo.myEmail().trim().lowercase()

            var cursor = repo.notificationHistoryId()
            if (cursor.isBlank()) {
                cursor = repo.historyId()
                if (cursor.isBlank()) {
                    cursor = gmailAdapter.profile().historyId
                }
                if (cursor.isNotBlank()) repo.setNotificationHistoryId(cursor)
                logger.info("Установлена начальная точка лёгкой проверки Gmail; старые письма не уведомляются")
                logger.info("WORK_COMPLETED worker=McSyncWorker result=INITIAL_CURSOR_SET durationMs=${System.currentTimeMillis() - workStartedAt}")
                return Result.success(workDataOf(McProfileWorkPolicy.INPUT_PROFILE_ID to profileContext.profileId.value))
            }

            val changes = try {
                gmailAdapter.history(cursor)
            } catch (e: GmailAdapterException) {
                if (e.statusCode != 404) throw e
                val recoveredCursor = gmailAdapter.profile().historyId
                repo.setNotificationHistoryId(recoveredCursor)
                logger.warn("Лёгкая проверка: notification historyId истёк; точка восстановлена без уведомлений о старых письмах")
                logger.info("WORK_COMPLETED worker=McSyncWorker result=CURSOR_RECOVERED durationMs=${System.currentTimeMillis() - workStartedAt}")
                return Result.success(workDataOf(McProfileWorkPolicy.INPUT_PROFILE_ID to profileContext.profileId.value))
            }

            var notificationCount = 0
            var replyCandidateCount = 0
            var skippedAlreadyProcessed = 0
            var skippedAlreadyScanned = 0
            var skippedNotMc = 0
            var skippedTransportControl = 0
            var skippedLegacyDirectMessage = 0
            var missingBeforeMetadata = 0
            val distinctIds = changes.messageIds.distinct()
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
                    gmailAdapter.getMessageMetadata(gmailId)
                } catch (e: GmailAdapterException) {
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
                val messageType = headers["x-mc-message-type"].orEmpty()
                val isMcCandidate = !metadata.trashed &&
                    protocol in setOf("2", "3") &&
                    messageId.isNotBlank() &&
                    senderFromHeader.isNotBlank() &&
                    senderFromHeader == protocolSender &&
                    recipient == ownEmail &&
                    actualRecipient == ownEmail &&
                    (senderFromHeader in knownContacts || senderFromHeader == ownEmail) &&
                    hasSignature && hasPublicKey

                if (isMcCandidate && messageType in setOf("ut_frame", "ut_payload", "ut_receipt")) {
                    // UT envelopes are transport control, not user chat notifications.
                    // The normal MC History importer hands them to GmailAdapter.
                    repo.markNotificationSeen(gmailId)
                    skippedTransportControl++
                    continue
                }

                if (isMcCandidate && messageType in setOf("text", "edit", "delete")) {
                    // Legacy direct Gmail chat messages are no longer an MC transport path.
                    repo.markNotificationSeen(gmailId)
                    skippedLegacyDirectMessage++
                    continue
                }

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
                if (showIncomingNotification(notificationsToPost.size, logger, profileContext)) {
                    // Reusing the stable summary ID makes a retry update the same card, not create a duplicate.
                    if (notificationsToPost.any(repo::isSelfSentGmailId)) {
                        logger.info("SELF_CHAT_NOTIFICATION_POSTED count=${notificationsToPost.size}")
                    }
                    repo.acknowledgePendingNotifications(notificationsToPost)
                }
            }
            if (replyCandidateCount > 0 && repo.fastPollIntervalSeconds() != null) {
                logger.info("FAST_POLL_REPLY_RECEIVED source=BACKGROUND count=${replyCandidateCount}")
            }
            if (changes.historyId.isNotBlank()) repo.setNotificationHistoryId(changes.historyId)
            logger.info(
                "Лёгкая проверка завершена: в окне History=${distinctIds.size}; уже проверено=$skippedAlreadyScanned; " +
                    "уже импортировано полной синхронизацией=$skippedAlreadyProcessed; " +
                    "не MC/корзина=$skippedNotMc; UT transport control=$skippedTransportControl; " +
                    "legacy direct message skipped=$skippedLegacyDirectMessage; " +
                    "исчезло до metadata (404)=$missingBeforeMetadata; " +
                    "новых кандидатов MC=$notificationCount; тело писем не загружалось"
            )
            logger.info("WORK_COMPLETED worker=McSyncWorker durationMs=${System.currentTimeMillis() - workStartedAt}")
            Result.success(workDataOf(McProfileWorkPolicy.INPUT_PROFILE_ID to profileContext.profileId.value))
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
            McSyncScheduler.scheduleNext(applicationContext, profileContext)
        }
    }

    private fun extractEmailAddress(value: String): String {
        val bracketed = Regex("<([^>]+)>").find(value)?.groupValues?.getOrNull(1)
        return (bracketed ?: value).trim().trim('"', 39.toChar()).substringBefore(',').trim()
    }

    private fun showIncomingNotification(count: Int, logger: McLogger, profileContext: ProfileContext): Boolean {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = McProfileNotifications.channelId(profileContext.profileId)
        val notificationTag = McProfileNotifications.tag(profileContext.profileId)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Входящие сообщения MC · ${profileContext.profile.displayName}",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Уведомления профиля MC ${profileContext.profile.displayName}"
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
            action = McProfileNotifications.OPEN_FROM_NOTIFICATION_ACTION
            putExtra(McProfileNotifications.EXTRA_PROFILE_ID, profileContext.profileId.value)
            data = android.net.Uri.parse("mc://profile/${profileContext.profileId.value}/incoming")
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            profileContext.profileId.value.hashCode(),
            openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = android.app.Notification.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("MC · ${profileContext.profile.displayName}")
            .setContentText(if (count == 1) "Новое сообщение" else "Новых сообщений: $count")
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        return try {
            manager.notify(notificationTag, McProfileNotifications.NOTIFICATION_ID, notification)
            logger.info("NOTIFICATION_POSTED channel=$channelId tag=$notificationTag profileId=${profileContext.profileId.value} pendingCount=$count notificationId=${McProfileNotifications.NOTIFICATION_ID}")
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
