package ru.mailchat.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

class McSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val auth = McAuth(applicationContext)
        val repo = McRepository(applicationContext)
        val logger = McLogger(applicationContext)
        logger.onErrorLogged = { McDiagnosticsScheduler.scheduleImmediate(applicationContext) }
        logger.info("Запущена фоновая автоматическая проверка почты")
        var lockAcquired = false
        return try {
            if (!repo.acquireSyncLock()) return Result.success()
            lockAcquired = true
            var token = suspendCancellableCoroutine<String?> { continuation ->
                auth.accessToken { access, _ ->
                    if (continuation.isActive) continuation.resume(access)
                }
            } ?: return Result.success()

            val gmail = GmailTransport().apply {
                onRequestStarted = {
                    if (repo.diagnosticClickEnabled()) playDiagnosticClick()
                }
                onServerRequest = { logger.server("Запрос Gmail API (фоновый): $it") }
                onDiagnostic = { logger.debug(it) }
            }
            suspend fun <T> gmailCall(block: suspend (String) -> T): T {
                return try {
                    block(token)
                } catch (e: GmailTransport.GmailApiException) {
                    if (e.statusCode != 401) throw e
                    logger.error("Фоновая синхронизация получила HTTP 401; принудительно обновляем токен")
                    token = suspendCancellableCoroutine { continuation ->
                        auth.accessToken(forceRefresh = true) { access, _ ->
                            if (continuation.isActive) continuation.resume(access)
                        }
                    } ?: throw IllegalStateException("Не удалось обновить токен Google")
                    block(token)
                }
            }
            val since = repo.baseline().coerceAtLeast(1L)
            val labelId = gmailCall { fresh -> withContext(Dispatchers.IO) {
                repo.mcLabelId().ifBlank { gmail.ensureMcLabel(fresh).also(repo::setMcLabelId) }
            } }
            var nextHistoryId = ""
            val historyIncoming = gmailCall { fresh ->
                withContext(Dispatchers.IO) {
                    val completedPending = repo.pendingHistoryIds().filter(repo::isProcessed)
                    repo.removePendingHistoryIds(completedPending)
                    val cursor = repo.historyId()
                    if (cursor.isNotBlank()) {
                        try {
                            val changes = gmail.history(fresh, cursor)
                            nextHistoryId = changes.historyId
                            val plan = GmailHistorySyncPolicy.plan(changes.messageIds, changes.deletedMessageIds)
                            plan.deletedIds.forEach { id ->
                                logger.debug("Gmail History: подтверждено удаление письма; Gmail ID=$id")
                                repo.markProcessed(id)
                                repo.removePendingHistoryIds(listOf(id))
                            }
                            repo.addPendingHistoryIds(plan.idsToFetch)
                            val pendingIds = repo.pendingHistoryIds()
                                .filterNot(repo::isProcessed)
                                .filter(repo::isPendingHistoryRetryDue)
                            val fetched = gmail.getMessages(fresh, pendingIds)
                            val fetchedIds = fetched.map { it.id }.toSet()
                            val disappeared = GmailHistorySyncPolicy.confirmedNotFoundIds(pendingIds, fetchedIds)
                            disappeared.forEach { id ->
                                logger.debug("Gmail History: Gmail подтвердил отсутствие письма (HTTP 404); ID=$id")
                                repo.markProcessed(id)
                            }
                            if (disappeared.isNotEmpty()) repo.removePendingHistoryIds(disappeared)
                            logger.debug("Gmail History: запрошено ID=${pendingIds.size}; получено=${fetchedIds.size}; подтверждённо удалено=${disappeared.size}")
                            val trashedIds = fetched.filter { it.trashed }.map { it.id }
                            trashedIds.forEach { id ->
                                logger.debug("Gmail: письмо уже находится в корзине TRASH; импорт пропущен; ID=$id")
                                repo.markProcessed(id)
                            }
                            if (trashedIds.isNotEmpty()) repo.removePendingHistoryIds(trashedIds)
                            fetched.filterNot { it.trashed }
                        } catch (e: GmailTransport.GmailApiException) {
                            if (e.statusCode != 404) throw e
                            logger.error("Фоновая синхронизация: historyId устарел, выполняется восстановительная выборка")
                            nextHistoryId = gmail.profile(fresh).historyId
                            val recovered = gmail.list(fresh, "after:$since {in:inbox in:spam}", 50, repo.processedIds())
                            repo.addPendingHistoryIds(recovered.map { it.id })
                            recovered
                        }
                    } else {
                        nextHistoryId = gmail.profile(fresh).historyId
                        val recovered = gmail.list(fresh, "after:$since {in:inbox in:spam}", 50, repo.processedIds())
                        repo.addPendingHistoryIds(recovered.map { it.id })
                        recovered
                    }
                }
            }
            val recoveryIncoming = if (!repo.dsnRecoveryCompleted()) {
                logger.info("Фоновая синхронизация: однократное восстановление уведомлений Gmail о недоставке за последние 30 дней")
                gmailCall { fresh ->
                    withContext(Dispatchers.IO) {
                        gmail.list(
                            fresh,
                            "newer_than:30d {from:mailer-daemon from:postmaster}",
                            50,
                            emptySet()
                        )
                    }
                }.also {
                    repo.markDsnRecoveryCompleted()
                    logger.info("Фоновое восстановление DSN завершено; найдено писем: ${it.size}")
                }
            } else emptyList()
            val incoming = (historyIncoming + recoveryIncoming).distinctBy { it.id }
            suspend fun labelIncomingOrAcceptDeletion(messageId: String): String? {
                return try {
                    withContext(Dispatchers.IO) {
                        gmailCall { fresh -> gmail.labelIncoming(fresh, messageId, labelId) }
                    }
                } catch (e: GmailTransport.GmailApiException) {
                    if (!GmailHistorySyncPolicy.isConfirmedDeletionStatus(e.statusCode)) throw e
                    logger.debug("Gmail: письмо удалено до установки метки MC; локальная копия сохранена; ID=$messageId")
                    null
                }
            }

            var accepted = 0
            var chats = repo.chats().toMutableList()

            for (mail in incoming) {
                if (repo.isProcessed(mail.id) && !mail.isDeliveryStatusNotification) {
                    repo.removePendingHistoryIds(listOf(mail.id))
                    continue
                }
                if (mail.isDeliveryStatusNotification) {
                    val failure = DeliveryFailureProcessor.parse(
                        mail.deliveryStatusText,
                        mail.embeddedMessageId
                    )
                    if (failure != null && DeliveryFailureProcessor.isNonexistentRecipient(failure)) {
                        val reason = "Адрес электронной почты не существует. Проверьте правильность адреса получателя."
                        val updated = repo.recordUnknownRecipientFailure(
                            failure.originalMessageId,
                            failure.recipient,
                            reason,
                            mail.id
                        )
                        if (updated) {
                            logger.error("Подтверждена недоставка на несуществующий адрес: ${failure.recipient}; исходный RFC Message-ID сопоставлен")
                            chats = repo.chats().toMutableList()
                        } else {
                            logger.debug("Фоновый DSN не сопоставлен однозначно; локальные сообщения не изменены. Gmail ID=${mail.id}")
                        }
                    } else {
                        logger.debug("Фоновый DSN обработан без изменения статуса MC: не подтверждён несуществующий адрес")
                    }
                    repo.markProcessed(mail.id)
                    repo.removePendingHistoryIds(listOf(mail.id))
                    continue
                }
                val verification = McProtocol.verifyDetailed(mail, repo.myEmail())
                verification.diagnostics.forEach { logger.debug(it) }
                val parsed = verification.parsed
                if (parsed == null) {
                    if (McProtocol.isMcCandidate(mail)) {
                        val reason = verification.reason ?: "Сообщение MC не прошло проверку"
                        val diagnostic = buildList {
                            add("Gmail ID: ${mail.id}")
                            add("MIME: ${mail.mimeTypes.joinToString(",")}")
                            add("Количество заголовков: ${mail.headers.size}")
                            add("Размер тела письма: ${mail.body.toByteArray(Charsets.UTF_8).size} байт")
                            addAll(verification.diagnostics)
                        }.joinToString("\n")
                        repo.recordRejectedIncoming(
                            McProtocol.senderAddress(mail), mail.id, verification.errorCode, reason, diagnostic
                        )
                        chats = repo.chats().toMutableList()
                        logger.error("Фоновое сообщение MC отклонено и помещено в карантин. Gmail ID: ${mail.id}; код: ${verification.errorCode}; причина: $reason")
                        continue
                    }
                    repo.markProcessed(mail.id)
                    repo.removePendingHistoryIds(listOf(mail.id))
                    continue
                }
                logger.info("Фоновая проверка: подпись подтверждена. MC messageId: ${parsed.messageId}")
                val message = McMessage(
                    id = parsed.messageId,
                    chatId = parsed.chatId,
                    sender = parsed.sender,
                    recipient = parsed.recipient,
                    text = parsed.text,
                    timestamp = parsed.timestamp,
                    incoming = true,
                    state = DeliveryState.DELIVERED,
                    recoveredFromSpam = mail.spam,
                    sequence = parsed.sequence,
                    version = parsed.messageVersion,
                    deleted = parsed.messageType == "delete"
                )
                val index = chats.indexOfFirst { it.email.equals(parsed.sender, true) }
                val existingIndex = if (index >= 0) chats[index].messages.indexOfFirst { it.id == parsed.messageId } else -1
                if (existingIndex >= 0) {
                    val existing = chats[index].messages[existingIndex]
                    if (parsed.messageVersion <= existing.version) {
                        repo.saveGmailThread(repo.myEmail(), parsed.sender, mail.threadId, mail.headers["message-id"])
                        labelIncomingOrAcceptDeletion(mail.id)?.let(repo::setMcLabelId)
                        repo.markProcessed(mail.id)
                        repo.removePendingHistoryIds(listOf(mail.id))
                        continue
                    }
                    val updatedMessages = chats[index].messages.toMutableList()
                    updatedMessages[existingIndex] = existing.copy(
                        text = if (parsed.messageType == "delete") "" else parsed.text,
                        timestamp = if (parsed.messageType == "edit") System.currentTimeMillis() / 1000L else existing.timestamp,
                        version = parsed.messageVersion,
                        sequence = parsed.sequence,
                        deleted = parsed.messageType == "delete"
                    )
                    chats[index] = chats[index].copy(messages = repo.orderedMessages(updatedMessages))
                } else if (index >= 0) {
                    chats[index] = chats[index].copy(
                        title = if (!chats[index].nameManuallySet && mail.senderName.isNotBlank()) mail.senderName else chats[index].title,
                        senderName = mail.senderName.takeIf { it.isNotBlank() } ?: chats[index].senderName,
                        messages = repo.orderedMessages(chats[index].messages + message)
                    )
                } else {
                    chats.add(McChat(parsed.sender, title = mail.senderName.ifBlank { parsed.sender }, messages = listOf(message), senderName = mail.senderName.takeIf { it.isNotBlank() }))
                }
                repo.save(chats)
                repo.saveGmailThread(repo.myEmail(), parsed.sender, mail.threadId, mail.headers["message-id"])
                labelIncomingOrAcceptDeletion(mail.id)?.let(repo::setMcLabelId)
                repo.markProcessed(mail.id)
                repo.removePendingHistoryIds(listOf(mail.id))
                accepted++
            }

            val unresolvedHistoryIds = GmailHistorySyncPolicy.unresolvedIds(
                repo.pendingHistoryIds(), repo.processedIds()
            )
            if (unresolvedHistoryIds.isNotEmpty()) {
                logger.error("Gmail History: cursor не продвигается; необработанные ID=${unresolvedHistoryIds.size}; примеры=${unresolvedHistoryIds.take(5).joinToString()}")
                throw IllegalStateException("Остались необработанные Gmail ID: ${unresolvedHistoryIds.size}; History cursor не продвинут")
            }
            if (nextHistoryId.isNotBlank()) repo.setHistoryId(nextHistoryId)
            if (accepted > 0) showIncomingNotification(accepted)
            logger.info("Фоновая проверка завершена. Новых сообщений: $accepted; History cursor сохранён")
            Result.success()
        } catch (e: Exception) {
            logger.error("Ошибка фоновой проверки: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(200)}")
            Result.retry()
        } finally {
            if (lockAcquired) repo.releaseSyncLock()
            auth.close()
        }
    }

    private fun playDiagnosticClick() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 18)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 55)
            Handler(Looper.getMainLooper()).postDelayed({ tone.release() }, 150)
        }
    }

    private fun showIncomingNotification(count: Int) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "mc_incoming"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Входящие сообщения MC",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Уведомления о новых сообщениях MC"
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                        .build()
                )
            }
            manager.createNotificationChannel(channel)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            applicationContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            android.app.Notification.Builder(applicationContext, channelId)
        } else {
            @Suppress("DEPRECATION")
            android.app.Notification.Builder(applicationContext)
        }.setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("MC")
            .setContentText(if (count == 1) "Новое входящее сообщение" else "Новых сообщений: $count")
            .setAutoCancel(true)
            .build()
        manager.notify(1001, notification)
    }
}
