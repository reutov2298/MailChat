package ru.mailchat.app

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.TimeUnit

class GmailTransport(context: Context? = null) {
    class GmailApiException(
        val statusCode: Int,
        val responseBody: String,
        val retryAfterSeconds: Long? = null
    ) : IllegalStateException("Gmail API $statusCode: ${responseBody.take(300)}")
    init {
        context?.applicationContext?.let { app ->
            synchronized(requestMonitor) {
                quotaPreferences = app.getSharedPreferences(QUOTA_PREFERENCES, Context.MODE_PRIVATE)
                quotaBlockedUntilMs = maxOf(
                    quotaBlockedUntilMs,
                    quotaPreferences?.getLong(QUOTA_BLOCKED_UNTIL_KEY, 0L) ?: 0L
                )
                quotaFailureCount = maxOf(
                    quotaFailureCount,
                    quotaPreferences?.getInt(QUOTA_FAILURE_COUNT_KEY, 0) ?: 0
                )
            }
        }
    }

    companion object {
        private const val QUOTA_PREFERENCES = "mc_gmail_api_quota"
        private const val QUOTA_BLOCKED_UNTIL_KEY = "blocked_until_ms"
        private const val QUOTA_FAILURE_COUNT_KEY = "failure_count"
        @Volatile private var quotaPreferences: SharedPreferences? = null

        private fun persistQuotaState() {
            quotaPreferences?.edit()
                ?.putLong(QUOTA_BLOCKED_UNTIL_KEY, quotaBlockedUntilMs)
                ?.putInt(QUOTA_FAILURE_COUNT_KEY, quotaFailureCount)
                ?.apply()
        }

        // Serialize Gmail API calls across all transport instances and keep a
        // minimum gap between request starts to prevent bursts from sync/send/worker.
        private val requestMonitor = Any()
        private var lastRequestStartedAt = 0L
        private const val MIN_REQUEST_GAP_MS = 500L
        private const val QUOTA_BACKOFF_BASE_MS = 60_000L
        private const val QUOTA_BACKOFF_MAX_MS = 6L * 60L * 60L * 1000L
        @Volatile private var quotaBlockedUntilMs = 0L
        @Volatile private var quotaFailureCount = 0

        internal fun quotaBackoffDelayMs(failureCount: Int, retryAfterSeconds: Long? = null): Long {
            val exponent = failureCount.coerceIn(0, 16)
            val exponential = (QUOTA_BACKOFF_BASE_MS * (1L shl exponent)).coerceAtMost(QUOTA_BACKOFF_MAX_MS)
            val retryAfter = retryAfterSeconds?.coerceAtLeast(0L)?.coerceAtMost(7L * 24L * 60L * 60L)?.times(1000L) ?: 0L
            return maxOf(exponential, retryAfter)
        }

        internal fun isQuotaRateLimitResponse(statusCode: Int, responseBody: String): Boolean {
            if (statusCode == 429) return true
            if (statusCode != 403) return false
            val reason = responseBody.lowercase()
            return listOf(
                "ratelimitexceeded", "userratelimitexceeded", "quotaexceeded",
                "rate limit exceeded", "user rate limit exceeded", "quota exceeded",
                "units per minute per user", "too many concurrent"
            ).any(reason::contains)
        }

        fun quotaCooldownRemainingMs(nowMs: Long = System.currentTimeMillis()): Long {
            val until = quotaBlockedUntilMs
            return (until - nowMs).coerceAtLeast(0L)
        }

        private fun recordQuotaBackoff(error: GmailApiException): Long {
            val retryAfter = error.retryAfterSeconds
                ?: Regex("(?i)retry-after\\s*[:=]\\s*(\\d+)").find(error.responseBody)?.groupValues?.get(1)?.toLongOrNull()
            val delayMs = quotaBackoffDelayMs(quotaFailureCount, retryAfter)
            quotaFailureCount = (quotaFailureCount + 1).coerceAtMost(16)
            quotaBlockedUntilMs = maxOf(quotaBlockedUntilMs, System.currentTimeMillis() + delayMs)
            persistQuotaState()
            return (quotaBlockedUntilMs - System.currentTimeMillis()).coerceAtLeast(delayMs)
        }

        internal fun isUtFrameMessageType(messageType: String): Boolean =
            messageType == "ut_frame" || messageType == "ut_payload"

        internal fun expectedUtMimeType(messageType: String): String = when {
            isUtFrameMessageType(messageType) -> "application/vnd.mc.ut-frame"
            messageType == "ut_receipt" -> "application/vnd.mc.ut-receipt"
            else -> ""
        }

        internal fun decodeLegacyUtPayloadFromHeader(headerValue: String): String {
            val compact = headerValue.replace(Regex("\\s+"), "")
            require(compact.isNotBlank()) { "Legacy Gmail UT payload header is empty" }
            val bytes = java.util.Base64.getUrlDecoder().decode(compact)
            return String(bytes, StandardCharsets.UTF_8).also { decoded ->
                require(decoded.toByteArray(StandardCharsets.UTF_8).contentEquals(bytes)) {
                    "Legacy Gmail UT payload header is not valid UTF-8"
                }
            }
        }

        internal fun encodeUtAttachmentPayload(messageType: String, signedTransportText: String): ByteArray = when {
            isUtFrameMessageType(messageType) -> java.util.Base64.getUrlDecoder().decode(signedTransportText)
            messageType == "ut_receipt" -> signedTransportText.toByteArray(StandardCharsets.UTF_8)
            else -> throw IllegalArgumentException("Unsupported UT service message type")
        }.also { require(it.isNotEmpty() && it.size <= 2_100_000) { "UT MIME payload size is invalid" } }

        internal fun decodeUtAttachmentPayload(messageType: String, payloadBytes: ByteArray): String {
            require(payloadBytes.isNotEmpty() && payloadBytes.size <= 2_100_000) { "UT MIME payload size is invalid" }
            return when {
                isUtFrameMessageType(messageType) ->
                    java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(payloadBytes)
                messageType == "ut_receipt" -> String(payloadBytes, StandardCharsets.UTF_8).also { text ->
                    require(text.toByteArray(StandardCharsets.UTF_8).contentEquals(payloadBytes)) {
                        "Gmail UT receipt is not valid UTF-8"
                    }
                }
                else -> throw IllegalArgumentException("Unsupported UT service message type")
            }
        }

        internal fun directMessageBody(
            normalizedText: String,
            technicalLines: List<String>,
            showTechnicalInfo: Boolean
        ): String = buildString {
            append(normalizedText.replace("\n", "\r\n"))
            append("\r\n")
            if (showTechnicalInfo) {
                append("-----BEGIN MC DATA-----\r\n")
                technicalLines.forEach { append(it).append("\r\n") }
                append("-----END MC DATA-----\r\n")
            }
        }

        internal fun visibleBody(messageType: String, normalizedText: String, presentationText: String? = null): String = when (messageType) {
            "ut_frame", "ut_payload" -> {
                val description = "MC / UT — СЛУЖЕБНОЕ ПИСЬМО\n" +
                    "Тип: кадр передачи данных.\n" +
                    "Назначение: передать транспортный пакет устройству-получателю MC. " +
                    "Это письмо участвует в доставке сообщения."
                val readable = presentationText?.takeIf { it.isNotBlank() }?.let {
                    "\n\nСодержимое сообщения (шифрование MC выключено):\n" + McProtocol.normalizeText(it)
                }.orEmpty()
                description + readable
            }
            "ut_receipt" -> "MC / UT — СЛУЖЕБНОЕ ПИСЬМО\n" +
                "Тип: подтверждение получения.\n" +
                "Назначение: сообщить отправителю, что принимающая сторона получила " +
                "и обработала транспортные данные."
            else -> normalizedText
        }
    }

