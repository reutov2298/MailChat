package ru.mailchat.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class McRepository(
    context: Context,
    profileContext: ProfileContext? = null
) {
    private data class RepositoryLocks(
        val sync: Any = Any(),
        val notificationQueue: Any = Any(),
        val fastPoll: Any = Any(),
        val deferredUt: Any = Any()
    )

    companion object {
        private val locksByStore = java.util.concurrent.ConcurrentHashMap<String, RepositoryLocks>()
        private const val STATUS_RECEIPTS_KEY = "pending_status_receipts_v1"
    }

    /** The null/legacy path deliberately keeps the exact pre-profiles preference file. */
    val profileId: ProfileId? = profileContext?.profileId
    val storageName: String = McProfileStoragePolicy.preferencesName(profileContext)
    private val locks = locksByStore.computeIfAbsent(storageName) { RepositoryLocks() }
    private val syncLock get() = locks.sync
    private val notificationQueueLock get() = locks.notificationQueue
    private val fastPollLock get() = locks.fastPoll
    private val deferredUtLock get() = locks.deferredUt
    private val prefs = context.applicationContext.getSharedPreferences(storageName, Context.MODE_PRIVATE)

    init {
        // Old builds used an ownerless ten-minute lock. An app upgrade restarts the
        // process, so no operation from that build can still own this persisted lock.
        synchronized(syncLock) {
            if (!prefs.getBoolean("sync_lock_lease_v1_migrated", false)) {
                check(prefs.edit()
                    .remove("sync_lock_until")
                    .remove("sync_lock_owner")
                    .remove("sync_lock_acquired_at")
                    .remove("sync_lock_heartbeat_at")
                    .putBoolean("sync_lock_lease_v1_migrated", true)
                    .commit()) { "Не удалось обновить формат блокировки синхронизации" }
            }
        }
        prefs.edit().remove("deleted_chats").apply()
        // 1.1.14: apply the approved appearance defaults once to all upgraded installations.
        if (!prefs.getBoolean("chat_appearance_defaults_1_1_14_applied", false)) {
            prefs.edit()
                .putInt("chat_metadata_alpha_percent", ChatAppearanceSettingsPolicy.DEFAULT_ALPHA_PERCENT)
                .putInt("chat_metadata_font_size_sp", ChatAppearanceSettingsPolicy.DEFAULT_FONT_SIZE_SP)
                .putInt("chat_card_alpha_percent", ChatAppearanceSettingsPolicy.DEFAULT_CARD_ALPHA_PERCENT)
                .putInt("chat_message_font_size_sp", ChatAppearanceSettingsPolicy.DEFAULT_MESSAGE_FONT_SIZE_SP)
                .putBoolean("chat_appearance_defaults_1_1_14_applied", true)
                .commit()
        }
        // One-time migration: messages already present before this feature are not new.
        if (!prefs.getBoolean("unread_tracking_initialized", false)) {
            val existingReadIds = chats().flatMap { chat ->
                chat.messages.filter { it.incoming }
                    .map { message -> readMessageKey(chat.email, message.id) }
            }.toSet()
            check(prefs.edit()
                .putStringSet("read_message_ids", existingReadIds)
                .putBoolean("unread_tracking_initialized", true)
                .commit()) { "Не удалось инициализировать счётчики непрочитанных сообщений" }
        }
    }

    fun pendingChatDeletions(): Map<String, Long> {
        val json = try { JSONObject(prefs.getString("pending_chat_deletions", "{}")) } catch (_: Exception) { JSONObject() }
        return json.keys().asSequence().mapNotNull { email -> json.optLong(email, 0L).takeIf { it > 0L }?.let { email to it } }.toMap()
    }

    private fun savePendingChatDeletions(items: Map<String, Long>) {
        val json = JSONObject()
        items.forEach { (email, deadline) -> json.put(email, deadline) }
        prefs.edit().putString("pending_chat_deletions", json.toString()).apply()
    }

    fun scheduleChatDeletion(email: String, deadline: Long) {
        val pending = pendingChatDeletions().toMutableMap()
        pending[email.trim().lowercase()] = deadline
        savePendingChatDeletions(pending)
    }

    fun cancelChatDeletion(email: String) {
        val pending = pendingChatDeletions().toMutableMap()
        pending.remove(email.trim().lowercase())
        savePendingChatDeletions(pending)
    }

    fun finalizeExpiredChatDeletions(now: Long = System.currentTimeMillis()) {
        pendingChatDeletions().filterValues { it <= now }.keys.toList().forEach { deleteChat(it) }
    }

    fun baseline(): Long = prefs.getLong("baseline", 0L)
    fun setBaseline(value: Long) { prefs.edit().putLong("baseline", value).commit() }

    /** One-time migration scan for bounce messages consumed by older builds as ordinary mail. */
    fun dsnRecoveryCompleted(): Boolean = prefs.getBoolean(mailboxKey("dsn_recovery_build56_completed"), false)
    fun markDsnRecoveryCompleted() {
        check(prefs.edit().putBoolean(mailboxKey("dsn_recovery_build56_completed"), true).commit()) {
            "Не удалось сохранить отметку восстановления уведомлений о недоставке"
        }
    }
    private fun mailboxKey(name: String): String =
        "gmail_" + name + ":" + myEmail().trim().lowercase()
    fun historyId(): String = prefs.getString(mailboxKey("history_id"), "").orEmpty()
    fun setHistoryId(value: String) {
        if (value.isNotBlank()) check(prefs.edit().putString(mailboxKey("history_id"), value).commit()) {
            "Не удалось сохранить Gmail History cursor"
        }
    }

    /** Independent cursor for lightweight notification discovery; never advances the full-sync cursor. */
    fun notificationHistoryId(): String =
        prefs.getString(mailboxKey("notification_history_id"), "").orEmpty()

    fun setNotificationHistoryId(value: String) {
        if (value.isNotBlank()) check(
            prefs.edit().putString(mailboxKey("notification_history_id"), value).commit()
        ) { "Не удалось сохранить Gmail notification History cursor" }
    }

    /** Durable deduplication for messages already surfaced as local notifications. */
    fun isNotificationSeen(gmailMessageId: String): Boolean =
        notificationSeenIds().contains(gmailMessageId)

    fun markNotificationSeen(gmailMessageId: String) {
        if (gmailMessageId.isBlank()) return
        val key = mailboxKey("notification_seen_ids")
        val ids = notificationSeenIds().toMutableSet()
        if (!ids.add(gmailMessageId)) return
        // Keep a bounded recent window to prevent unbounded SharedPreferences growth.
        val bounded = ids.toList().takeLast(2000).toSet()
        check(prefs.edit().putStringSet(key, bounded).commit()) {
            "Не удалось сохранить дедупликацию локальных уведомлений"
        }
    }

    private fun notificationSeenIds(): Set<String> =
        prefs.getStringSet(mailboxKey("notification_seen_ids"), emptySet())?.toSet().orEmpty()

    /** Durable queue: a candidate remains pending until Android accepts the notification. */
    fun pendingNotificationIds(): Set<String> =
        prefs.getStringSet(mailboxKey("pending_notification_ids"), emptySet())?.toSet().orEmpty()

    fun enqueuePendingNotification(gmailMessageId: String) {
        if (gmailMessageId.isBlank()) return
        synchronized(notificationQueueLock) {
            val key = mailboxKey("pending_notification_ids")
            val pending = prefs.getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()
            if (pending.add(gmailMessageId)) {
                check(prefs.edit().putStringSet(key, pending).commit()) {
                    "Не удалось сохранить очередь локальных уведомлений"
                }
            }
        }
    }

    fun acknowledgePendingNotifications(gmailMessageIds: Collection<String>) {
        if (gmailMessageIds.isEmpty()) return
        synchronized(notificationQueueLock) {
            val key = mailboxKey("pending_notification_ids")
            val pending = prefs.getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()
            if (pending.removeAll(gmailMessageIds.toSet())) {
                check(prefs.edit().putStringSet(key, pending).commit()) {
                    "Не удалось подтвердить обработку локальных уведомлений"
                }
            }
        }
    }

    fun setAppForeground(value: Boolean) {
        prefs.edit().putBoolean("app_foreground", value).commit()
    }

    fun isAppForeground(): Boolean = prefs.getBoolean("app_foreground", false)

    // Durable per-mailbox queue: a History ID remains pending until it is processed
    // or Gmail confirms that the message has already disappeared (HTTP 404).
    private fun pendingRetryState(): JSONObject =
        try { JSONObject(prefs.getString(mailboxKey("pending_retry_state"), "{}")) } catch (_: Exception) { JSONObject() }

    fun isPendingHistoryRetryDue(id: String, now: Long = System.currentTimeMillis()): Boolean =
        pendingRetryState().optJSONObject(id)?.optLong("nextAt", 0L)?.let { it <= now } ?: true

    /** Exponential retry delay: 30 s, 60 s, 120 s ... capped at 6 hours. */
    fun schedulePendingHistoryRetry(id: String): Long {
        val key = mailboxKey("pending_retry_state")
        val state = pendingRetryState()
        val previousAttempts = state.optJSONObject(id)?.optInt("attempts", 0) ?: 0
        val exponent = previousAttempts.coerceIn(0, 10)
        val delayMs = (30_000L * (1L shl exponent)).coerceAtMost(6L * 60L * 60L * 1000L)
        state.put(id, JSONObject().put("attempts", previousAttempts + 1).put("nextAt", System.currentTimeMillis() + delayMs))
        check(prefs.edit().putString(key, state.toString()).commit()) { "Не удалось сохранить время повторной обработки Gmail ID" }
        return delayMs
    }

    fun pendingHistoryIds(): Set<String> =
        prefs.getStringSet(mailboxKey("pending_history_ids"), emptySet())?.toSet().orEmpty()

    fun addPendingHistoryIds(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val key = mailboxKey("pending_history_ids")
        val pending = prefs.getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (pending.addAll(ids.filter(String::isNotBlank))) {
            check(prefs.edit().putStringSet(key, pending).commit()) {
                "Не удалось сохранить очередь Gmail History"
            }
        }
    }

    fun removePendingHistoryIds(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val pendingKey = mailboxKey("pending_history_ids")
        val pending = prefs.getStringSet(pendingKey, emptySet())?.toMutableSet() ?: mutableSetOf()
        pending.removeAll(ids.toSet())
        val retryKey = mailboxKey("pending_retry_state")
        val retryState = pendingRetryState()
        ids.forEach(retryState::remove)
        check(prefs.edit().putStringSet(pendingKey, pending).putString(retryKey, retryState.toString()).commit()) {
            "Не удалось очистить состояние обработки Gmail ID"
        }
    }

    /**
     * Atomically finalizes the Gmail IDs and remembers the UT transfer identity.
     * This closes the crash window between Gmail History advancement and durable
     * UT Inbox acknowledgement.
     */
    fun markGmailUtTransferPersisted(
        senderNodeId: String,
        transferId: String,
        gmailMessageIds: Collection<String>,
        mcLabelId: String
    ) {
        require(senderNodeId.isNotBlank() && transferId.isNotBlank())
        val ids = gmailMessageIds.filter(String::isNotBlank).toSet()
        require(ids.isNotEmpty()) { "Gmail message IDs are required for UT finalization" }

        synchronized(deferredUtLock) {
            val processed = prefs.getStringSet("processed", emptySet())?.toMutableSet() ?: mutableSetOf()
            processed.addAll(ids)
            val pendingKey = mailboxKey("pending_history_ids")
            val pending = prefs.getStringSet(pendingKey, emptySet())?.toMutableSet() ?: mutableSetOf()
            pending.removeAll(ids)
            val retryKey = mailboxKey("pending_retry_state")
            val retryState = pendingRetryState()
            ids.forEach(retryState::remove)
            val deferredKey = mailboxKey("deferred_ut_transport_ids")
            val deferred = prefs.getStringSet(deferredKey, emptySet())?.toMutableSet() ?: mutableSetOf()
            deferred.removeAll(ids)
            val finalizedKey = mailboxKey("ut_finalized_transfers")
            val finalized = prefs.getStringSet(finalizedKey, emptySet())?.toMutableSet() ?: mutableSetOf()
            val transferKey = "${senderNodeId.trim()}|${transferId.trim()}"
            finalized.add(transferKey)
            val pendingTransfersKey = mailboxKey("pending_gmail_ut_transfers")
            val pendingTransfers = JSONObject(prefs.getString(pendingTransfersKey, "{}") ?: "{}")
            pendingTransfers.remove(transferKey)
            val editor = prefs.edit()
                .putString(mailboxKey("mc_label_id"), mcLabelId)
                .putStringSet("processed", processed)
                .putStringSet(pendingKey, pending)
                .putString(retryKey, retryState.toString())
                .putStringSet(deferredKey, deferred)
                .putStringSet(finalizedKey, finalized)
                .putString(pendingTransfersKey, pendingTransfers.toString())
            check(editor.commit()) { "Не удалось атомарно завершить Gmail UT transfer" }
        }
    }

    fun savePendingGmailUtTransfer(
        senderNodeId: String,
        transferId: String,
        gmailMessageIds: Collection<String>
    ) {
        require(senderNodeId.isNotBlank() && transferId.isNotBlank())
        val ids = gmailMessageIds.filter(String::isNotBlank).distinct()
        if (ids.isEmpty()) return
        synchronized(deferredUtLock) {
            val storageKey = mailboxKey("pending_gmail_ut_transfers")
            val root = JSONObject(prefs.getString(storageKey, "{}") ?: "{}")
            val transferKey = "${senderNodeId.trim()}|${transferId.trim()}"
            val current = root.optJSONArray(transferKey) ?: JSONArray()
            val known = (0 until current.length()).mapNotNull { current.optString(it).takeIf(String::isNotBlank) }.toMutableSet()
            ids.forEach { id -> if (known.add(id)) current.put(id) }
            root.put(transferKey, current)
            check(prefs.edit().putString(storageKey, root.toString()).commit()) {
                "Не удалось сохранить pending Gmail UT transfer"
            }
        }
    }

    fun pendingGmailUtTransferMessageIds(senderNodeId: String, transferId: String): List<String> {
        if (senderNodeId.isBlank() || transferId.isBlank()) return emptyList()
        val transferKey = "${senderNodeId.trim()}|${transferId.trim()}"
        return synchronized(deferredUtLock) {
            val root = JSONObject(prefs.getString(mailboxKey("pending_gmail_ut_transfers"), "{}") ?: "{}")
            val ids = root.optJSONArray(transferKey) ?: return@synchronized emptyList()
            (0 until ids.length()).mapNotNull { ids.optString(it).takeIf(String::isNotBlank) }
        }
    }

    fun isGmailUtTransferPersisted(senderNodeId: String, transferId: String): Boolean {
        if (senderNodeId.isBlank() || transferId.isBlank()) return false
        val key = "${senderNodeId.trim()}|${transferId.trim()}"
        return prefs.getStringSet(mailboxKey("ut_finalized_transfers"), emptySet())?.contains(key) == true
    }

    /**
     * UT transport mail is not chat content. When the runtime is disabled, retain
     * Gmail IDs in a separate durable queue so normal History sync can advance
     * without losing the envelopes; replay them when UT is enabled.
     */
    fun pendingDeferredUtTransportIds(): Set<String> =
        prefs.getStringSet(mailboxKey("deferred_ut_transport_ids"), emptySet())?.toSet().orEmpty()

    fun isDeferredUtTransportMessage(gmailMessageId: String): Boolean =
        gmailMessageId in pendingDeferredUtTransportIds()

    fun deferUtTransportMessage(gmailMessageId: String) {
        if (gmailMessageId.isBlank()) return
        synchronized(deferredUtLock) {
            val key = mailboxKey("deferred_ut_transport_ids")
            val pending = prefs.getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()
            if (pending.add(gmailMessageId)) {
                check(prefs.edit().putStringSet(key, pending).commit()) {
                    "Не удалось сохранить отложенное UT Gmail сообщение"
                }
            }
        }
        markProcessed(gmailMessageId)
        removePendingHistoryIds(listOf(gmailMessageId))
    }

    fun removeDeferredUtTransportMessages(gmailMessageIds: Collection<String>) {
        if (gmailMessageIds.isEmpty()) return
        synchronized(deferredUtLock) {
            val key = mailboxKey("deferred_ut_transport_ids")
            val pending = prefs.getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()
            if (pending.removeAll(gmailMessageIds.toSet())) {
                check(prefs.edit().putStringSet(key, pending).commit()) {
                    "Не удалось очистить очередь отложенных UT Gmail сообщений"
                }
            }
        }
    }

    fun mcLabelId(): String = prefs.getString(mailboxKey("mc_label_id"), "").orEmpty()
    fun setMcLabelId(value: String) { if (value.isNotBlank()) prefs.edit().putString(mailboxKey("mc_label_id"), value).commit() }
    private fun gmailThreadKey(account: String, chat: String, suffix: String): String =
        "gmail_" + suffix + ":" + account.trim().lowercase() + ":" + chat.trim().lowercase()
    fun gmailThreadId(account: String, chat: String): String =
        prefs.getString(gmailThreadKey(account, chat, "thread"), "").orEmpty()
    fun gmailLastMessageId(account: String, chat: String): String =
        prefs.getString(gmailThreadKey(account, chat, "message"), "").orEmpty()
    fun saveGmailThread(account: String, chat: String, threadId: String?, rfcMessageId: String?) {
        val edit = prefs.edit()
        if (!threadId.isNullOrBlank()) edit.putString(gmailThreadKey(account, chat, "thread"), threadId)
        if (!rfcMessageId.isNullOrBlank()) edit.putString(gmailThreadKey(account, chat, "message"), rfcMessageId)
        edit.commit()
    }
    private fun outgoingRfcMapKey(): String = mailboxKey("outgoing_rfc_message_map")

    private fun normalizeRfcMessageId(value: String): String =
        value.trim().removePrefix("<").removeSuffix(">").trim().lowercase()

    /** Persist the RFC Message-ID -> exact local message/version mapping before UI completion. */
    fun saveOutgoingRfcMessageReference(
        chatEmail: String,
        messageId: String,
        version: Long,
        recipient: String,
        rfcMessageId: String
    ) {
        val normalizedId = normalizeRfcMessageId(rfcMessageId)
        require(normalizedId.isNotBlank())
        val key = outgoingRfcMapKey()
        val map = try { JSONObject(prefs.getString(key, "{}")) } catch (_: Exception) { JSONObject() }
        map.put(normalizedId, JSONObject()
            .put("chatEmail", chatEmail.trim().lowercase())
            .put("messageId", messageId)
            .put("version", version)
            .put("recipient", recipient.trim().lowercase())
            .put("savedAt", System.currentTimeMillis()))
        // Bound local metadata growth while retaining recent delivery references.
        if (map.length() > 2000) {
            val entries = map.keys().asSequence().mapNotNull { id ->
                map.optJSONObject(id)?.optLong("savedAt", 0L)?.let { id to it }
            }.sortedBy { it.second }.take(map.length() - 2000).map { it.first }.toList()
            entries.forEach(map::remove)
        }
        check(prefs.edit().putString(key, map.toString()).commit()) {
            "Не удалось сохранить связь RFC Message-ID с сообщением MC"
        }
    }

    /**
     * Applies an unknown-recipient DSN only when its RFC Message-ID, recipient,
     * local message ID and version all match an outgoing message.
     */
    fun recordUnknownRecipientFailure(
        rfcMessageId: String,
        recipient: String,
        reason: String,
        bounceGmailId: String
    ): Boolean {
        val normalizedId = normalizeRfcMessageId(rfcMessageId)
        if (normalizedId.isBlank()) return false
        val map = try { JSONObject(prefs.getString(outgoingRfcMapKey(), "{}")) } catch (_: Exception) { JSONObject() }
        val reference = map.optJSONObject(normalizedId) ?: return false
        val expectedRecipient = reference.optString("recipient").trim().lowercase()
        val chatEmail = reference.optString("chatEmail")
        val messageId = reference.optString("messageId")
        val version = reference.optLong("version", -1L)
        val parsedFailure = DeliveryFailureProcessor.Failure(
            rfcMessageId, recipient, "failed", "5.1.1", ""
        )
        val outgoingReference = DeliveryFailureProcessor.OutgoingReference(
            normalizedId, expectedRecipient, messageId, version
        )
        if (chatEmail.isBlank() || !DeliveryFailureProcessor.matches(parsedFailure, outgoingReference)) return false

        val allChats = chats().toMutableList()
        val chatIndex = allChats.indexOfFirst { it.email.equals(chatEmail, true) }
        if (chatIndex < 0) return false
        val messages = allChats[chatIndex].messages.toMutableList()
        val messageIndex = messages.indexOfFirst {
            !it.incoming && it.id == messageId && it.version == version &&
                it.recipient.equals(expectedRecipient, true)
        }
        if (messageIndex < 0) return false
        val current = messages[messageIndex]
        if (!DeliveryFailureProcessor.shouldApply(current.state, current.errorCode)) return false

        messages[messageIndex] = current.copy(
            state = DeliveryState.FAILED,
            errorCode = "RECIPIENT_NOT_FOUND",
            errorReason = reason.ifBlank {
                "Адрес электронной почты не существует. Проверьте правильность адреса получателя."
            },
            errorDiagnostics = "Delivery Status Notification Gmail ID: $bounceGmailId\\nRFC Message-ID: $rfcMessageId"
        )
        allChats[chatIndex] = allChats[chatIndex].copy(messages = orderedMessages(messages))
        save(allChats)
        return true
    }

    fun myEmail(): String = prefs.getString("email", "").orEmpty()
    fun setEmail(value: String) { prefs.edit().putString("email", value).commit() }
    fun ownProfileName(): String = prefs.getString("own_profile_name", "").orEmpty()
    fun ownProfileAvatar(): String = prefs.getString("own_profile_avatar", "").orEmpty()
    fun setOwnProfile(name: String?, avatar: String?) {
        prefs.edit().putString("own_profile_name", name.orEmpty().take(200))
            .putString("own_profile_avatar", avatar.orEmpty().take(700)).apply()
    }

    /** Starts or restarts the adaptive Gmail polling window after a successful text send. */
    fun startFastPolling(nowMillis: Long = System.currentTimeMillis()): Boolean = synchronized(fastPollLock) {
        val previousStart = prefs.getLong("fast_poll_started_at", 0L)
        val wasActive = previousStart > 0L && McFastPollPolicy.intervalSeconds(previousStart, nowMillis) != null
        check(prefs.edit().putLong("fast_poll_started_at", nowMillis).remove("fast_poll_last_interval").commit()) {
            "Не удалось сохранить окно ускоренной проверки Gmail"
        }
        wasActive
    }

    fun fastPollIntervalSeconds(nowMillis: Long = System.currentTimeMillis()): Int? = synchronized(fastPollLock) {
        val startedAt = prefs.getLong("fast_poll_started_at", 0L)
        if (startedAt <= 0L) null else McFastPollPolicy.intervalSeconds(startedAt, nowMillis)
    }

    fun finishFastPollingIfExpired(nowMillis: Long = System.currentTimeMillis()): Boolean = synchronized(fastPollLock) {
        val startedAt = prefs.getLong("fast_poll_started_at", 0L)
        if (startedAt <= 0L || McFastPollPolicy.intervalSeconds(startedAt, nowMillis) != null) return@synchronized false
        check(prefs.edit().remove("fast_poll_started_at").remove("fast_poll_last_interval").commit()) {
            "Не удалось завершить окно ускоренной проверки Gmail"
        }
        true
    }

    fun recordFastPollInterval(intervalSeconds: Int): Boolean = synchronized(fastPollLock) {
        val previous = prefs.getInt("fast_poll_last_interval", 0)
        if (previous == intervalSeconds) return@synchronized false
        check(prefs.edit().putInt("fast_poll_last_interval", intervalSeconds).commit()) {
            "Не удалось сохранить текущий интервал ускоренной проверки Gmail"
        }
        true
    }

    fun openIntervalSeconds(): Int = prefs.getInt("sync_open_seconds", 60).coerceAtLeast(60)
    fun minimizedIntervalSeconds(): Int = prefs.getInt("sync_minimized_seconds", 30)
    fun closedIntervalSeconds(): Int = prefs.getInt("sync_closed_seconds", 60)
    fun diagnosticClickEnabled(): Boolean = prefs.getBoolean("sync_diagnostic_click", false)
    fun showMailCheckIndicatorEnabled(): Boolean = prefs.getBoolean("show_mail_check_indicator", false)
    fun showTechnicalInfoEnabled(): Boolean = prefs.getBoolean("show_technical_info_in_email", false)

    fun chatMetadataAlphaPercent(): Int =
        ChatAppearanceSettingsPolicy.normalizeAlphaPercent(prefs.getInt("chat_metadata_alpha_percent", ChatAppearanceSettingsPolicy.DEFAULT_ALPHA_PERCENT))

    fun chatMetadataFontSizeSp(): Int =
        ChatAppearanceSettingsPolicy.normalizeFontSizeSp(prefs.getInt("chat_metadata_font_size_sp", ChatAppearanceSettingsPolicy.DEFAULT_FONT_SIZE_SP))

    fun chatCardAlphaPercent(): Int =
        ChatAppearanceSettingsPolicy.normalizeCardAlphaPercent(prefs.getInt("chat_card_alpha_percent", ChatAppearanceSettingsPolicy.DEFAULT_CARD_ALPHA_PERCENT))

    fun chatMessageFontSizeSp(): Int =
        ChatAppearanceSettingsPolicy.normalizeMessageFontSizeSp(prefs.getInt("chat_message_font_size_sp", ChatAppearanceSettingsPolicy.DEFAULT_MESSAGE_FONT_SIZE_SP))

    fun saveChatAppearanceSettings(alphaPercent: Int, metadataFontSizeSp: Int, cardAlphaPercent: Int, messageFontSizeSp: Int) {
        prefs.edit()
            .putInt("chat_metadata_alpha_percent", ChatAppearanceSettingsPolicy.normalizeAlphaPercent(alphaPercent))
            .putInt("chat_metadata_font_size_sp", ChatAppearanceSettingsPolicy.normalizeFontSizeSp(metadataFontSizeSp))
            .putInt("chat_card_alpha_percent", ChatAppearanceSettingsPolicy.normalizeCardAlphaPercent(cardAlphaPercent))
            .putInt("chat_message_font_size_sp", ChatAppearanceSettingsPolicy.normalizeMessageFontSizeSp(messageFontSizeSp))
            .apply()
    }

    /**
     * Acquires a process-wide lease. Every operation has a unique owner so an old
     * operation can never release a lock that has already been reclaimed by another.
     */
    fun acquireSyncLock(ownerId: String, now: Long = System.currentTimeMillis()): Boolean =
        synchronized(syncLock) {
            require(ownerId.isNotBlank()) { "Владелец блокировки не задан" }
            val currentOwner = prefs.getString("sync_lock_owner", null)
            val leaseUntil = prefs.getLong("sync_lock_until", 0L)
            if (!SyncLockLeasePolicy.canAcquire(currentOwner, leaseUntil, now)) {
                return@synchronized false
            }
            check(prefs.edit()
                .putString("sync_lock_owner", ownerId)
                .putLong("sync_lock_acquired_at", now)
                .putLong("sync_lock_heartbeat_at", now)
                .putLong("sync_lock_until", SyncLockLeasePolicy.leaseUntil(now))
                .commit()) { "Не удалось сохранить блокировку синхронизации" }
            true
        }

    /** Extends only a live lease owned by this exact operation. */
    fun renewSyncLock(ownerId: String, now: Long = System.currentTimeMillis()): Boolean =
        synchronized(syncLock) {
            val currentOwner = prefs.getString("sync_lock_owner", null)
            val leaseUntil = prefs.getLong("sync_lock_until", 0L)
            if (!SyncLockLeasePolicy.canRenew(currentOwner, ownerId, leaseUntil, now)) {
                return@synchronized false
            }
            check(prefs.edit()
                .putLong("sync_lock_heartbeat_at", now)
                .putLong("sync_lock_until", SyncLockLeasePolicy.leaseUntil(now))
                .commit()) { "Не удалось продлить блокировку синхронизации" }
            true
        }

    /** Releases only this operation's lease; stale owners cannot clear a successor's lock. */
    fun releaseSyncLock(ownerId: String): Boolean = synchronized(syncLock) {
        val currentOwner = prefs.getString("sync_lock_owner", null)
        if (!SyncLockLeasePolicy.canRelease(currentOwner, ownerId)) return@synchronized false
        check(prefs.edit()
            .remove("sync_lock_owner")
            .remove("sync_lock_acquired_at")
            .remove("sync_lock_heartbeat_at")
            .putLong("sync_lock_until", 0L)
            .commit()) { "Не удалось освободить блокировку синхронизации" }
        true
    }

    fun saveSyncSettings(open: Int, minimized: Int, closed: Int, diagnosticClick: Boolean, showTechnicalInfo: Boolean, showMailCheckIndicator: Boolean) {
        prefs.edit()
            .putInt("sync_open_seconds", open.coerceIn(60, 86400))
            .putInt("sync_minimized_seconds", minimized.coerceIn(5, 86400))
            .putInt("sync_closed_seconds", closed.coerceIn(60, 604800))
            .putBoolean("sync_diagnostic_click", diagnosticClick)
            .putBoolean("show_technical_info_in_email", showTechnicalInfo)
            .putBoolean("show_mail_check_indicator", showMailCheckIndicator)
            .apply()
    }

    fun isProcessed(id: String): Boolean =
        prefs.getStringSet("processed", emptySet())?.contains(id) == true

    fun processedIds(): Set<String> =
        prefs.getStringSet("processed", emptySet())?.toSet().orEmpty()

    fun markProcessed(id: String) {
        val set = prefs.getStringSet("processed", emptySet())?.toMutableSet() ?: mutableSetOf()
        set.add(id)
        check(prefs.edit().putStringSet("processed", set).commit()) {
            "Не удалось сохранить статус обработки Gmail ID"
        }
    }

    /** Keep self-sent Gmail IDs eligible for receiver-side import despite the sent ledger. */
    fun markSelfSentGmailId(id: String) {
        if (id.isBlank()) return
        val key = mailboxKey("self_sent_gmail_ids")
        val ids = prefs.getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()
        ids.add(id)
        check(prefs.edit().putStringSet(key, ids).commit()) { "Не удалось сохранить self-send Gmail ID" }
    }

    fun isSelfSentGmailId(id: String): Boolean =
        prefs.getStringSet(mailboxKey("self_sent_gmail_ids"), emptySet())?.contains(id) == true

    fun markSelfSentImported(id: String) {
        val key = mailboxKey("self_sent_gmail_ids")
        val ids = prefs.getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (ids.remove(id)) check(prefs.edit().putStringSet(key, ids).commit()) {
            "Не удалось завершить обработку self-send Gmail ID"
        }
    }

    fun isRejectedHistoryId(id: String): Boolean =
        prefs.getStringSet(mailboxKey("rejected_history_ids"), emptySet())?.contains(id) == true

    /**
     * Persist a terminally rejected incoming MC email as a visible chat entry before
     * acknowledging its Gmail ID. Repeated calls are idempotent.
     */
    fun recordRejectedIncoming(
        senderEmail: String?,
        gmailId: String,
        errorCode: String,
        reason: String,
        diagnostics: String
    ): Boolean {
        require(gmailId.isNotBlank()) { "Gmail ID is required for quarantine" }
        if (isRejectedHistoryId(gmailId)) {
            markProcessed(gmailId)
            removePendingHistoryIds(listOf(gmailId))
            return false
        }

        val fallbackChat = "mc-errors@local.invalid"
        val sender = senderEmail?.trim()?.lowercase()?.takeIf { it.contains("@") } ?: fallbackChat
        val now = System.currentTimeMillis() / 1000L
        val messageId = "mc-error:$gmailId"
        val current = chats().toMutableList()
        val alreadyVisible = current.any { chat -> chat.messages.any { it.id == messageId } }
        if (!alreadyVisible) {
            val errorMessage = McMessage(
                id = messageId,
                chatId = sender,
                sender = sender,
                recipient = myEmail(),
                text = reason.ifBlank { "Не удалось обработать входящее сообщение MC" },
                timestamp = now,
                incoming = true,
                state = DeliveryState.FAILED,
                isProcessingError = true,
                errorCode = errorCode.ifBlank { "MC_MESSAGE_REJECTED" },
                errorReason = reason.ifBlank { "Не удалось обработать входящее сообщение MC" },
                errorDiagnostics = diagnostics.take(6000),
                gmailId = gmailId
            )
            val index = current.indexOfFirst { it.email.equals(sender, true) }
            if (index >= 0) {
                current[index] = current[index].copy(
                    messages = orderedMessages(current[index].messages + errorMessage)
                )
            } else {
                current.add(
                    McChat(
                        email = sender,
                        title = if (sender == fallbackChat) "Ошибки обработки" else sender,
                        messages = listOf(errorMessage),
                        nameManuallySet = sender == fallbackChat
                    )
                )
            }
            save(current)
        }

        val rejectedKey = mailboxKey("rejected_history_ids")
        val rejected = prefs.getStringSet(rejectedKey, emptySet())?.toMutableSet() ?: mutableSetOf()
        rejected.add(gmailId)
        check(prefs.edit().putStringSet(rejectedKey, rejected).commit()) {
            "Не удалось сохранить карантин Gmail ID"
        }
        markProcessed(gmailId)
        removePendingHistoryIds(listOf(gmailId))
        removeDeferredUtTransportMessages(listOf(gmailId))
        return true
    }

    /** Creates the ordinary MC conversation for a peer discovered by an authenticated UT handshake. */
    fun ensureChat(email: String): Boolean = synchronized(syncLock) {
        val normalized = email.trim().lowercase(java.util.Locale.ROOT)
        require(normalized.length in 3..254 && '@' in normalized) { "Invalid MC peer address" }
        val current = chats().toMutableList()
        if (current.any { it.email.equals(normalized, true) }) return@synchronized true
        current.add(McChat(normalized))
        save(current)
        cancelChatDeletion(normalized)
        restoreChat(normalized)
        true
    }

    fun restoreChat(email: String) {
        val set = prefs.getStringSet("deleted_chats", emptySet())?.toMutableSet() ?: mutableSetOf()
        set.remove(email.trim().lowercase())
        prefs.edit().putStringSet("deleted_chats", set).apply()
    }

    fun chats(): List<McChat> {
        val root = try { JSONArray(prefs.getString("chats", "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until root.length()).mapNotNull { i ->
            val j = root.optJSONObject(i) ?: return@mapNotNull null
            val messages = j.optJSONArray("messages") ?: JSONArray()
            val parsed = (0 until messages.length()).mapNotNull { k ->
                val m = messages.optJSONObject(k) ?: return@mapNotNull null
                McMessage(
                    m.optString("id"), j.optString("email"), m.optString("sender"),
                    m.optString("recipient"), m.optString("text"), m.optLong("timestamp"),
                    m.optBoolean("incoming"),
                    runCatching { DeliveryState.valueOf(m.optString("state")) }.getOrDefault(DeliveryState.QUEUED),
                    m.optBoolean("spam"),
                    m.optLong("sequence", 0L),
                    m.optLong("version", 1L),
                    m.optBoolean("deleted", false),
                    m.optLong("orderTimestamp", m.optLong("timestamp")),
                    m.optBoolean("processingError", false),
                    m.optString("errorCode"),
                    m.optString("errorReason"),
                    m.optString("errorDiagnostics"),
                    m.optString("gmailId"),
                    m.optString("protocolMessageId").ifBlank { m.optString("id") },
                    m.optString("transport"),
                    m.optString("senderPublicKey"),
                    m.optLong("statusUpdatedAtMs", 0L)
                )
            }
            val email = j.optString("email")
            val storedTitle = j.optString("title", email.substringBefore('@'))
            val manuallyNamed = j.optBoolean("nameManuallySet",
                storedTitle.isNotBlank() &&
                    !storedTitle.equals(email.substringBefore('@'), true) &&
                    !storedTitle.equals(email, true))
            val senderName = j.optString("senderName").takeIf { it.isNotBlank() }
            val displayTitle = when {
                manuallyNamed -> storedTitle
                senderName != null -> senderName
                else -> email
            }
            McChat(email, displayTitle, parsed, manuallyNamed, senderName, j.optString("avatarUrl").takeIf { it.isNotBlank() })
        }.map { chat -> chat.copy(messages = orderedMessages(chat.messages)) }
            .sortedByDescending { it.messages.maxOfOrNull(McMessage::timestamp) ?: 0L }
    }

    /**
     * Idempotently applies a verified MC application message received through UT.
     * The caller marks the durable UT Inbox item delivered only after this commit succeeds.
     */
    fun importUtMessage(parsed: McProtocol.Parsed, transport: String): Boolean = synchronized(syncLock) {
        require(transport in setOf("gmail", "p2p", "audio", "ut")) { "Unsupported UT ingress transport" }
        require(parsed.sender.isNotBlank() && parsed.messageId.isNotBlank()) { "Invalid UT message identity" }
        require(parsed.messageType in setOf("text", "edit", "delete")) { "Unsupported MC application message type" }
        val current = chats().toMutableList()
        val sender = parsed.sender.trim().lowercase(java.util.Locale.ROOT)
        val index = current.indexOfFirst { it.email.equals(sender, true) }
        val existingChat = if (index >= 0) current[index] else McChat(sender)
        val linked = existingChat.messages.filter { it.protocolMessageId == parsed.messageId }
        if (linked.isNotEmpty()) {
            val currentMaxVersion = linked.maxOf { it.version }
            if (parsed.messageVersion < currentMaxVersion) return@synchronized false
            if (parsed.messageVersion == currentMaxVersion) {
                val expectedText = if (parsed.messageType == "delete") "" else parsed.text
                val matchingVersion = linked.filter { it.version == parsed.messageVersion }
                val identical = matchingVersion.isNotEmpty() && matchingVersion.all { existing ->
                    existing.text == expectedText &&
                        existing.deleted == (parsed.messageType == "delete") &&
                        existing.sequence == parsed.sequence &&
                        existing.senderPublicKey == parsed.senderPublicKey
                }
                if (!identical) throw SecurityException("MC protocol message ID/version collision")
                return@synchronized false
            }
        }

        val updatedMessages = if (linked.isNotEmpty()) {
            existingChat.messages.map { existing ->
                if (existing.protocolMessageId == parsed.messageId) existing.copy(
                    text = if (parsed.messageType == "delete") "" else parsed.text,
                    timestamp = if (parsed.messageType == "edit") System.currentTimeMillis() / 1000L else existing.timestamp,
                    version = parsed.messageVersion,
                    sequence = parsed.sequence,
                    deleted = parsed.messageType == "delete",
                    state = if (existing.incoming) DeliveryState.DELIVERED else existing.state,
                    transport = transport,
                    senderPublicKey = parsed.senderPublicKey
                ) else existing
            }
        } else {
            existingChat.messages + McMessage(
                id = parsed.messageId,
                chatId = sender,
                sender = parsed.sender,
                recipient = parsed.recipient,
                text = if (parsed.messageType == "delete") "" else parsed.text,
                timestamp = parsed.timestamp,
                incoming = true,
                state = DeliveryState.DELIVERED,
                sequence = parsed.sequence,
                version = parsed.messageVersion,
                deleted = parsed.messageType == "delete",
                protocolMessageId = parsed.messageId,
                transport = transport,
                senderPublicKey = parsed.senderPublicKey
            )
        }
        val incomingName = parsed.senderName.trim().takeIf { it.isNotBlank() }
        val incomingAvatar = parsed.senderAvatarUrl.trim().takeIf { it.startsWith("https://") }
        val updatedChat = existingChat.copy(
            title = if (!existingChat.nameManuallySet && incomingName != null) incomingName else existingChat.title,
            senderName = incomingName ?: existingChat.senderName,
            avatarUrl = incomingAvatar ?: existingChat.avatarUrl,
            messages = orderedMessages(updatedMessages)
        )
        if (index >= 0) current[index] = updatedChat else current.add(updatedChat)
        save(current)
        true
    }

    /**
     * Atomically applies an outbound delivery-state event to the exact MC message version.
     * UT transport receipts and MC application receipts are deliberately distinct.
     */
    fun applyDeliveryState(
        chatEmail: String,
        protocolMessageId: String,
        messageVersion: Long,
        nextState: DeliveryState,
        transport: String,
        eventTimeMs: Long,
        source: String
    ): DeliveryStateUpdateResult = synchronized(syncLock) {
        val current = chats().toMutableList()
        val chatIndex = current.indexOfFirst { it.email.equals(chatEmail, true) }
        if (chatIndex < 0) return@synchronized DeliveryStateUpdateResult.NOT_FOUND
        val chat = current[chatIndex]
        val messageIndex = chat.messages.indexOfFirst {
            !it.incoming && it.protocolMessageId == protocolMessageId && it.version == messageVersion
        }
        if (messageIndex < 0) return@synchronized DeliveryStateUpdateResult.NOT_FOUND
        val message = chat.messages[messageIndex]
        if (eventTimeMs <= message.statusUpdatedAtMs) return@synchronized DeliveryStateUpdateResult.STALE
        // Authenticated application receipts may travel over a different transport
        // than the original message (P2P first, Gmail piggyback fallback).
        if (!source.startsWith("MC_") &&
            message.transport.isNotBlank() && message.transport != "ut" && message.transport != transport
        ) return@synchronized DeliveryStateUpdateResult.REJECTED
        if (!McUtDeliveryStatePolicy.allowsTransition(message.state, nextState, source)) {
            return@synchronized DeliveryStateUpdateResult.REJECTED
        }
        val updatedMessages = chat.messages.toMutableList()
        updatedMessages[messageIndex] = message.copy(
            state = nextState,
            transport = if (source.startsWith("MC_")) message.transport else transport,
            statusUpdatedAtMs = eventTimeMs
        )
        current[chatIndex] = chat.copy(messages = updatedMessages)
        save(current)
        DeliveryStateUpdateResult.APPLIED
    }

    fun save(chats: List<McChat>) {
        val root = JSONArray()
        chats.forEach { c ->
            val messages = JSONArray()
            c.messages.forEach { m ->
                messages.put(
                    JSONObject()
                        .put("id", m.id).put("sender", m.sender).put("recipient", m.recipient)
                        .put("text", m.text).put("timestamp", m.timestamp).put("incoming", m.incoming)
                        .put("state", m.state.name).put("spam", m.recoveredFromSpam)
                        .put("sequence", m.sequence).put("version", m.version).put("deleted", m.deleted)
                        .put("orderTimestamp", m.orderTimestamp)
                        .put("processingError", m.isProcessingError)
                        .put("errorCode", m.errorCode).put("errorReason", m.errorReason)
                        .put("errorDiagnostics", m.errorDiagnostics).put("gmailId", m.gmailId)
                        .put("protocolMessageId", m.protocolMessageId)
                        .put("transport", m.transport)
                        .put("senderPublicKey", m.senderPublicKey)
                        .put("statusUpdatedAtMs", m.statusUpdatedAtMs)
                )
            }
            root.put(JSONObject().put("email", c.email).put("title", c.title).put("nameManuallySet", c.nameManuallySet).put("senderName", c.senderName).put("avatarUrl", c.avatarUrl).put("messages", messages))
        }
        // Keep read markers only for messages that still exist in the local chat database.
        val existingReadKeys = chats.flatMap { chat ->
            chat.messages.map { message -> readMessageKey(chat.email, message.id) }
        }.toSet()
        val readIds = prefs.getStringSet("read_message_ids", emptySet()).orEmpty()
            .filter { it in existingReadKeys }.toSet()
        // Incoming messages must be durably stored before their Gmail IDs are acknowledged.
        check(prefs.edit()
            .putString("chats", root.toString())
            .putStringSet("read_message_ids", readIds)
            .commit()) {
            "Не удалось надёжно сохранить локальную базу MC"
        }
    }

    fun nextSequence(chatId: String, sender: String): Long {
        val key = "message_sequence:${chatId.lowercase()}:${sender.lowercase()}"
        val stored = prefs.getLong(key, 0L)
        val ownMessages = chats().firstOrNull { it.email.equals(chatId, true) }
            ?.messages?.filter { it.sender.equals(sender, true) }.orEmpty()
        // Legacy MC builds wrote sequence=1 to every message; count those records
        // so the first upgraded message continues after the existing history.
        val existingMax = maxOf(
            ownMessages.maxOfOrNull { it.sequence } ?: 0L,
            ownMessages.size.toLong()
        )
        val next = maxOf(stored, existingMax) + 1L
        prefs.edit().putLong(key, next).commit()
        return next
    }

    fun sequenceForMutation(chatId: String, sender: String, messageId: String, current: Long): Long {
        val messages = chats().firstOrNull { it.email.equals(chatId, true) }
            ?.messages?.filter { it.sender.equals(sender, true) }.orEmpty()
        val collision = current > 0L && messages.any { it.protocolMessageId != messageId && it.sequence == current }
        return if (current <= 0L || collision) nextSequence(chatId, sender) else current
    }

    fun orderedMessages(messages: List<McMessage>): List<McMessage> =
        messages.sortedWith(compareBy<McMessage> { it.orderTimestamp }.thenBy { it.sequence }.thenBy { it.id })

    private fun readMessageKey(chatEmail: String, messageId: String): String =
        "${chatEmail.trim().lowercase()}|$messageId"

    /** Number of incoming, non-deleted messages not yet read in this conversation. */
    fun unreadCount(chatEmail: String): Int {
        val chat = chats().firstOrNull { it.email.equals(chatEmail.trim(), true) } ?: return 0
        return unreadCount(chat)
    }

    /** Counts against the already-loaded chat to avoid reparsing the full chat database per row. */
    fun unreadCount(chat: McChat): Int {
        val readIds = prefs.getStringSet("read_message_ids", emptySet()).orEmpty()
        return chat.messages.count { message ->
            message.incoming &&
                !message.deleted &&
                !message.isProcessingError &&
                readMessageKey(chat.email, message.id) !in readIds
        }
    }

    /**
     * Marks only the incoming message IDs actually visible in the open conversation.
     * Returns the newly-read messages so the caller can queue individual READ receipts.
     */
    fun markMessagesRead(chatEmail: String, messageIds: Set<String>): List<McMessage> = synchronized(syncLock) {
        if (messageIds.isEmpty()) return@synchronized emptyList()
        val chat = chats().firstOrNull { it.email.equals(chatEmail.trim(), true) }
            ?: return@synchronized emptyList()
        val readIds = prefs.getStringSet("read_message_ids", emptySet())?.toMutableSet() ?: mutableSetOf()
        val newlyRead = chat.messages.filter { message ->
            message.id in messageIds && message.incoming && !message.deleted &&
                !message.isProcessingError && readMessageKey(chat.email, message.id) !in readIds
        }
        if (newlyRead.isEmpty()) return@synchronized emptyList()

        // Commit the local read marker and its outbound READ receipt atomically. A crash
        // between two separate writes must never leave a read message without a queued receipt.
        newlyRead.forEach { readIds.add(readMessageKey(chat.email, it.id)) }
        val pending = readPendingStatusReceipts().toMutableList()
        val now = System.currentTimeMillis()
        newlyRead.forEach { message ->
            val receipt = McStatusReceipt(
                chatEmail = chat.email,
                messageId = message.protocolMessageId,
                messageVersion = message.version,
                state = McStatusReceiptState.READ,
                eventTimeMs = now
            )
            val index = pending.indexOfFirst { it.stableKey() == receipt.stableKey() }
            if (index >= 0) {
                if (pending[index].state.ordinal < receipt.state.ordinal) pending[index] = receipt
            } else pending.add(receipt)
        }
        check(prefs.edit()
            .putStringSet("read_message_ids", readIds)
            .putString(STATUS_RECEIPTS_KEY, encodeStatusReceipts(pending))
            .commit()) {
            "Не удалось атомарно сохранить прочтение и очередь подтверждений"
        }
        newlyRead
    }

    /** Persist the strongest pending status for each exact message version. */
    fun enqueueStatusReceipt(receipt: McStatusReceipt): Boolean = synchronized(syncLock) {
        require(receipt.chatEmail.isNotBlank() && receipt.messageId.isNotBlank() &&
            receipt.messageVersion > 0L && receipt.eventTimeMs > 0L)
        val all = readPendingStatusReceipts().toMutableList()
        val index = all.indexOfFirst { it.stableKey() == receipt.stableKey() }
        if (index >= 0) {
            val current = all[index]
            if (current.state.ordinal >= receipt.state.ordinal) return@synchronized false
            all[index] = receipt
        } else all.add(receipt)
        check(prefs.edit().putString(STATUS_RECEIPTS_KEY, encodeStatusReceipts(all)).commit()) {
            "Не удалось сохранить очередь подтверждений сообщений"
        }
        true
    }

    fun pendingStatusReceipts(chatEmail: String? = null): List<McStatusReceipt> = synchronized(syncLock) {
        val all = readPendingStatusReceipts()
        if (chatEmail.isNullOrBlank()) all
        else all.filter { it.chatEmail.equals(chatEmail.trim(), true) }
    }

    /** Remove only receipts no stronger than the version actually transmitted. */
    fun acknowledgeStatusReceipts(receipts: Collection<McStatusReceipt>): Int = synchronized(syncLock) {
        if (receipts.isEmpty()) return@synchronized 0
        val sent = receipts.associateBy { it.stableKey() }
        val all = readPendingStatusReceipts()
        val remaining = all.filter { queued ->
            val delivered = sent[queued.stableKey()]
            delivered == null || queued.state.ordinal > delivered.state.ordinal
        }
        val removed = all.size - remaining.size
        if (removed > 0) {
            check(prefs.edit().putString(STATUS_RECEIPTS_KEY, encodeStatusReceipts(remaining)).commit()) {
                "Не удалось обновить очередь подтверждений сообщений"
            }
        }
        removed
    }

    private fun readPendingStatusReceipts(): List<McStatusReceipt> {
        val array = runCatching { JSONArray(prefs.getString(STATUS_RECEIPTS_KEY, "[]")) }.getOrNull()
            ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val receipt = runCatching {
                    McStatusReceipt(
                        chatEmail = item.getString("chatEmail"),
                        messageId = item.getString("messageId"),
                        messageVersion = item.getLong("messageVersion"),
                        state = McStatusReceiptState.valueOf(item.getString("state")),
                        eventTimeMs = item.getLong("eventTimeMs")
                    )
                }.getOrNull() ?: continue
                if (receipt.chatEmail.isNotBlank() && receipt.messageId.isNotBlank() &&
                    receipt.messageVersion > 0L && receipt.eventTimeMs > 0L
                ) add(receipt)
            }
        }
    }

    private fun encodeStatusReceipts(receipts: List<McStatusReceipt>): String =
        JSONArray().apply {
            receipts.forEach { receipt ->
                put(JSONObject()
                    .put("chatEmail", receipt.chatEmail)
                    .put("messageId", receipt.messageId)
                    .put("messageVersion", receipt.messageVersion)
                    .put("state", receipt.state.name)
                    .put("eventTimeMs", receipt.eventTimeMs))
            }
        }.toString()


    fun lastChat(): String = prefs.getString("last_chat", "").orEmpty()

    fun setLastChat(email: String?) {
        prefs.edit().putString("last_chat", email.orEmpty()).apply()
    }

    fun deleteChat(email: String) {
        val normalized = email.trim().lowercase()
        save(chats().filterNot { it.email.equals(normalized, true) })
        cancelChatDeletion(normalized)
        if (lastChat().equals(normalized, true)) setLastChat(null)
    }
}
