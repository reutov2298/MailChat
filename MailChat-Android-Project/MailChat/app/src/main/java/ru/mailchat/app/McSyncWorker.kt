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
import java.util.Locale
import org.json.JSONObject
import ru.mailchat.ut.adapters.gmail.GmailAdapter
import ru.mailchat.ut.adapters.gmail.GmailAdapterException
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.DeliveryPolicy
import ru.mailchat.ut.api.OutboundTransfer
import ru.mailchat.ut.api.TransferPriority

/**
 * Background notification probe. All Gmail API access is routed through GmailAdapter
 * inside UT. Full MC import/decryption remains in the foreground UT Inbox consumer.
 * The legacy P2P report-request compatibility handler also sends its response through UT.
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

            val ownEmail = repo.myEmail().trim().lowercase()

            suspend fun respondToP2PRequest(gmailId: String): Boolean {
                val full = gmailAdapter.getMessages(listOf(gmailId)).firstOrNull()
                    ?: throw IllegalStateException("Не удалось загрузить P2P-запрос Gmail ID=" + gmailId)
                val verification = McProtocol.verifyDetailed(full, ownEmail)
                val parsed = verification.parsed
                if (parsed == null || parsed.messageType != "p2p_report_request") {
                    logger.warn("BACKGROUND_P2P_REJECTED gmailId=" + gmailId + " reason=" + (verification.reason ?: "неверный тип события"))
                    repo.markProcessed(gmailId)
                    repo.markNotificationSeen(gmailId)
                    return true
                }
                val payload = runCatching { JSONObject(parsed.text) }.getOrNull()
                val sessionId = payload?.optString("sessionId").orEmpty()
                val createdAt = payload?.optLong("createdAt", 0L) ?: 0L
                val validRequest = payload?.optString("kind") == "request" &&
                    runCatching { UUID.fromString(sessionId) }.isSuccess &&
                    createdAt > 0L && System.currentTimeMillis() - createdAt in 0L..300_000L &&
                    parsed.recipient.equals(ownEmail, true) &&
                    !parsed.sender.equals(parsed.recipient, true)
                if (!validRequest) {
                    logger.warn("BACKGROUND_P2P_REJECTED gmailId=" + gmailId + " reason=invalid_session_or_stale_request")
                    repo.markProcessed(gmailId)
                    repo.markNotificationSeen(gmailId)
                    return true
                }
                val identity = McIdentity(applicationContext, profileContext)
                if (parsed.senderPublicKey.isBlank() || !identity.rememberPeerKeyCandidate(parsed.sender, parsed.senderPublicKey)) {
                    logger.warn("BACKGROUND_P2P_REJECTED gmailId=" + gmailId + " reason=invalid_or_unpersisted_peer_key")
                    repo.markProcessed(gmailId)
                    repo.markNotificationSeen(gmailId)
                    return true
                }
                logger.info("P2P_PEER_KEY_CANDIDATE_SAVED source=background_sync peer=" + parsed.sender)
                val sessionStore = McP2PSessionStore(applicationContext, profileContext)
                if (!sessionStore.claimRequest(sessionId, "background")) {
                    logger.info("P2P_DUPLICATE_REQUEST_IGNORED session=" + sessionId + " source=background")
                    repo.markProcessed(gmailId)
                    repo.markNotificationSeen(gmailId)
                    return true
                }

                val requestReport = payload?.optString("report").orEmpty()
                val requestCandidates = McP2PDiagnostics.Candidates.fromJson(payload?.optJSONObject("candidates") ?: JSONObject())
                logger.info("P2P_REMOTE_CANDIDATES session=$sessionId source=initiator candidates=$requestCandidates")
                sessionStore.saveMonitorState(
                    sessionId, parsed.sender, "responder", "request_received",
                    "Получен входящий P2P-запрос. Фоновый обработчик подготавливает ответ и P2P-сокеты.",
                    System.currentTimeMillis()
                )
                logger.info("P2P_SESSION_BEGIN role=background_responder session=${sessionId} peer=${parsed.sender} installation=${diagnostics.installationId} requestAgeMs=${System.currentTimeMillis() - createdAt} requestReportChars=${requestReport.length}")
                logger.info("P2P_REMOTE_REPORT_BEGIN session=${sessionId} source=initiator chars=${requestReport.length}\n${requestReport}\nP2P_REMOTE_REPORT_END session=${sessionId}")
                val network = McNetworkDiagnostics(applicationContext)
                val p2p = McP2PRuntime.diagnostics(profileContext) { logger.info(it) }
                p2p.traceLifecycle(sessionId, "P2P_SESSION_BEGIN", "background_responder", diagnostics.installationId, "request_accepted", "requestAgeMs=" + (System.currentTimeMillis() - createdAt))
                try {
                    val snapshot = network.refreshNow()
                    val localReport = snapshot.toReport()
                    val candidates = p2p.startListeners(snapshot, sessionId, "background_responder", diagnostics.installationId)
                    logger.info("P2P_LOCAL_REPORT_BEGIN session=${sessionId} source=background_responder chars=${localReport.length}\n${localReport}\nP2P_LOCAL_REPORT_END session=${sessionId}")
                    logger.info("P2P_LOCAL_CANDIDATES session=${sessionId} candidates=${candidates.toJson()}")
                    val response = JSONObject()
                        .put("kind", "response")
                        .put("sessionId", sessionId)
                        .put("createdAt", System.currentTimeMillis())
                        .put("report", localReport)
                        .put("candidates", candidates.toJson())
                    logger.info("P2P_REPORT_RESPONSE_PREPARED session=${sessionId} peer=${parsed.sender} reportChars=${localReport.length} candidates=${candidates.toJson()}")
                    val identity = McIdentity(applicationContext, profileContext)
                    val transferId = sendP2PEventViaUt(
                        to = parsed.sender,
                        payload = response.toString(),
                        type = "p2p_report_response",
                        repo = repo,
                        identity = identity,
                        profileContext = profileContext,
                        runtime = runtime,
                        logger = logger
                    )
                    sessionStore.completeRequest(sessionId)
                    sessionStore.saveMonitorState(
                        sessionId, parsed.sender, "responder", "probing",
                        "Ответ отправлен. Прямой P2P listener открыт и ожидает входящие пробы инициатора.",
                        createdAt
                    )
                    p2p.traceLifecycle(sessionId, "P2P_SESSION_COMPLETED", "background_responder", diagnostics.installationId, "response_sent")
                    logger.info("P2P_SESSION_COMPLETED session=" + sessionId + " role=background_responder result=response_sent")
                    // Keep the advertised ephemeral sockets alive long enough for the initiator
                    // to receive the response and run its direct probes, without a permanent service.
                    p2p.keepAliveFor(300_000L)
                    repo.markProcessed(gmailId)
                    repo.markNotificationSeen(gmailId)
                    logger.info("BACKGROUND_P2P_RESPONSE_QUEUED session=" + sessionId + " peer=" + parsed.sender + " transferId=" + transferId + " socketsKeepAliveMs=300000 candidates=" + candidates.toJson())
                    logger.info("P2P_UI_STATE_SAVED session=" + sessionId + " peer=" + parsed.sender + " stage=probing source=background_responder")
                    return true
                } catch (e: Exception) {
                    sessionStore.releaseRequest(sessionId)
                    p2p.traceLifecycle(sessionId, "P2P_SESSION_FAILED", "background_responder", diagnostics.installationId, "response_failed", e.message)
                    logger.error("P2P_SESSION_FAILED session=" + sessionId + " role=background_responder class=" + e.javaClass.simpleName + " reason=" + e.message.orEmpty().take(200))
                    p2p.clearDirectDataChannel(sessionId)
                    throw e
                } finally {
                    network.close()
                }
            }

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

                if (isMcCandidate && messageType == "p2p_report_request") {
                    // P2P signaling is the only background event for which the worker
                    // downloads the full body; ordinary chat content remains metadata-only.
                    respondToP2PRequest(gmailId)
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

    private suspend fun sendP2PEventViaUt(
        to: String,
        payload: String,
        type: String,
        repo: McRepository,
        identity: McIdentity,
        profileContext: ProfileContext,
        runtime: ru.mailchat.ut.core.UtRuntime,
        logger: McLogger
    ): ru.mailchat.ut.api.TransferId {
        require(type in setOf(
            "p2p_report_request", "p2p_report_response", "p2p_disconnect",
            "p2p_handshake_offer", "p2p_handshake_response"
        )) { "Unsupported P2P control event type" }
        val account = repo.myEmail().trim().lowercase(Locale.ROOT)
        val peer = to.trim().lowercase(Locale.ROOT)
        require(account.isNotBlank() && peer.isNotBlank()) { "Missing MC sender or recipient address" }
        val recipientKey = identity.trustedPeerPublicKey(peer) ?: identity.peerKeyCandidate(peer)
        val recipientNodeId = recipientKey?.let(McUtNodeIdentity::fromPublicKey)
            ?: McUtNodeIdentity.forGmailAddress(peer)
        ru.mailchat.ut.work.EncryptedUtEndpointDirectory(applicationContext, profileContext)
            .put(recipientNodeId, AdapterEndpoint(GmailAdapter.ADAPTER_ID, recipientNodeId, peer))

        val messageId = UUID.randomUUID().toString()
        val message = McMessage(
            id = messageId,
            chatId = peer,
            sender = account,
            recipient = peer,
            text = payload,
            timestamp = System.currentTimeMillis() / 1000L,
            incoming = false,
            sequence = repo.nextSequence(peer, account),
            version = 2L,
            protocolMessageId = messageId
        )
        val encoded = McUtApplicationCodec.encode(
            message = message,
            sender = account,
            recipient = peer,
            senderPublicKey = identity.publicKey(),
            senderId = "android-${Build.MODEL}",
            senderName = repo.ownProfileName(),
            senderAvatarUrl = repo.ownProfileAvatar(),
            messageTypeOverride = type,
            senderEncryptionPublicKey = identity.encryptionPublicKey(),
            sign = { bytes -> McCrypto.sign(identity.keyPair(), bytes) }
        )
        val transferId = McUtApplicationCodec.transferIdFor(message, type)
        runtime.submit(
            OutboundTransfer(
                transferId = transferId,
                recipientNodeId = recipientNodeId,
                payload = encoded,
                priority = TransferPriority.HIGH,
                policy = DeliveryPolicy.SINGLE,
                preferredAdapterId = GmailAdapter.ADAPTER_ID
            )
        )
        logger.info("P2P_CONTROL_UT_QUEUED source=background type=$type to=$peer transferId=$transferId")
        return transferId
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