    var onRequestStarted: (() -> Unit)? = null
    var onServerRequest: ((String) -> Unit)? = null
    var onDiagnostic: ((String) -> Unit)? = null
    private val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()

    data class Profile(val email: String, val historyId: String)
    data class OwnProfile(val name: String?, val photoUrl: String?)
    data class HistoryChanges(
        val historyId: String,
        val messageIds: List<String>,
        val deletedMessageIds: List<String> = emptyList()
    )
    data class SendResult(val id: String, val threadId: String?, val rfcMessageId: String)
    data class RemoteMessage(val id: String, val threadId: String?, val from: String, val to: String, val subject: String, val body: String, val internalDate: Long, val spam: Boolean, val headers: Map<String, String>, val senderName: String = "", val mimeTypes: List<String> = emptyList(), val trashed: Boolean = false, val deliveryStatusText: String = "", val embeddedMessageId: String = "", val isDeliveryStatusNotification: Boolean = false)
    data class RemoteMetadata(val id: String, val threadId: String?, val from: String, val headers: Map<String, String>, val trashed: Boolean)

    private fun request(url: String, token: String, method: String = "GET", body: String? = null, contentType: String = "application/json; charset=utf-8"): String {
        val quotaWaitMs = quotaCooldownRemainingMs()
        if (quotaWaitMs > 0L) {
            throw GmailApiException(429, "Gmail quota cooldown active", (quotaWaitMs + 999L) / 1000L)
        }
        var lastError: GmailApiException? = null
        for (attempt in 0..3) {
            try {
                return synchronized(requestMonitor) {
                    val waitMs = MIN_REQUEST_GAP_MS - (System.currentTimeMillis() - lastRequestStartedAt)
                    if (waitMs > 0) Thread.sleep(waitMs)
                    lastRequestStartedAt = System.currentTimeMillis()
                    onRequestStarted?.invoke()
                    val endpoint = url.substringAfter("/gmail/v1", url).substringBefore("?")
                    onServerRequest?.invoke(method + " " + endpoint)
                    val builder = Request.Builder().url(url).header("Authorization", "Bearer " + token)
                    when (method) {
                        "POST" -> builder.post((body ?: "").toRequestBody(contentType.toMediaType()))
                        "PUT" -> builder.put((body ?: "").toRequestBody("application/json; charset=utf-8".toMediaType()))
                        else -> builder.get()
                    }
                    http.newCall(builder.build()).execute().use { response ->
                        val text = response.body?.string().orEmpty()
                        if (!response.isSuccessful) throw GmailApiException(response.code, text, response.header("Retry-After")?.toLongOrNull())
                        if (quotaBlockedUntilMs <= System.currentTimeMillis()) {
                            quotaBlockedUntilMs = 0L
                            quotaFailureCount = 0
                            persistQuotaState()
                        }
                        text
                    }
                }
            } catch (e: GmailApiException) {
                lastError = e
                if (isQuotaRateLimitResponse(e.statusCode, e.responseBody)) {
                    val delayMs = recordQuotaBackoff(e)
                    onDiagnostic?.invoke("Gmail quota/rate limit HTTP ${e.statusCode}; синхронизация приостановлена на ${(delayMs + 999L) / 1000L} сек.")
                    throw e
                }
                val reason = e.responseBody.lowercase()
                val retryable = e.statusCode == 429 ||
                    (e.statusCode == 403 && listOf("ratelimitexceeded", "userratelimitexceeded", "quotaexceeded", "too many concurrent").any(reason::contains))
                if (!retryable || attempt == 3) throw e
                val retryAfter = e.retryAfterSeconds ?: Regex("(?i)retry-after\\s*[:=]\\s*(\\d+)").find(e.responseBody)?.groupValues?.get(1)?.toLongOrNull()
                val backoff = (retryAfter?.times(1000L) ?: (1000L shl attempt)).coerceAtMost(30_000L)
                val jitter = kotlin.random.Random.nextLong(100L, 500L)
                onDiagnostic?.invoke("Gmail API HTTP " + e.statusCode + "; повтор через " + ((backoff + jitter) / 1000.0) + " с")
                Thread.sleep(backoff + jitter)
            } catch (e: java.io.IOException) {
                // Retry only idempotent reads and the read-only Gmail batch endpoint.
                // Never retry messages/send after an ambiguous network failure.
                val safeToRetry = method == "GET" || url.startsWith("https://www.googleapis.com/batch/gmail/v1")
                if (!safeToRetry || attempt == 3) throw e
                val delayMs = (1000L shl attempt).coerceAtMost(8_000L)
                onDiagnostic?.invoke("Gmail network error ${e.javaClass.simpleName}; повтор безопасного запроса через ${delayMs / 1000} сек.")
                Thread.sleep(delayMs)
            }
        }
        throw lastError ?: IllegalStateException("Gmail request failed")
    }

    fun profile(token: String): Profile {
        val j = JSONObject(request("${GmailConfig.GMAIL_API}/profile", token))
        return Profile(j.optString("emailAddress"), j.optString("historyId"))
    }

    fun ownProfile(token: String): OwnProfile {
        val root = JSONObject(request("https://openidconnect.googleapis.com/v1/userinfo", token))
        val name = root.optString("name").trim().take(200).takeIf { it.isNotBlank() }
        val photo = root.optString("picture").trim().takeIf { it.startsWith("https://") && it.length <= 700 }
        onDiagnostic?.invoke("Google profile: namePresent=${!name.isNullOrBlank()}, avatarPresent=${!photo.isNullOrBlank()}")
        return OwnProfile(name, photo)
    }

    fun send(
        token: String, from: String, to: String, text: String, chatId: String, publicKey: String,
        messageId: String = UUID.randomUUID().toString(), sequence: Long = 1L,
        messageVersion: Long = 1L, messageType: String = "text",
        messageTimestamp: Long? = null, senderName: String? = null, senderAvatarUrl: String? = null,
        threadId: String? = null, previousRfcMessageId: String? = null,
        showTechnicalInfo: Boolean = false,
        presentationText: String? = null,
        sign: (ByteArray) -> String
    ): SendResult {
        val id = messageId
        val ts = messageTimestamp ?: System.currentTimeMillis() / 1000
        val normalizedText = McProtocol.normalizeText(text)
        require(messageType == "ut_payload") {
            "Gmail sends MC messages only as UT payloads through the Gmail UT adapter"
        }
        // UT control envelopes are machine payloads. Keep their signed payload in
        // X-MC-Text-Base64, but show a human-readable explanation in Gmail's body.
        // User message bodies remain unchanged and readable when MC encryption is off.
        val visibleBody = visibleBody(messageType, normalizedText, presentationText)
        val senderId = "android-${android.os.Build.MODEL}"
        val version = "1.0.0-prototype"
        val sequenceValue = sequence.toString()
        val messageVersionValue = messageVersion.toString()
        val protocol = "3"
        val keyId = from
        val canonicalInput = McProtocol.CanonicalInput(
            id, chatId, senderId, from, to, version, messageType, ts.toString(),
            sequenceValue, keyId, publicKey, normalizedText, messageVersionValue,
            protocol in setOf("2", "3"), protocol, senderName.orEmpty().take(200), senderAvatarUrl.orEmpty().take(700)
        )
        val canonical = McProtocol.canonical(canonicalInput)
        val signature = sign(canonical.toByteArray(StandardCharsets.UTF_8))
        McProtocol.signatureDiagnostics("sender", canonicalInput, signature).forEach { onDiagnostic?.invoke(it) }
        val technical = mutableListOf(
            "X-MC-Protocol: $protocol", "X-MC-Message-ID: $id", "X-MC-Chat-ID: $chatId",
            "X-MC-Sender-ID: $senderId", "X-MC-Sender: $from", "X-MC-Recipient: $to",
            "X-MC-Version: $version", "X-MC-Message-Type: $messageType", "X-MC-Timestamp: $ts",
            "X-MC-Sequence: $sequenceValue", "X-MC-Key-ID: $keyId", "X-MC-Public-Key: $publicKey",
            "X-MC-Signature-Algorithm: Ed25519", "X-MC-Signature: $signature"
        )
        technical.add(10, "X-MC-Message-Version: $messageVersionValue")
        val nameHeader = Base64.encodeToString(senderName.orEmpty().take(200).toByteArray(StandardCharsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val avatarHeader = Base64.encodeToString(senderAvatarUrl.orEmpty().take(700).toByteArray(StandardCharsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        technical.add("X-MC-Sender-Name: $nameHeader")
        technical.add("X-MC-Sender-Avatar: $avatarHeader")
        // Preserve the exact signed UTF-8 text independently of Gmail MIME body normalization.
        val textBase64 = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(normalizedText.toByteArray(StandardCharsets.UTF_8))
        val dataTechnical = technical.toMutableList()
        dataTechnical.add("X-MC-Text-Base64: " + textBase64.chunked(72).joinToString("\r\n "))
        val isUtControl = isUtFrameMessageType(messageType) || messageType == "ut_receipt"
        val utMimeType = expectedUtMimeType(messageType)
        val utFileName = if (isUtFrameMessageType(messageType)) "mc-ut-frame.bin" else "mc-ut-receipt.json"
        val mimeBoundary = "mc_ut_" + UUID.randomUUID().toString().replace("-", "")
        // Store binary frame bytes in MIME; preserve the signed textual representation on receive.
        val attachmentBytes = if (isUtControl) encodeUtAttachmentPayload(messageType, normalizedText)
            else normalizedText.toByteArray(StandardCharsets.UTF_8)
        val attachmentBase64 = java.util.Base64.getMimeEncoder(76, "\r\n".toByteArray(StandardCharsets.US_ASCII))
            .encodeToString(attachmentBytes)
        val rfcMessageId = "<" + UUID.randomUUID().toString() + "@mc.local>"
        val replyReference = previousRfcMessageId?.trim()?.takeIf {
            it.length in 3..998 && it.startsWith("<") && it.endsWith(">") &&
                !it.contains('\r') && !it.contains('\n') && !it.any { ch -> ch.code < 32 || ch.code == 127 }
        }
        val mime = buildString {
            append("From: $from\r\nTo: $to\r\nSubject: " + (if (isUtControl) "[MC] UT service message" else "[MC] Message") + "\r\n")
            append("Message-ID: " + rfcMessageId + "\r\n")
            if (replyReference != null) {
                append("In-Reply-To: " + replyReference + "\r\n")
                append("References: " + replyReference + "\r\n")
            }
            append("MIME-Version: 1.0\r\n")
            if (isUtControl) {
                append("Content-Type: multipart/mixed; boundary=\"").append(mimeBoundary).append("\"\r\n")
            } else {
                append("Content-Type: text/plain; charset=UTF-8\r\n")
            }
            technical.forEach { append(it).append("\r\n") }
            if (!isUtControl) {
                append("X-MC-Text-Base64: ").append(textBase64.chunked(72).joinToString("\r\n ")).append("\r\n")
            }
            append("\r\n")
            if (isUtControl) {
                append("--").append(mimeBoundary).append("\r\n")
                append("Content-Type: text/plain; charset=UTF-8\r\n")
                append("Content-Transfer-Encoding: 8bit\r\n\r\n")
                append(visibleBody.replace("\n", "\r\n")).append("\r\n")
                append("--").append(mimeBoundary).append("\r\n")
                append("Content-Type: ").append(utMimeType).append("; name=\"").append(utFileName).append("\"\r\n")
                append("Content-Disposition: attachment; filename=\"").append(utFileName).append("\"\r\n")
                append("Content-Transfer-Encoding: base64\r\n\r\n")
                append(attachmentBase64).append("\r\n")
                append("--").append(mimeBoundary).append("--\r\n")
            } else {
                append(directMessageBody(normalizedText, dataTechnical, showTechnicalInfo))
            }
        }
        val encoded = Base64.encodeToString(mime.toByteArray(StandardCharsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val payloadObject = JSONObject().put("raw", encoded)
        if (!threadId.isNullOrBlank()) payloadObject.put("threadId", threadId)
        val result = JSONObject(request(GmailConfig.GMAIL_API + "/messages/send", token, "POST", payloadObject.toString()))
        return SendResult(result.optString("id", id), result.optString("threadId").takeIf { it.isNotBlank() }, rfcMessageId)
    }

    fun list(token: String, query: String, max: Int = 50, excludeIds: Set<String> = emptySet()): List<RemoteMessage> {
        val q = URLEncoder.encode(query, "UTF-8")
        var pageToken: String? = null
        val result = mutableListOf<RemoteMessage>()
        var candidateCount = 0
        var skippedCount = 0
        do {
            val url = buildString {
                append(GmailConfig.GMAIL_API).append("/messages?maxResults=").append(max.coerceIn(1, 100))
                append("&includeSpamTrash=true&q=").append(q)
                if (!pageToken.isNullOrBlank()) append("&pageToken=").append(URLEncoder.encode(pageToken, "UTF-8"))
            }
            val root = JSONObject(request(url, token))
            val ids = root.optJSONArray("messages")
            val messageIds = if (ids == null) emptyList() else (0 until ids.length())
                .mapNotNull { ids.optJSONObject(it)?.optString("id")?.takeIf(String::isNotBlank) }
                .distinct()
                .filterNot(excludeIds::contains)
            candidateCount += ids?.length() ?: 0
            skippedCount += (ids?.length() ?: 0) - messageIds.size
            result.addAll(getMessages(token, messageIds))
            pageToken = root.optString("nextPageToken").takeIf { it.isNotBlank() }
        } while (pageToken != null)
        onDiagnostic?.invoke("Gmail list: кандидатов=" + candidateCount + ", уже обработанных исключено=" + skippedCount + ", загружено=" + result.size)
        return result
    }

    /** Returns only message IDs added after the durable Gmail history cursor. */
    fun history(token: String, startHistoryId: String, maxResults: Int = 100): HistoryChanges {
        require(startHistoryId.isNotBlank()) { "Gmail history cursor is empty" }
        var pageToken: String? = null
        var latestHistoryId = startHistoryId
        val ids = linkedSetOf<String>()
        val deletedIds = linkedSetOf<String>()
        do {
            val query = buildString {
                append("startHistoryId=").append(URLEncoder.encode(startHistoryId, "UTF-8"))
                append("&historyTypes=messageAdded")
                append("&historyTypes=messageDeleted")
                append("&historyTypes=labelAdded")
                append("&maxResults=").append(maxResults.coerceIn(1, 500))
                if (!pageToken.isNullOrBlank()) append("&pageToken=").append(URLEncoder.encode(pageToken, "UTF-8"))
            }
            val root = JSONObject(request(GmailConfig.GMAIL_API + "/history?" + query, token))
            root.optString("historyId").takeIf { it.isNotBlank() }?.let { latestHistoryId = it }
            val history = root.optJSONArray("history")
            if (history != null) for (i in 0 until history.length()) {
                val entry = history.optJSONObject(i) ?: continue
                val added = entry.optJSONArray("messagesAdded")
                if (added != null) for (j in 0 until added.length()) {
                    val message = added.optJSONObject(j)?.optJSONObject("message") ?: continue
                    message.optString("id").takeIf { it.isNotBlank() }?.let(ids::add)
                }
                val deleted = entry.optJSONArray("messagesDeleted")
                if (deleted != null) for (j in 0 until deleted.length()) {
                    val message = deleted.optJSONObject(j)?.optJSONObject("message") ?: continue
                    message.optString("id").takeIf { it.isNotBlank() }?.let(deletedIds::add)
                }
                // Moving a message to Gmail Trash is represented as a TRASH label addition.
                val labelAdded = entry.optJSONArray("labelsAdded")
                if (labelAdded != null) for (j in 0 until labelAdded.length()) {
                    val change = labelAdded.optJSONObject(j) ?: continue
                    val labels = change.optJSONArray("labelIds") ?: continue
                    val isTrash = (0 until labels.length()).any { labels.optString(it) == "TRASH" }
                    if (isTrash) {
                        change.optJSONObject("message")?.optString("id")
                            ?.takeIf { it.isNotBlank() }?.let(deletedIds::add)
                    }
                }
            }
            pageToken = root.optString("nextPageToken").takeIf { it.isNotBlank() }
        } while (pageToken != null)
        ids.removeAll(deletedIds)
        onDiagnostic?.invoke("Gmail History: новых ID=" + ids.size + "; удалённых ID=" + deletedIds.size + "; historyId=" + latestHistoryId)
        return HistoryChanges(latestHistoryId, ids.toList(), deletedIds.toList())
    }

    /**
     * Fetches only Gmail message metadata and the explicitly requested headers.
     * No MIME body, attachment, or message content is downloaded.
     */
    fun getMessageMetadata(
        token: String,
        id: String,
        requestedHeaders: List<String> = listOf(
            "From", "To", "Message-ID",
            "X-MC-Protocol", "X-MC-Message-ID", "X-MC-Message-Type", "X-MC-Sender",
            "X-MC-Recipient", "X-MC-Signature", "X-MC-Public-Key"
        )
    ): RemoteMetadata {
        val query = buildString {
            append("format=metadata")
            requestedHeaders.distinct().forEach { header ->
                append("&metadataHeaders=").append(URLEncoder.encode(header, "UTF-8"))
            }
        }
        val root = JSONObject(request(
            GmailConfig.GMAIL_API + "/messages/" + URLEncoder.encode(id, "UTF-8") + "?" + query,
            token
        ))
        val payload = root.optJSONObject("payload")
        val headersJson = payload?.optJSONArray("headers")
        val headers = linkedMapOf<String, String>()
        if (headersJson != null) {
            for (index in 0 until headersJson.length()) {
                val header = headersJson.optJSONObject(index) ?: continue
                val name = header.optString("name").trim().lowercase()
                val value = header.optString("value").trim()
                if (name.isNotBlank()) headers[name] = value
            }
        }
        val labels = root.optJSONArray("labelIds")
        val trashed = labels != null && (0 until labels.length()).any { labels.optString(it) == "TRASH" }
        return RemoteMetadata(
            id = root.optString("id", id),
            threadId = root.optString("threadId").takeIf { it.isNotBlank() },
            from = headers["from"].orEmpty(),
            headers = headers,
            trashed = trashed
        )
    }

    /** Fetches only the supplied, already deduplicated IDs, in small batches. */
    fun getMessages(token: String, ids: List<String>, batchSize: Int = 10): List<RemoteMessage> {
        if (ids.isEmpty()) return emptyList()
        val uniqueIds = ids.distinct()
        val result = mutableListOf<RemoteMessage>()
        var deletedBeforeFetch = 0
        uniqueIds.chunked(batchSize.coerceIn(1, 20)).forEach { batchIds ->
            var attempt = 0
            var batchComplete = false
            while (!batchComplete) {
                try {
                    val boundary = "mc_batch_" + UUID.randomUUID().toString().replace("-", "")
                    val body = buildString {
                        batchIds.forEachIndexed { index, id ->
                            append("--").append(boundary).append("\r\nContent-Type: application/http\r\n")
                            append("Content-ID: <mc-").append(index).append(">\r\n\r\n")
                            append("GET /gmail/v1/users/me/messages/").append(id).append("?format=full HTTP/1.1\r\n\r\n")
                        }
                        append("--").append(boundary).append("--\r\n")
                    }
                    val response = request("https://www.googleapis.com/batch/gmail/v1", token, "POST", body, "multipart/mixed; boundary=" + boundary)
                    val responseBoundary = Regex("(?m)^--([^\r\n]+)").find(response.trimStart())?.groupValues?.get(1)?.removeSuffix("--")
                        ?: throw IllegalStateException("Gmail batch response has no boundary")
                    val batchResult = mutableListOf<RemoteMessage>()
                    var missingInGmail = 0
                    response.split("--" + responseBoundary).forEach { part ->
                        val httpStart = part.indexOf("HTTP/1.")
                        if (httpStart < 0) return@forEach
                        val status = Regex("HTTP/1\\.[01]\\s+(\\d{3})").find(part.substring(httpStart))?.groupValues?.get(1)?.toIntOrNull()
                        if (status == 404) {
                            missingInGmail++
                            return@forEach
                        }
                        if (status != null && status !in 200..299) {
                            val retryAfter = Regex("(?im)^Retry-After:\\s*(\\d+)").find(part)?.groupValues?.get(1)?.toLongOrNull()
                            throw GmailApiException(status, part.substring(httpStart).take(300), retryAfter)
                        }
                        val jsonStart = part.indexOf("{", httpStart)
                        val jsonEnd = part.lastIndexOf("}")
                        if (jsonStart < 0 || jsonEnd < jsonStart) return@forEach
                        val j = JSONObject(part.substring(jsonStart, jsonEnd + 1))
                        try {
                        val payload = j.optJSONObject("payload")
                        val mimeTypes = mutableListOf<String>()
                        fun collectMimeTypes(part: JSONObject?) {
                            if (part == null) return
                            part.optString("mimeType").takeIf { it.isNotBlank() }?.let(mimeTypes::add)
                            val nested = part.optJSONArray("parts") ?: return
                            for (partIndex in 0 until nested.length()) collectMimeTypes(nested.optJSONObject(partIndex))
                        }
                        collectMimeTypes(payload)
                        val deliveryStatusParts = mutableListOf<String>()
                        var embeddedMessageId = ""
                        fun collectDeliveryMetadata(part: JSONObject?, insideOriginalMessage: Boolean = false) {
                            if (part == null) return
                            val mimeType = part.optString("mimeType")
                            val encodedPart = part.optJSONObject("body")?.optString("data").orEmpty()
                            val isOriginalPart = insideOriginalMessage || mimeType.equals("message/rfc822", true)

                            if (mimeType.equals("message/delivery-status", true)) {
                                if (encodedPart.isNotBlank()) {
                                    decode(encodedPart).takeIf { it.isNotBlank() }?.let(deliveryStatusParts::add)
                                }
                                val reportParts = part.optJSONArray("parts")
                                if (reportParts != null) for (i in 0 until reportParts.length()) {
                                    val child = reportParts.optJSONObject(i) ?: continue
                                    val childData = child.optJSONObject("body")?.optString("data").orEmpty()
                                    if (child.optString("mimeType").startsWith("text/", true) && childData.isNotBlank()) {
                                        decode(childData).takeIf { it.isNotBlank() }?.let(deliveryStatusParts::add)
                                    }
                                }
                            }

                            if (isOriginalPart && embeddedMessageId.isBlank()) {
                                val nestedHeaders = part.optJSONArray("headers")
                                if (nestedHeaders != null) for (headerIndex in 0 until nestedHeaders.length()) {
                                    val nestedHeader = nestedHeaders.optJSONObject(headerIndex) ?: continue
                                    if (nestedHeader.optString("name").equals("Message-ID", true)) {
                                        embeddedMessageId = nestedHeader.optString("value").trim()
                                    }
                                }
                                if (embeddedMessageId.isBlank() && encodedPart.isNotBlank()) {
                                    val embeddedRaw = decode(encodedPart)
                                    embeddedMessageId = Regex("(?im)^Message-ID\\s*:\\s*(<[^>\\s]+>)")
                                        .find(embeddedRaw)?.groupValues?.get(1).orEmpty()
                                }
                            }

                            val nestedParts = part.optJSONArray("parts")
                            if (nestedParts != null) for (nestedIndex in 0 until nestedParts.length()) {
                                collectDeliveryMetadata(nestedParts.optJSONObject(nestedIndex), isOriginalPart)
                            }
                        }
                        collectDeliveryMetadata(payload)
                        val headers = payload?.optJSONArray("headers")
                        var from = ""; var to = ""; var subject = ""
                        val headerMap = linkedMapOf<String, String>()
                        if (headers != null) for (i in 0 until headers.length()) {
                            val h = headers.getJSONObject(i); val name = h.optString("name"); val value = h.optString("value")
                            headerMap[name.lowercase()] = value
                            when (name.lowercase()) { "from" -> from = value; "to" -> to = value; "subject" -> subject = value }
                        }
                        // UT machine payloads live in a typed MIME attachment. Rehydrate the
                        // virtual signed-text header consumed by McProtocol without exposing
                        // the binary payload in the visible text/plain body.
                        val mcMessageType = headerMap["x-mc-message-type"].orEmpty()
                        val expectedUtMime = expectedUtMimeType(mcMessageType)
                        if (expectedUtMime.isNotBlank()) {
                            val matchingParts = mutableListOf<JSONObject>()
                            fun collectUtParts(part: JSONObject?) {
                                if (part == null) return
                                if (part.optString("mimeType").equals(expectedUtMime, true)) matchingParts.add(part)
                                val nested = part.optJSONArray("parts") ?: return
                                for (partIndex in 0 until nested.length()) collectUtParts(nested.optJSONObject(partIndex))
                            }
                            collectUtParts(payload)
                            require(matchingParts.size <= 1) {
                                "Gmail UT MIME payload duplicated for $mcMessageType"
                            }
                            val signedTransportText = if (matchingParts.isEmpty()) {
                                // Compatibility with already-sent legacy UT mail: older MC builds
                                // stored the signed wire text in X-MC-Text-Base64 instead of a
                                // typed MIME part. Signature verification still runs in MC.
                                val legacyBase64 = headerMap["x-mc-text-base64"].orEmpty()
                                require(legacyBase64.isNotBlank()) {
                                    "Gmail UT MIME payload missing for $mcMessageType; legacy signed payload absent"
                                }
                                decodeLegacyUtPayloadFromHeader(legacyBase64)
                            } else {
                                val partBody = matchingParts.single().optJSONObject("body")
                                    ?: throw IllegalStateException("Gmail UT MIME part has no body")
                                val inlineData = partBody.optString("data").takeIf { it.isNotBlank() }
                                val payloadBytes = if (inlineData != null) {
                                    Base64.decode(inlineData, Base64.URL_SAFE or Base64.NO_WRAP)
                                } else {
                                    val attachmentId = partBody.optString("attachmentId").takeIf { it.isNotBlank() }
                                        ?: throw IllegalStateException("Gmail UT MIME part has neither data nor attachmentId")
                                    val attachmentJson = JSONObject(request(
                                        GmailConfig.GMAIL_API + "/messages/" + j.optString("id") +
                                            "/attachments/" + URLEncoder.encode(attachmentId, "UTF-8"),
                                        token
                                    ))
                                    val attachmentData = attachmentJson.optString("data").takeIf { it.isNotBlank() }
                                        ?: throw IllegalStateException("Gmail UT attachment returned no data")
                                    Base64.decode(attachmentData, Base64.URL_SAFE or Base64.NO_WRAP)
                                }
                                require(payloadBytes.isNotEmpty() && payloadBytes.size <= 2_100_000) {
                                    "Gmail UT MIME payload size is invalid"
                                }
                                decodeUtAttachmentPayload(mcMessageType, payloadBytes)
                            }
                            headerMap["x-mc-text-base64"] = java.util.Base64.getUrlEncoder()
                                .withoutPadding().encodeToString(signedTransportText.toByteArray(StandardCharsets.UTF_8))
                        }
                        val labels = j.optJSONArray("labelIds")
                        val labelIds = (0 until (labels?.length() ?: 0)).map { labels!!.optString(it) }
                        val spam = "SPAM" in labelIds
                        val trashed = GmailHistorySyncPolicy.hasTrashLabel(labelIds)
                        val humanReadableBody = extractBody(payload)
                        val contentType = headerMap["content-type"].orEmpty()
                        val structuredDsn = mimeTypes.any { it.equals("message/delivery-status", true) } ||
                            (mimeTypes.any { it.equals("multipart/report", true) } &&
                                contentType.contains("report-type=delivery-status", true))
                        val bounceSender = from.contains("mailer-daemon", true) ||
                            from.contains("postmaster", true)
                        val bounceSubject = Regex(
                            "(?i)(delivery status notification|undeliverable|delivery failure|returned mail|failure notice|mail delivery failed)"
                        ).containsMatchIn(decodeEncodedWords(subject))
                        val isDsn = structuredDsn || (bounceSender && bounceSubject)
                        val reportText = deliveryStatusParts.joinToString("\n\n")
                            .ifBlank { humanReadableBody }
                        if (isDsn) {
                            onDiagnostic?.invoke(
                                "Gmail DSN candidate: id=${j.optString("id")}; structured=$structuredDsn; " +
                                    "sender=${from.take(120)}; subject=${subject.take(160)}; " +
                                    "mime=${mimeTypes.joinToString(",")}; reportBytes=${reportText.toByteArray(StandardCharsets.UTF_8).size}"
                            )
                        }
                        batchResult += RemoteMessage(j.optString("id"), j.optString("threadId"), from, to, subject,
                            humanReadableBody, j.optString("internalDate").toLongOrNull() ?: 0L, spam, headerMap,
                            parseSenderDisplayName(from), mimeTypes, trashed,
                            reportText, embeddedMessageId, isDsn)
                        } catch (e: GmailApiException) {
                            throw e
                        } catch (e: java.io.IOException) {
                            throw e
                        } catch (e: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw e
                        } catch (e: Exception) {
                            // A malformed individual message must not abort the entire Gmail
                            // batch and block unrelated valid chat messages. Preserve its
                            // signed MC headers so MainActivity can quarantine that one ID.
                            val fallbackPayload = j.optJSONObject("payload")
                            val fallbackHeaders = linkedMapOf<String, String>()
                            val fallbackHeaderArray = fallbackPayload?.optJSONArray("headers")
                            if (fallbackHeaderArray != null) {
                                for (headerIndex in 0 until fallbackHeaderArray.length()) {
                                    val header = fallbackHeaderArray.optJSONObject(headerIndex) ?: continue
                                    val name = header.optString("name").trim().lowercase()
                                    if (name.isNotBlank()) fallbackHeaders[name] = header.optString("value")
                                }
                            }
                            val fallbackFrom = fallbackHeaders["from"].orEmpty()
                            val fallbackTo = fallbackHeaders["to"].orEmpty()
                            val fallbackSubject = fallbackHeaders["subject"].orEmpty()
                            val fallbackLabels = j.optJSONArray("labelIds")
                            val fallbackLabelIds = (0 until (fallbackLabels?.length() ?: 0))
                                .map { fallbackLabels!!.optString(it) }
                            val fallbackId = j.optString("id")
                            onDiagnostic?.invoke(
                                "Gmail message parse failed; isolating message for MC quarantine: id=" + fallbackId +
                                    "; type=" + fallbackHeaders["x-mc-message-type"].orEmpty() +
                                    "; reason=" + e.javaClass.simpleName + ": " + e.message.orEmpty().take(160)
                            )
                            batchResult += RemoteMessage(
                                fallbackId,
                                j.optString("threadId").takeIf { it.isNotBlank() },
                                fallbackFrom,
                                fallbackTo,
                                fallbackSubject,
                                extractBody(fallbackPayload),
                                j.optString("internalDate").toLongOrNull() ?: 0L,
                                "SPAM" in fallbackLabelIds,
                                fallbackHeaders,
                                parseSenderDisplayName(fallbackFrom),
                                emptyList(),
                                GmailHistorySyncPolicy.hasTrashLabel(fallbackLabelIds),
                                "",
                                "",
                                false
                            )
                        }
                    }
                    val returnedIds = batchResult.map { it.id }
                    if (returnedIds.size != returnedIds.distinct().size || returnedIds.any { it !in batchIds }) {
                        throw IllegalStateException("Gmail batch вернул повторный или неожиданный ID")
                    }
                    if (batchResult.size + missingInGmail != batchIds.size) {
                        throw IllegalStateException("Gmail batch вернул неполный набор сообщений")
                    }
                    result.addAll(batchResult)
                    deletedBeforeFetch += missingInGmail
                    batchComplete = true
                } catch (e: GmailApiException) {
                    if (isQuotaRateLimitResponse(e.statusCode, e.responseBody)) {
                        val delayMs = if (quotaCooldownRemainingMs() > 0L) {
                            quotaCooldownRemainingMs()
                        } else {
                            recordQuotaBackoff(e)
                        }
                        onDiagnostic?.invoke("Gmail batch quota/rate limit HTTP ${e.statusCode}; синхронизация приостановлена на ${(delayMs + 999L) / 1000L} сек.")
                        throw e
                    }
                    val reason = e.responseBody.lowercase()
                    val retryable = e.statusCode == 429 ||
                        (e.statusCode == 403 && listOf("ratelimitexceeded", "userratelimitexceeded", "quotaexceeded", "too many concurrent").any(reason::contains))
                    if (!retryable || attempt >= 3) throw e
                    val delayMs = (e.retryAfterSeconds?.times(1000L) ?: (1000L shl attempt)).coerceAtMost(30_000L) + kotlin.random.Random.nextLong(100L, 500L)
                    onDiagnostic?.invoke("Gmail batch: HTTP " + e.statusCode + "; повтор пакета через " + delayMs + " мс")
                    Thread.sleep(delayMs)
                    attempt++
                }
            }
        }
        onDiagnostic?.invoke("Gmail batch: ID=" + uniqueIds.size + ", загружено=" + result.size + ", уже удалено в Gmail=" + deletedBeforeFetch)
        return result
    }

    /** Creates the user's MC label once and returns its mailbox-local ID. */
    fun ensureMcLabel(token: String): String {
        val root = JSONObject(request(GmailConfig.GMAIL_API + "/labels", token))
        val labels = root.optJSONArray("labels")
        if (labels != null) for (i in 0 until labels.length()) {
            val label = labels.optJSONObject(i) ?: continue
            if (label.optString("name").equals("MC", true)) return label.optString("id")
        }
        val created = JSONObject(request(GmailConfig.GMAIL_API + "/labels", token, "POST",
            JSONObject().put("name", "MC").put("labelListVisibility", "labelShow").put("messageListVisibility", "show").toString()))
        val id = created.optString("id")
        require(id.isNotBlank()) { "Gmail не вернул ID метки MC" }
        onDiagnostic?.invoke("Создана метка Gmail MC")
        return id
    }

    /** Marks a verified and locally persisted incoming message as MC and archives it. */
    fun labelIncoming(token: String, messageId: String, labelId: String): String {
        fun modify(id: String) {
            val body = JSONObject()
                .put("addLabelIds", org.json.JSONArray().put(id))
                .put("removeLabelIds", org.json.JSONArray().put("INBOX"))
                .toString()
            request(GmailConfig.GMAIL_API + "/messages/" + messageId + "/modify", token, "POST", body)
        }
        return try {
            modify(labelId)
            labelId
        } catch (e: GmailApiException) {
            if (e.statusCode != 400 || !e.responseBody.contains("label", true)) throw e
            val replacement = ensureMcLabel(token)
            modify(replacement)
            onDiagnostic?.invoke("Метка MC была удалена в Gmail и создана повторно")
            replacement
        }
    }

    /** Adds the MC label to a sent message without removing SENT. */
    fun labelSent(token: String, messageId: String, labelId: String): String {
        fun modify(id: String) {
            val body = JSONObject().put("addLabelIds", org.json.JSONArray().put(id)).toString()
            request(GmailConfig.GMAIL_API + "/messages/" + messageId + "/modify", token, "POST", body)
        }
        return try {
            modify(labelId)
            labelId
        } catch (e: GmailApiException) {
            if (e.statusCode != 400 || !e.responseBody.contains("label", true)) throw e
            val replacement = ensureMcLabel(token)
            modify(replacement)
            onDiagnostic?.invoke("Метка MC была удалена в Gmail и создана повторно")
            replacement
        }
    }


    private fun parseSenderDisplayName(from: String): String {
        val normalized = from.replace(Regex("\\s+"), " ").trim()
        val angleStart = normalized.lastIndexOf('<')
        val angleEnd = normalized.lastIndexOf('>')
        val raw = when {
            angleStart > 0 && angleEnd > angleStart -> normalized.substring(0, angleStart).trim()
            angleStart < 0 && angleEnd < 0 -> normalized.substringBeforeLast(" (", normalized).takeIf { it != normalized }?.trim().orEmpty()
            else -> ""
        }.trim().trim('"', '\'')
        if (raw.isBlank()) return ""
        val decoded = decodeEncodedWords(raw).replace(Regex("\\s+"), " ").trim().trim('"', '\'')
        return decoded.takeIf { it.isNotBlank() && !it.contains('@') }.orEmpty()
    }

    private fun decodeEncodedWords(value: String): String {
        val pattern = Regex("=\\?([^?]+)\\?([bBqQ])\\?([^?]+)\\?=")
        return pattern.replace(value) { match ->
            runCatching {
                val charset = java.nio.charset.Charset.forName(match.groupValues[1])
                val payload = match.groupValues[3]
                val bytes = if (match.groupValues[2].equals("B", true)) {
                    Base64.decode(payload, Base64.DEFAULT)
                } else {
                    val output = java.io.ByteArrayOutputStream()
                    var i = 0
                    while (i < payload.length) {
                        when {
                            payload[i] == '_' -> { output.write(32); i++ }
                            payload[i] == '=' && i + 2 < payload.length -> {
                                output.write(payload.substring(i + 1, i + 3).toInt(16)); i += 3
                            }
                            else -> { output.write(payload[i].toString().toByteArray(StandardCharsets.ISO_8859_1)); i++ }
                        }
                    }
                    output.toByteArray()
                }
                String(bytes, charset)
            }.getOrDefault(match.value)
        }
    }

    private fun extractBody(payload: JSONObject?): String {
        if (payload == null) return ""

        val plainParts = mutableListOf<String>()

        fun collect(part: JSONObject) {
            if (part.optString("mimeType").equals("text/plain", true)) {
                val encoded = part.optJSONObject("body")?.optString("data").orEmpty()
                if (encoded.isNotBlank()) {
                    val decoded = decode(encoded)
                    if (decoded.isNotBlank()) plainParts.add(decoded)
                }
            }

            val parts = part.optJSONArray("parts") ?: return
            for (i in 0 until parts.length()) {
                val child = parts.optJSONObject(i) ?: continue
                collect(child)
            }
        }

        collect(payload)

        return plainParts.firstOrNull {
            it.contains("-----BEGIN MC DATA-----")
        } ?: plainParts.firstOrNull().orEmpty()
    }

    private fun decode(data: String): String = try {
        String(Base64.decode(data, Base64.URL_SAFE or Base64.NO_WRAP), StandardCharsets.UTF_8)
    } catch (_: Exception) { "" }

    fun moveOutOfSpam(token: String, id: String) {
        val body = JSONObject().put("removeLabelIds", org.json.JSONArray().put("SPAM")).put("addLabelIds", org.json.JSONArray().put("INBOX")).toString()
        request("${GmailConfig.GMAIL_API}/messages/$id/modify", token, "POST", body)
    }
}
