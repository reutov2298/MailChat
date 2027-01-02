package ru.mailchat.app

import android.content.ClipData
import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.clip
import coil.compose.AsyncImage
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.round
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import ru.mailchat.ut.api.AdapterAcknowledgementLevel
import ru.mailchat.ut.api.AdapterEndpoint
import ru.mailchat.ut.api.TransferId
import ru.mailchat.ut.api.UtFrame
import ru.mailchat.ut.adapters.UtFrameWireCodec
import ru.mailchat.ut.adapters.gmail.GmailAdapter
import ru.mailchat.ut.adapters.gmail.GmailAdapterException
import kotlinx.coroutines.flow.collect
import ru.mailchat.ut.api.DeliveryPolicy
import ru.mailchat.ut.api.OutboundTransfer
import ru.mailchat.ut.api.TransferEvent
import ru.mailchat.ut.api.TransferPriority
import ru.mailchat.ut.api.TransferState
import ru.mailchat.ut.adapters.p2p.IpP2pAdapter
import ru.mailchat.ut.adapters.audio.AudioAdapterSettings
import ru.mailchat.ut.adapters.audio.DmtOfdmAudioAdapter
import ru.mailchat.ut.adapters.audio.AudioAdapterSettingsStore
import ru.mailchat.ut.adapters.audio.AcousticKeepaliveMessage
import ru.mailchat.ut.adapters.audio.AcousticKeepaliveCodec
import ru.mailchat.ut.adapters.audio.AcousticRendezvousPolicy
import ru.mailchat.ut.adapters.audio.AcousticPeerTrustPolicy
import ru.mailchat.ut.adapters.audio.AcousticSpectrumScale
import ru.mailchat.ut.core.UtRuntime
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.security.Security
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.Base64
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.roundToInt

private val Navy = Color(0xFF17283B)
private val Blue = Color(0xFF3390EC)

private fun profileInitials(name: String): String {
    val normalized = name.substringBefore('@').replace(Regex("[._-]+"), " ").trim()
    val parts = normalized.split(Regex("\\s+")).filter { it.isNotBlank() }
    return when {
        parts.size >= 2 -> (parts.first().first().toString() + parts.last().first().toString()).uppercase(Locale.getDefault())
        parts.isNotEmpty() -> parts.first().take(2).uppercase(Locale.getDefault())
        else -> "?"
    }
}

@Composable
private fun HeaderAvatar(
    photoUrl: String?,
    displayName: String,
    size: androidx.compose.ui.unit.Dp = 40.dp,
    endPadding: androidx.compose.ui.unit.Dp = 12.dp
) {
    val avatarHost = remember(photoUrl) {
        if (photoUrl.isNullOrBlank()) "none"
        else runCatching { java.net.URI(photoUrl).host }.getOrNull() ?: "unknown"
    }
    Box(
        Modifier.padding(end = endPadding).size(size).clip(CircleShape).background(Blue),
        contentAlignment = Alignment.Center
    ) {
        // Initials remain visible as the background while Coil loads, and if loading fails.
        Text(
            profileInitials(displayName),
            color = Color.White,
            fontSize = if (size >= 48.dp) 20.sp else 15.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (!photoUrl.isNullOrBlank()) {
            AsyncImage(
                model = photoUrl,
                contentDescription = "Аватар профиля",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                onLoading = {
                    android.util.Log.i("MCAvatar", "Image load started: host=$avatarHost")
                },
                onSuccess = { state ->
                    android.util.Log.i(
                        "MCAvatar",
                        "Image load succeeded: host=$avatarHost, size=${state.result.drawable.intrinsicWidth}x${state.result.drawable.intrinsicHeight}"
                    )
                },
                onError = { state ->
                    android.util.Log.w(
                        "MCAvatar",
                        "Image load failed: host=$avatarHost, error=${state.result.throwable.javaClass.simpleName}"
                    )
                }
            )
        }
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var profileManager: ProfileManager
    private lateinit var profileContext: ProfileContext
    private lateinit var auth: McAuth
    private lateinit var repo: McRepository
    private lateinit var logger: McLogger
    private lateinit var identity: McIdentity
    private lateinit var diagnostics: McDiagnostics
    private lateinit var networkDiagnostics: McNetworkDiagnostics
    private lateinit var p2pDiagnostics: McP2PDiagnostics
    private lateinit var updateManager: McUpdateManager
    private var p2pStatus by mutableStateOf("Тест P2P не запущен")
    private var p2pResults by mutableStateOf("")
    private var p2pRemoteReport by mutableStateOf("")
    private var p2pPeerEmail by mutableStateOf("")
    private var p2pUiStage by mutableStateOf("idle")
    private var p2pUiSessionId by mutableStateOf("")
    private var p2pUiPeer by mutableStateOf("")
    private var p2pUiRole by mutableStateOf("")
    private var p2pUiStatus by mutableStateOf("")
    private var p2pUiStartedAt by mutableLongStateOf(0L)
    private var p2pUiTransport by mutableStateOf("")
    private var p2pUiRttMs by mutableStateOf<Long?>(null)
    private var p2pUiPacketsSent by mutableIntStateOf(0)
    private var p2pUiPacketsReceived by mutableIntStateOf(0)
    private var p2pUiLostPackets by mutableIntStateOf(0)
    private var p2pUiBytesSent by mutableLongStateOf(0L)
    private var p2pUiBytesReceived by mutableLongStateOf(0L)
    private var p2pUiSendBytesPerSecond by mutableLongStateOf(0L)
    private var p2pUiReceiveBytesPerSecond by mutableLongStateOf(0L)
    private var p2pUiEvents by mutableStateOf<List<String>>(emptyList())
    private var p2pUiEventSessionId by mutableStateOf("")
    private data class ActiveP2PTest(val sessionId: String, val peerEmail: String, val startedAt: Long)
    private data class P2PPeerPath(
        val sessionId: String,
        val peerEmail: String,
        val endpoint: InetSocketAddress,
        val transport: String,
        val backupEndpoints: List<InetSocketAddress> = emptyList()
    )
    private var p2pPeerPath: P2PPeerPath? = null
    private var p2pLocalCandidates: McP2PDiagnostics.Candidates? = null
    private var p2pRemoteCandidates: McP2PDiagnostics.Candidates? = null
    private val pendingP2PInBandResponses = ConcurrentHashMap<String, String>()
    private val pendingP2PInBandControls = ConcurrentHashMap<String, String>()
    private val pendingStatusReceiptTransfers = ConcurrentHashMap<String, List<McStatusReceipt>>()
    private val pendingP2PStatusReceiptKeys = ConcurrentHashMap.newKeySet<String>()
    private val pendingP2PStatusReceiptTransferIds = ConcurrentHashMap.newKeySet<String>()
    private val p2pReverseProbeSessions = ConcurrentHashMap.newKeySet<String>()
    private val p2pCandidateSignalNonces = ConcurrentHashMap.newKeySet<String>()
    private val p2pFallbackSessionGate = McP2PFallbackSessionGate()
    private var p2pLastUserMessageAtMs = 0L
    private var p2pLastProbeAtMs = 0L
    private var p2pIdleMonitorJob: Job? = null
    private val pendingP2PHandshakes = ConcurrentHashMap<String, McP2PHandshake.InitiatorState>()
    private data class CachedP2PHandshakeResponse(val nonce: String, val messageId: String, val payload: ByteArray)
    private val completedP2PHandshakeResponses = ConcurrentHashMap<String, CachedP2PHandshakeResponse>()
    private val p2pHandshakeLocks = ConcurrentHashMap<String, Mutex>()
    private val p2pIncomingMessageLock = Any()
    // Serializes first-message P2P setup so concurrent sends cannot create competing sessions.
    private val p2pPreparationMutex = Mutex()
    private data class PendingPeerTrust(val peerEmail: String, val publicKey: String, val previousPublicKey: String?)
    private var activeP2PTest: ActiveP2PTest? = null
    private var pendingPeerTrust by mutableStateOf<PendingPeerTrust?>(null)
    private var pendingAcousticTrustResetPeer by mutableStateOf("")
    private var updateNotice by mutableStateOf<McUpdateResult?>(null)
    private var updateStatus by mutableStateOf("")
    private var updateCheckInProgress by mutableStateOf(false)
    private var updateDownloadProgress by mutableFloatStateOf(0f)
    private var updateDownloadHasTotal by mutableStateOf(false)
    private var updateDownloadStarted by mutableStateOf(false)
    private var updateDownloadReady by mutableStateOf(false)
    private var audioPermissionGranted by mutableStateOf(false)
    private var acousticUiSessionId by mutableStateOf("")
    private var acousticUiPeerEmail by mutableStateOf("")
    private var acousticUiPeerNodeId by mutableStateOf("")
    private var acousticUiStage by mutableStateOf("idle")
    private var acousticLocalModemState by mutableStateOf("DISCONNECTED")
    private var acousticPeerModemState by mutableStateOf("Нет данных от собеседника")
    private var acousticUiStatus by mutableStateOf("")
    private var acousticUiStartedAt by mutableLongStateOf(0L)
    private var acousticUiProfile by mutableStateOf("")
    private var acousticUiEvents by mutableStateOf<List<String>>(emptyList())
    private var acousticReceiverRunning by mutableStateOf(false)
    private var acousticReceiverStatus by mutableStateOf("Акустический приёмник запускается…")
    private var acousticReceiverStartedAt by mutableLongStateOf(0L)
    private var acousticReceiverEvents by mutableStateOf<List<String>>(emptyList())
    private var acousticMonitorVisible by mutableStateOf(false)
    private var acousticSignalWaveform by mutableStateOf<List<Float>>(emptyList())
    private var acousticSpectrumHistory by mutableStateOf<List<List<Float>>>(emptyList())
    private var acousticSignalLevelDb by mutableFloatStateOf(-90f)
    private var acousticMonitorSnapshotReceivedCount = 0L
    private var acousticGraphMode by mutableStateOf("waveform")
    private data class AcousticMonitorGraphUiState(
        val mode: String,
        val onModeChange: (String) -> Unit
    )
    private var acousticDiscoveryObserverToken by mutableStateOf("")
    private var acousticDiscoveryMonitorJob: Job? = null
    private var token: String? = null
    private var accountEmail: String = ""
    private var errorText by mutableStateOf("")
    private var authChanged by mutableIntStateOf(0)
    private var authResolving by mutableStateOf(false)
    private var chats by mutableStateOf<List<McChat>>(emptyList())
    private var syncInProgress by mutableStateOf(false)
    private var appForeground = true
    private var autoSyncJob: Job? = null
    private var utInboxJob: Job? = null
    private var utEventsJob: Job? = null
    private var utDiagnosticsJob: Job? = null
    private var utSignalJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        Security.setProperty("crypto.policy", "unlimited")
        profileManager = ProfileManager(
            SharedPreferencesProfileStore(applicationContext),
            beforeDelete = { profile ->
                McSyncScheduler.cancelProfile(applicationContext, profile)
                (application as? McApplication)?.removeUtRuntime(profile)
                McP2PRuntime.removeProfile(profile)
            },
            afterDelete = { profile ->
                val failures = McProfileDataEraser.erase(applicationContext, profile)
                if (failures.isEmpty()) {
                    McLogger(applicationContext).info("MC_PROFILE_STORAGE_ERASED profileId=${profile.profileId.value}")
                } else {
                    McLogger(applicationContext).warn(
                        "MC_PROFILE_STORAGE_ERASE_INCOMPLETE profileId=${profile.profileId.value} failures=${failures.joinToString(",")}"
                    )
                }
                failures
            }
        )
        // A notification target is authoritative only for an explicit profile-notification launch.
        // Never let an old EXTRA_PROFILE_ID survive Activity.recreate() and override manual selection.
        val launchIntent = intent
        setIntent(Intent(this, MainActivity::class.java))
        val notificationProfileId = McProfileLaunchIntentPolicy.notificationProfileId(
            launchIntent.action,
            launchIntent.getStringExtra(McProfileNotifications.EXTRA_PROFILE_ID),
            McProfileNotifications.OPEN_FROM_NOTIFICATION_ACTION
        )
        val notificationProfile = notificationProfileId
            ?.let { runCatching { ProfileId.parse(it) }.getOrNull() }
            ?.let(profileManager::profileById)
        profileContext = notificationProfile?.let { profileManager.activate(it.profileId) }
            ?: profileManager.ensureActiveProfile()
        logger = McLogger(this)
        val persistedProfileId = profileManager.activeProfile()?.profileId
        logger.info("MC_PROFILE_SESSION_START profileId=${profileContext.profileId.value} legacyOwner=${profileContext.usesLegacyIdentityStorage}")
        logger.info("MC_PROFILE_ACTIVE_PROFILE_VERIFY persistedProfileId=${persistedProfileId?.value} sessionProfileId=${profileContext.profileId.value} match=${persistedProfileId == profileContext.profileId} launchAction=${launchIntent.action ?: "none"} notificationTargetApplied=${notificationProfileId != null}")
        if (notificationProfileId != null && notificationProfileId != profileContext.profileId.value) {
            logger.warn("MC_PROFILE_NOTIFICATION_TARGET_MISSING requestedProfileId=$notificationProfileId activeProfileId=${profileContext.profileId.value}")
        }
        auth = McAuth(this, profileContext)
        repo = McRepository(this, profileContext)
        identity = McIdentity(this, profileContext)
        logger.info(
            "MC_CRYPTO_IDENTITY profileId=${profileContext.profileId.value} " +
                "localNodeId=${McUtNodeIdentity.local(applicationContext, profileContext)} " +
                "ed25519Fingerprint=${McPeerTrustPolicy.fingerprint(identity.publicKey())}"
        )
        diagnostics = McDiagnostics(this)
        networkDiagnostics = McNetworkDiagnostics(this)
        p2pDiagnostics = McP2PRuntime.diagnostics(profileContext) { traceLine ->
            logger.info(traceLine)
            val trace = runCatching {
                JSONObject(traceLine.removePrefix("P2P_TRACE ").trim())
            }.getOrNull()
            if (trace != null) {
                val session = trace.optString("sessionId")
                val timestamp = trace.optString("timestamp").substringAfter('T').take(12)
                val event = trace.optString("event")
                val role = trace.optString("role")
                val transport = trace.optString("transport").takeUnless { it == "null" || it.isBlank() }
                val result = trace.optString("result").takeUnless { it == "null" || it.isBlank() }
                val endpoint = trace.optString("remoteEndpoint").takeUnless { it == "null" || it.isBlank() }
                val duration = trace.optLong("durationMs", -1L)
                val reason = trace.optString("errorReason").takeUnless { it == "null" || it.isBlank() }
                val candidates = trace.optJSONObject("candidates")?.let { " candidates=$it" }.orEmpty()
                val details = buildString {
                    append(event)
                    if (role.isNotBlank()) append(" role=").append(role)
                    if (transport != null) append(" transport=").append(transport)
                    if (result != null) append(" result=").append(result)
                    if (duration >= 0L) append(" ").append(duration).append("ms")
                    if (endpoint != null) append(" peer=").append(endpoint)
                    if (reason != null) append(" reason=").append(reason)
                    append(candidates)
                }.take(420)
                runOnUiThread {
                    if (session.isNotBlank() && p2pUiEventSessionId != session) {
                        p2pUiEventSessionId = session
                        p2pUiEvents = emptyList()
                    }
                    p2pUiEvents = (p2pUiEvents + (timestamp + "  " + details)).takeLast(120)
                }
            }
        }
        networkDiagnostics.setNetworkLostListener { lostNetwork, networkType ->
            val invalidated = p2pDiagnostics.invalidateNetwork(
                lostNetwork, networkType = networkType, installationId = diagnostics.installationId
            )
            if (invalidated) runOnUiThread {
                val sessionId = p2pUiSessionId
                p2pIdleMonitorJob?.cancel()
                if (sessionId.isNotBlank()) McP2PRuntime.cancelMonitor(profileContext, sessionId)
                pendingP2PHandshakes.remove(sessionId)
                completedP2PHandshakeResponses.remove(sessionId)
                p2pCandidateSignalNonces.clear()
                p2pPeerPath = null
                activeP2PTest = null
                p2pLocalCandidates = null
                p2pRemoteCandidates = null
                p2pUiStage = "disconnected"
                p2pUiStatus = "Сеть, через которую работал P2P, потеряна. Старый listener закрыт; при следующей попытке будет создан новый."
                persistP2PUiState()
                logger.warn("P2P_NETWORK_LOST_UI_RESET session=" + sessionId + " networkType=" + networkType + " networkHandle=" + lostNetwork.networkHandle)
            }
        }
        updateManager = McUpdateManager(this)
        updateManager.pendingUpdate()?.let {
            updateDownloadReady = true
            updateDownloadProgress = 1f
            updateDownloadHasTotal = true
        }
        updateManager.recordInstallOutcomeOnAppStart()
        if (launchIntent.action == McUpdateManager.ACTION_OPEN_UPDATE) {
            logger.info("MC_UPDATE_NOTIFICATION_OPENED pendingBuild=" + (updateManager.pendingUpdate()?.latestVersionCode ?: 0))
            updateNotice = updateManager.pendingUpdate()
        }
        logger.onErrorLogged = { McDiagnosticsScheduler.scheduleImmediate(applicationContext) }
        McCrashHandler.install(logger, diagnostics)
        val previousAppVersion = diagnostics.recordAppStart(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        if (diagnostics.consumeCrashMarker()) logger.error("Обнаружено аварийное завершение предыдущего сеанса")
        if (previousAppVersion != null) {
            logger.warn("Обновление приложения: $previousAppVersion -> ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})")
        }
        McSyncScheduler.schedule(this, repo.closedIntervalSeconds(), profileContext)
        updateManager.schedulePeriodic()
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4102)
        }
        repo.finalizeExpiredChatDeletions()
        chats = repo.chats()
        logger.add("Приложение запущено. Восстановлено чатов: ${chats.size}")
        McDiagnosticsScheduler.scheduleImmediate(this, 60)
        if (!handleAuthIntent(launchIntent) && auth.isConnected()) refreshToken()
        setContent {
            // All remember/saveable UI state is owned by the captured profile session.
            key(profileContext.profileId.value) { McApp() }
        }
        startUtIntegration()
        if (updateManager.automaticEnabled()) checkForMcUpdate(source = "startup")
        restartAutoSyncLoop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Keep only a clean launch intent. Incoming notification extras are one-shot data.
        setIntent(Intent(this, MainActivity::class.java))
        logger.info("MC_PROFILE_INTENT_RECEIVED action=${intent.action ?: "none"} profileExtraPresent=${intent.hasExtra(McProfileNotifications.EXTRA_PROFILE_ID)}")
        if (intent.action == McProfileNotifications.OPEN_FROM_NOTIFICATION_ACTION) {
            val requestedId = intent.getStringExtra(McProfileNotifications.EXTRA_PROFILE_ID)
                ?.let { runCatching { ProfileId.parse(it) }.getOrNull() }
            if (requestedId != null && requestedId != profileContext.profileId) {
                if (profileManager.profileById(requestedId) != null) {
                    activateProfileAndRecreate(requestedId)
                    return
                }
                logger.warn("MC_PROFILE_NOTIFICATION_TARGET_MISSING requestedProfileId=${requestedId.value}")
                return
            }
            if (requestedId == profileContext.profileId) syncNow(source = "после нажатия уведомления")
        }
        if (intent.action == McUpdateManager.ACTION_OPEN_UPDATE) {
            logger.info("MC_UPDATE_NOTIFICATION_OPENED pendingBuild=" + (updateManager.pendingUpdate()?.latestVersionCode ?: 0))
            updateNotice = updateManager.pendingUpdate()
            if (updateNotice == null) checkForMcUpdate(source = "notification_fallback")
        }
        handleAuthIntent(intent)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 4102) {
            val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            logger.info("NOTIFICATION_PERMISSION_RESULT granted=$granted")
        }
    }

    private suspend fun freshAccessToken(forceRefresh: Boolean = false): String =
        suspendCancellableCoroutine { continuation ->
            auth.accessToken(forceRefresh) { access, error ->
                if (continuation.isActive) {
                    if (access != null) {
                        token = access
                        continuation.resume(access)
                    } else {
                        continuation.resumeWithException(IllegalStateException(error ?: "Не удалось обновить токен Google"))
                    }
                }
            }
        }

    // Refresh once on HTTP 401. Transient failures must not clear the persisted OAuth session.
    private suspend fun activeGmailAdapter(): GmailAdapter {
        if (!McUtFeatureFlags.isRuntimeEnabled(applicationContext)) {
            throw IllegalStateException("UT выключен: операции Gmail недоступны, поскольку все транспорты работают через UT")
        }
        val app = application as? McApplication
            ?: throw IllegalStateException("UT Runtime недоступен")
        val runtime = app.ensureUtRuntimeStarted(profileContext)
            ?: throw IllegalStateException("Не удалось запустить UT Runtime")
        val adapter = runtime.adapter(GmailAdapter.ADAPTER_ID) as? GmailAdapter
            ?: throw IllegalStateException("Gmail UT adapter не зарегистрирован")
        adapter.configureDiagnostics(
            onRequestStarted = { if (::repo.isInitialized && repo.diagnosticClickEnabled()) playDiagnosticClick() },
            onServerRequest = { logger.server("Запрос Gmail API: $it") },
            onDiagnostic = { logger.debug(it) }
        )
        return adapter
    }

    private fun checkForMcUpdate(source: String = "manual") {
        if (!::updateManager.isInitialized || updateCheckInProgress) return
        if (!diagnostics.isConnected()) {
            updateStatus = "Для обновлений подключите GitHub в настройках. Токену нужны права Contents: Read к приватному MailChat."
            return
        }
        lifecycleScope.launch {
            updateCheckInProgress = true
            updateDownloadProgress = 0f
            updateDownloadHasTotal = false
            updateDownloadStarted = false
            updateStatus = "Проверяем обновления MC..."
            logger.info("MC_UPDATE_UI_CHECK_REQUEST source=" + source)
            try {
                val result = updateManager.checkAndDownload(source = source) { downloadedBytes, totalBytes ->
                    withContext(Dispatchers.Main.immediate) {
                        updateDownloadStarted = true
                        updateDownloadHasTotal = totalBytes > 0L
                        updateDownloadProgress = if (totalBytes > 0L) {
                            (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                        } else 0f
                    }
                }
                if (result != null) {
                    updateDownloadProgress = 1f
                    updateDownloadHasTotal = true
                    updateDownloadReady = true
                    updateNotice = result
                    updateStatus = "Загружено обновление ${result.latestVersionName} (build ${result.latestVersionCode})"
                    logger.info("MC_UPDATE_READY version=${result.latestVersionName} build=${result.latestVersionCode} history=${result.history.size}")
                } else {
                    updateDownloadReady = updateManager.pendingUpdate() != null
                    if (!updateDownloadReady) {
                        updateDownloadProgress = 0f
                        updateDownloadHasTotal = false
                        updateDownloadStarted = false
                    }
                    updateStatus = "Обновлений нет. Установлена последняя доступная версия MC."
                    logger.info("MC_UPDATE_CHECK_COMPLETE no_update=true")
                }
            } catch (e: Exception) {
                updateDownloadReady = false
                updateDownloadProgress = 0f
                updateDownloadHasTotal = false
                updateDownloadStarted = false
                updateStatus = e.message ?: "Не удалось проверить обновления"
                logger.error("MC_UPDATE_CHECK_FAILED: ${updateStatus.take(240)}")
            } finally {
                updateCheckInProgress = false
            }
        }
    }

    private fun handleAuthIntent(intent: Intent): Boolean {
        val callbackProfile = intent.getStringExtra(McAuth.EXTRA_PROFILE_ID)
        val targetContext = when {
            callbackProfile == null -> profileContext
            callbackProfile == "legacy" -> profileManager.legacyOwner()
            else -> runCatching {
                profileManager.profileById(ProfileId.parse(callbackProfile))
            }.getOrNull()
        }
        if (targetContext == null) {
            authResolving = false
            logger.warn("MC_OAUTH_CALLBACK_REJECTED reason=PROFILE_NOT_FOUND profileId=${callbackProfile ?: "missing"}")
            return true
        }
        val isActiveProfile = targetContext.profileId == profileContext.profileId
        val targetAuth = if (isActiveProfile) auth else McAuth(this, targetContext)
        if (isActiveProfile) authResolving = true
        val handled = targetAuth.handle(intent) { access, error ->
            if (access != null) {
                if (isActiveProfile) {
                    token = access
                    logger.add("Авторизация Google выполнена")
                    authChanged++
                    loadProfileAndSetBaseline()
                } else {
                    logger.info("MC_OAUTH_PROFILE_CONNECTED profileId=${targetContext.profileId.value}")
                    targetAuth.close()
                    lifecycleScope.launch {
                        runCatching { loadProfileGmailMetadata(targetContext) }
                            .onFailure {
                                logger.warn("GMAIL_PROFILE_METADATA_REFRESH_FAILED profileId=${targetContext.profileId.value} reason=${it.javaClass.simpleName}")
                            }
                        authChanged++
                    }
                }
            } else if (error != null) {
                if (isActiveProfile) {
                    errorText = error
                    authResolving = false
                }
                logger.error("Ошибка OAuth для профиля ${targetContext.profileId.value}: ${error.take(200)}")
                authChanged++
                if (!isActiveProfile) targetAuth.close()
            }
        }
        if (!handled) {
            if (isActiveProfile) authResolving = false
            if (!isActiveProfile) targetAuth.close()
        }
        return handled
    }

    private fun refreshToken() {
        authResolving = true
        auth.accessToken { access, error ->
            if (access != null) {
                token = access
                logger.add("Токен Google обновлён")
                authChanged++
                loadProfileAndSetBaseline()
            } else {
                // Keep the saved OAuth session and last known account on transient refresh failures.
                authResolving = false
                errorText = error.orEmpty()
                logger.error("Не удалось обновить токен Google (сессия сохранена): ${errorText.take(200)}")
                authChanged++
            }
        }
    }

    private fun loadProfileAndSetBaseline() {
        if (token == null) return
        if (!UtAdapterSelectionStore(applicationContext, profileContext).load().gmailEnabled) {
            accountEmail = repo.myEmail()
            authResolving = false
            logger.info("GMAIL_PROFILE_SKIPPED reason=ADAPTER_DISABLED")
            authChanged++
            return
        }
        lifecycleScope.launch {
            try {
                logger.add("Запрос профиля Gmail")
                val gmailAdapter = activeGmailAdapter()
                val profile = gmailAdapter.profile()
                val ownProfile = try {
                    gmailAdapter.ownProfile()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.error("Не удалось получить профиль Google: ${e.javaClass.simpleName}")
                    null
                }
                if (ownProfile != null) {
                    repo.setOwnProfile(ownProfile.name, ownProfile.photoUrl)
                    logger.add("Профиль Google сохранён локально")
                }
                accountEmail = profile.email
                repo.setEmail(profile.email)
                val labelId = gmailAdapter.ensureMcLabel()
                repo.setMcLabelId(labelId)
                authResolving = false
                if (repo.baseline() == 0L) {
                    repo.setBaseline(System.currentTimeMillis() / 1000)
                    repo.setHistoryId(profile.historyId)
                    logger.add("Первичная точка синхронизации сохранена; старые письма не импортируются")
                }
                logger.add("Gmail подключён: ${profile.email}")
                authChanged++
                syncNow(source = "после авторизации")
            } catch (e: CancellationException) {
                logger.info("Подключение Gmail отменено штатно")
                throw e
            } catch (e: Exception) {
                errorText = e.message ?: "Ошибка Gmail API"
                logger.error("Ошибка подключения Gmail: ${e.javaClass.simpleName}: ${errorText.take(200)}; OAuth-сессия сохранена")
                authResolving = false
                authChanged++
            }
        }
    }

    private suspend fun loadProfileGmailMetadata(targetContext: ProfileContext) {
        if (!McUtFeatureFlags.isRuntimeEnabled(applicationContext)) return
        if (!UtAdapterSelectionStore(applicationContext, targetContext).load().gmailEnabled) return
        val app = application as? McApplication ?: return
        val runtime = app.ensureUtRuntimeStarted(targetContext) ?: return
        val adapter = runtime.adapter(GmailAdapter.ADAPTER_ID) as? GmailAdapter ?: return
        val profile = adapter.profile()
        val targetRepo = McRepository(this, targetContext)
        targetRepo.setEmail(profile.email)
        targetRepo.setMcLabelId(adapter.ensureMcLabel())
        runCatching { adapter.ownProfile() }.getOrNull()?.let {
            targetRepo.setOwnProfile(it.name, it.photoUrl)
        }
        if (targetRepo.baseline() == 0L) {
            targetRepo.setBaseline(System.currentTimeMillis() / 1000L)
            targetRepo.setHistoryId(profile.historyId)
        }
        McSyncScheduler.schedule(this, targetRepo.closedIntervalSeconds(), targetContext)
        logger.info("GMAIL_PROFILE_METADATA_LOADED profileId=${targetContext.profileId.value}")
    }

    private fun messageTypeForPresentation(message: McMessage): Boolean =
        !message.deleted && message.text.isNotBlank()

    private fun isAcousticSessionActiveFor(peerEmail: String): Boolean =
        acousticUiStage == "completed" &&
            acousticUiSessionId.isNotBlank() &&
            acousticUiPeerEmail.equals(peerEmail.trim(), true)

    private suspend fun submitMessageViaUt(
        to: String,
        message: McMessage,
        p2pSessionActive: Boolean,
        p2pSignal: String?
    ): Boolean {
        // Every message uses a registered UT adapter. Gmail and P2P are not
        // invoked directly from the MC application layer.
        val encryptionEnabled = identity.isEncryptionEnabled()
        if (!McUtFeatureFlags.isRuntimeEnabled(applicationContext)) {
            throw IllegalStateException("UT выключен. Прямая отправка через Gmail/P2P запрещена.")
        }
        val peerEmail = to.trim().lowercase(Locale.ROOT)
        val acousticSessionActive = isAcousticSessionActiveFor(peerEmail)
        val pinnedPublicKey = identity.trustedPeerPublicKey(peerEmail)
        val candidatePublicKey = identity.peerKeyCandidate(peerEmail)
        if (acousticSessionActive && pinnedPublicKey == null && candidatePublicKey == null) {
            throw SecurityException("Для акустического чата требуется проверенный ключ собеседника.")
        }
        if (p2pSessionActive && pinnedPublicKey == null) {
            throw SecurityException("Для P2P UT требуется подтверждённая идентичность собеседника.")
        }
        if (encryptionEnabled && pinnedPublicKey == null) {
            throw SecurityException("Для E2E требуется подтверждённая идентичность собеседника.")
        }
        val recipientEncryptionPublicKey = if (encryptionEnabled) {
            identity.trustedPeerEncryptionPublicKey(peerEmail)
                ?: throw SecurityException("Нет подтверждённого X25519-ключа собеседника. Сначала обменяйтесь ключами MC при выключенном E2E.")
        } else null
        val app = application as? McApplication
            ?: throw IllegalStateException("UT Runtime недоступен")
        val runtime = app.ensureUtRuntimeStarted(profileContext)
            ?: throw IllegalStateException("Не удалось запустить UT Runtime")
        val recipientNodeId = pinnedPublicKey?.let(McUtNodeIdentity::fromPublicKey)
            ?: candidatePublicKey?.let(McUtNodeIdentity::fromPublicKey)
            ?: McUtNodeIdentity.forGmailAddress(peerEmail)
        val adapterSelection = UtAdapterSelectionStore(applicationContext, profileContext).load()
        val audioEnabled = AudioAdapterSettingsStore(applicationContext, profileContext).load().enabled
        val p2pDataChannelReady = p2pSessionActive &&
            p2pDiagnostics.hasDirectDataChannel(p2pUiSessionId)
        val adapterId = when {
            acousticSessionActive && audioEnabled -> DmtOfdmAudioAdapter.ADAPTER_ID
            acousticSessionActive -> throw IllegalStateException("Акустическая сессия активна, но аудиоадаптер выключен. Включите его и подключитесь заново.")
            p2pDataChannelReady && adapterSelection.p2pEnabled -> IpP2pAdapter.ADAPTER_ID
            adapterSelection.gmailEnabled -> GmailAdapter.ADAPTER_ID
            audioEnabled -> DmtOfdmAudioAdapter.ADAPTER_ID
            p2pDataChannelReady -> throw IllegalStateException("Адаптер P2P отключён в настройках UT, а другие адаптеры недоступны.")
            adapterSelection.p2pEnabled -> throw IllegalStateException("P2P ещё не установлен, а Gmail и Audio отключены.")
            else -> throw IllegalStateException("Нет включённых транспортных адаптеров UT.")
        }
        val endpointDirectory = ru.mailchat.ut.work.EncryptedUtEndpointDirectory(applicationContext, profileContext)
        if (adapterSelection.gmailEnabled) {
            endpointDirectory.put(
                recipientNodeId,
                AdapterEndpoint(GmailAdapter.ADAPTER_ID, recipientNodeId, peerEmail)
            )
        }
        val sender = (accountEmail.ifBlank { repo.myEmail() }).trim().lowercase(Locale.ROOT)
        require(sender.isNotBlank()) { "Не определён аккаунт MC отправителя" }
        val queuedStatusReceipts = if (adapterId == IpP2pAdapter.ADAPTER_ID ||
            adapterId == GmailAdapter.ADAPTER_ID
        ) repo.pendingStatusReceipts(peerEmail).take(128) else emptyList()
        val payload = McUtApplicationCodec.encode(
            message = message,
            sender = sender,
            recipient = peerEmail,
            senderPublicKey = identity.publicKey(),
            senderId = "android-${Build.MODEL}",
            senderName = repo.ownProfileName(),
            senderAvatarUrl = repo.ownProfileAvatar(),
            senderEncryptionPublicKey = identity.encryptionPublicKey(),
            encryptContent = encryptionEnabled,
            recipientEncryptionPublicKey = recipientEncryptionPublicKey,
            p2pSignal = p2pSignal,
            statusReceipts = queuedStatusReceipts
        ) { bytes -> McCrypto.sign(identity.keyPair(), bytes) }
        val transferId = McUtApplicationCodec.transferIdFor(message)
        if (queuedStatusReceipts.isNotEmpty()) {
            // The same signed status bundle rides inside this user message on whichever
            // transport wins. It is never dispatched as a separate Gmail email.
            pendingStatusReceiptTransfers[transferId.value] = queuedStatusReceipts
        }
        // Persist the UT ownership marker before dispatch: a fast transport completion may arrive
        // while submit() is still running, and must never be overwritten by a late SENDING save.
        val current = repo.chats()
        val updated = current.map { chat ->
            if (!chat.email.equals(peerEmail, true)) chat else chat.copy(
                messages = chat.messages.map { item ->
                    if (item.protocolMessageId == message.protocolMessageId && item.version == message.version)
                        item.copy(state = DeliveryState.SENDING, transport = "ut", statusUpdatedAtMs = 0L)
                    else item
                }
            )
        }
        repo.save(updated)
        chats = repo.chats()
        val submittedTransferId = runtime.submit(
            OutboundTransfer(
                transferId = transferId,
                recipientNodeId = recipientNodeId,
                payload = payload,
                priority = TransferPriority.NORMAL,
                policy = if (p2pDataChannelReady && adapterSelection.p2pEnabled && adapterSelection.gmailEnabled)
                    DeliveryPolicy.FAILOVER else DeliveryPolicy.SINGLE,
                preferredAdapterId = if (p2pDataChannelReady && adapterSelection.p2pEnabled && adapterSelection.gmailEnabled)
                    null else adapterId,
                presentationText = if (!encryptionEnabled && messageTypeForPresentation(message)) message.text else null
            )
        )
        if (!p2pSignal.isNullOrBlank()) {
            val peerKey = peerEmail.trim().lowercase(Locale.ROOT)
            val signalJson = JSONObject(p2pSignal)
            val queuedResponseAt = signalJson.optLong("queuedResponseAt", -1L)
            if (queuedResponseAt >= 0L) {
                val currentResponse = pendingP2PInBandResponses[peerKey]
                if (!currentResponse.isNullOrBlank() &&
                    JSONObject(currentResponse).optLong("createdAt", -2L) == queuedResponseAt
                ) {
                    pendingP2PInBandResponses.remove(peerKey, currentResponse)
                }
            }
            val includedControls = signalJson.optJSONArray("controls")?.toString()
            if (!includedControls.isNullOrBlank()) {
                val currentControls = pendingP2PInBandControls[peerKey]
                if (currentControls == includedControls) {
                    pendingP2PInBandControls.remove(peerKey, currentControls)
                }
            }
        }
        val dispatched = runtime.transferSnapshot(submittedTransferId)
        if (p2pDataChannelReady && dispatched?.selectedAdapterId == GmailAdapter.ADAPTER_ID &&
            dispatched.state == TransferState.COMPLETED
        ) {
            val sessionId = p2pUiSessionId
            if (p2pDiagnostics.hasDirectDataChannel(sessionId)) {
                // A single transfer-level Gmail fallback is not evidence that the UDP
                // session is dead. Keep the authenticated channel for the next message.
                logger.warn("P2P_GMAIL_FALLBACK_CHANNEL_RETAINED session=$sessionId transferId=$transferId messageId=${message.protocolMessageId}")
                p2pUiStage = "connected"
                p2pUiStatus = "Сообщение доставлено через Gmail; прямой P2P-канал сохранён и будет повторно проверен при следующей отправке."
                persistP2PUiState()
            } else {
                p2pIdleMonitorJob?.cancel()
                McP2PRuntime.cancelMonitor(profileContext, sessionId)
                p2pDiagnostics.clearDirectDataChannel(sessionId)
                p2pLocalCandidates = null
                p2pRemoteCandidates = null
                pendingP2PHandshakes.remove(sessionId)
                completedP2PHandshakeResponses.remove(sessionId)
                p2pPeerPath = null
                activeP2PTest = null
                p2pUiStage = "disconnected"
                p2pUiStatus = "P2P-канал признан недоступным после повторных ошибок. Сообщение доставлено через Gmail; следующее сообщение запустит новое соединение."
                persistP2PUiState()
                logger.warn("P2P_FAILOVER_TO_GMAIL_CHANNEL_UNAVAILABLE session=$sessionId transferId=$transferId messageId=${message.protocolMessageId}")
            }
        }
        if (adapterId == GmailAdapter.ADAPTER_ID && message.version == 1L && !message.deleted) {
            val wasFastPolling = repo.startFastPolling()
            if (wasFastPolling) logger.info("FAST_POLL_RESET reason=UT_OUTGOING_TEXT messageId=${message.protocolMessageId}")
            else logger.info("FAST_POLL_STARTED reason=UT_OUTGOING_TEXT messageId=${message.protocolMessageId} durationSeconds=180")
            if (repo.recordFastPollInterval(5)) logger.info("FAST_POLL_INTERVAL_CHANGED intervalSeconds=5 source=UT_SEND")
            restartAutoSyncLoop()
            McSyncScheduler.scheduleNext(applicationContext, profileContext, replace = true)
        }
        logger.info("MC_UT_OUTBOUND_QUEUED transferId=$transferId messageId=${message.protocolMessageId} version=${message.version} adapter=$adapterId")
        return true
    }

    private suspend fun recoverUtDeliveryStates(runtime: ru.mailchat.ut.core.UtRuntime) {
        logger.info("message_status_sync_started source=UT_OUTBOX_RECOVERY")
        var recovered = 0
        var inspected = 0
        repo.chats().forEach { chat ->
            chat.messages.filter { !it.incoming && it.transport == "ut" }.forEach messageLoop@ { message ->
                inspected++
                val transferId = McUtApplicationCodec.transferIdFor(message)
                val stored = runtime.transferSnapshot(transferId)
                if (stored == null) {
                    val result = repo.applyDeliveryState(
                        chatEmail = chat.email,
                        protocolMessageId = message.protocolMessageId,
                        messageVersion = message.version,
                        nextState = DeliveryState.FAILED,
                        transport = message.transport,
                        eventTimeMs = System.currentTimeMillis(),
                        source = "UT_RECOVERY"
                    )
                    logger.warn("message_status_mapping_error messageId=${message.protocolMessageId} transferId=$transferId reason=outbox_record_missing result=$result")
                    return@messageLoop
                }
                val adapterId = stored.selectedAdapterId ?: stored.acceptedAdapterIds.firstOrNull()
                val nextState = McUtDeliveryStatePolicy.toDeliveryState(stored.state, adapterId)
                    ?: return@messageLoop
                val transport = when (adapterId) {
                    McUtDeliveryStatePolicy.P2P_ADAPTER_ID -> "p2p"
                    McUtDeliveryStatePolicy.GMAIL_ADAPTER_ID -> "gmail"
                    DmtOfdmAudioAdapter.ADAPTER_ID -> "audio"
                    else -> message.transport
                }
                val result = repo.applyDeliveryState(
                    chatEmail = chat.email,
                    protocolMessageId = message.protocolMessageId,
                    messageVersion = message.version,
                    nextState = nextState,
                    transport = transport,
                    eventTimeMs = stored.updatedAtMs,
                    source = "UT_RECOVERY"
                )
                if (result == DeliveryStateUpdateResult.APPLIED) {
                    recovered++
                    logger.info("message_status_recovered messageId=${message.protocolMessageId} transferId=$transferId state=$nextState adapter=${adapterId ?: "unknown"}")
                }
            }
        }
        runOnUiThread { chats = repo.chats() }
        logger.info("message_status_sync_completed source=UT_OUTBOX_RECOVERY inspected=$inspected recovered=$recovered")
    }

    private suspend fun handleP2PControlEvent(parsed: McProtocol.Parsed) {
        when (parsed.messageType) {
            "p2p_report_request" -> handleP2PReportRequest(parsed)
            "p2p_report_response" -> handleP2PReportResponse(parsed)
            "p2p_disconnect" -> handleP2PDisconnect(parsed)
            "p2p_handshake_offer" -> handleP2PHandshakeOffer(parsed)
            "p2p_handshake_response" -> handleP2PHandshakeResponse(parsed)
            else -> throw IllegalArgumentException("Unsupported P2P control event")
        }
    }

    private suspend fun sendPendingStatusReceiptsViaP2P(
        runtime: ru.mailchat.ut.core.UtRuntime,
        peerEmail: String,
        peerNodeId: String
    ) {
        val peer = peerEmail.trim().lowercase(Locale.ROOT)
        if (peer.isBlank() || peerNodeId.isBlank() ||
            !UtAdapterSelectionStore(applicationContext, profileContext).load().p2pEnabled ||
            !p2pUiPeer.equals(peer, true) ||
            !p2pDiagnostics.hasDirectDataChannel(p2pUiSessionId)
        ) return
        val pending = repo.pendingStatusReceipts(peer)
        if (pending.isEmpty()) return
        val own = (accountEmail.ifBlank { repo.myEmail() }).trim().lowercase(Locale.ROOT)
        pending.forEach { receipt ->
            if (!pendingP2PStatusReceiptKeys.add(receipt.stableKey())) return@forEach
            val receiptId = McUtApplicationCodec.receiptMessageIdFor(
                receipt.messageId, receipt.messageVersion, receipt.state
            )
            val receiptText = JSONObject()
                .put("messageId", receipt.messageId)
                .put("messageVersion", receipt.messageVersion)
                .put("status", receipt.state.name)
                .put("eventTimeMs", receipt.eventTimeMs)
                .toString()
            val receiptMessage = McMessage(
                id = receiptId,
                chatId = peer,
                sender = own,
                recipient = peer,
                text = receiptText,
                timestamp = receipt.eventTimeMs / 1000L,
                incoming = false,
                sequence = receipt.eventTimeMs.coerceAtLeast(1L),
                version = 2L,
                protocolMessageId = receiptId
            )
            val payload = McUtApplicationCodec.encode(
                message = receiptMessage,
                sender = own,
                recipient = peer,
                senderPublicKey = identity.publicKey(),
                senderId = "android-${Build.MODEL}",
                senderName = repo.ownProfileName(),
                senderAvatarUrl = repo.ownProfileAvatar(),
                messageTypeOverride = "receipt",
                senderEncryptionPublicKey = identity.encryptionPublicKey(),
                sign = { bytes -> McCrypto.sign(identity.keyPair(), bytes) }
            )
            // A retry gets a fresh UT transfer identity while preserving the stable
            // application receipt identity inside the signed payload.
            val receiptTransferId = ru.mailchat.ut.api.TransferId(UUID.randomUUID().toString())
            pendingStatusReceiptTransfers[receiptTransferId.value] = listOf(receipt)
            pendingP2PStatusReceiptTransferIds.add(receiptTransferId.value)
            try {
                runtime.submit(
                    OutboundTransfer(
                        transferId = receiptTransferId,
                        recipientNodeId = peerNodeId,
                        payload = payload,
                        priority = TransferPriority.HIGH,
                        policy = DeliveryPolicy.SINGLE,
                        preferredAdapterId = IpP2pAdapter.ADAPTER_ID
                    )
                )
                logger.info("MC_STATUS_RECEIPT_P2P_QUEUED transferId=$receiptTransferId messageId=${receipt.messageId} version=${receipt.messageVersion} status=${receipt.state}")
            } catch (cancelled: CancellationException) {
                pendingStatusReceiptTransfers.remove(receiptTransferId.value)
                pendingP2PStatusReceiptTransferIds.remove(receiptTransferId.value)
                pendingP2PStatusReceiptKeys.remove(receipt.stableKey())
                throw cancelled
            } catch (error: Exception) {
                pendingStatusReceiptTransfers.remove(receiptTransferId.value)
                pendingP2PStatusReceiptTransferIds.remove(receiptTransferId.value)
                pendingP2PStatusReceiptKeys.remove(receipt.stableKey())
                logger.warn("MC_STATUS_RECEIPT_P2P_SUBMIT_FAILED messageId=${receipt.messageId} status=${receipt.state} type=${error.javaClass.simpleName}")
            }
        }
    }

    private fun applyEmbeddedStatusReceipts(parsed: McProtocol.Parsed, transport: String) {
        parsed.statusReceipts.forEach { receipt ->
            val nextState = when (receipt.state) {
                McStatusReceiptState.DELIVERED -> DeliveryState.DELIVERED
                McStatusReceiptState.READ -> DeliveryState.READ
            }
            val source = if (receipt.state == McStatusReceiptState.READ) "MC_READ_RECEIPT" else "MC_RECEIPT"
            val result = repo.applyDeliveryState(
                chatEmail = parsed.sender,
                protocolMessageId = receipt.messageId,
                messageVersion = receipt.messageVersion,
                nextState = nextState,
                transport = transport,
                eventTimeMs = System.currentTimeMillis(),
                source = source
            )
            logger.info("MC_STATUS_RECEIPT_APPLIED messageId=${receipt.messageId} version=${receipt.messageVersion} status=${receipt.state} via=$transport result=$result")
        }
        if (parsed.statusReceipts.isNotEmpty()) runOnUiThread { chats = repo.chats() }
    }

    private suspend fun finalizeGmailIncomingTransfer(
        runtime: ru.mailchat.ut.core.UtRuntime,
        transfer: ru.mailchat.ut.api.IncomingTransfer
    ): Boolean {
        if (transfer.adapterId != GmailAdapter.ADAPTER_ID) return true
        val adapter = runtime.adapter(GmailAdapter.ADAPTER_ID) as? GmailAdapter ?: return false
        val finalized = adapter.markIncomingPersisted(transfer.senderNodeId, transfer.transferId)
        if (!finalized) {
            logger.error("UT_GMAIL_HISTORY_FINALIZE_FAILED transferId=${transfer.transferId} senderNodeId=${transfer.senderNodeId}")
        } else {
            logger.info("UT_GMAIL_HISTORY_FINALIZED transferId=${transfer.transferId} senderNodeId=${transfer.senderNodeId}")
        }
        return finalized
    }

    private fun appendAcousticMonitorEvent(value: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        acousticUiEvents = (acousticUiEvents + "$time  $value").takeLast(300)
    }

    private fun updateAcousticPeerModemState(state: String, source: String) {
        if (state.isBlank() || state == acousticPeerModemState) return
        acousticPeerModemState = state
        appendAcousticMonitorEvent("СОБЕСЕДНИК: $state · источник $source")
        logger.info("ACOUSTIC_MONITOR_PEER_STATE state=$state source=$source")
    }

    private fun acousticModemStateLabel(state: String): String = when (state) {
        "DISCOVERY" -> "Слушаю эфир · поиск callsign"
        "RENDEZVOUS" -> "Согласование ролей и сеанса"
        "CHANNEL_SURVEY" -> "Проверка доступности канала"
        "CHANNEL_TRAINING" -> "Двустороннее обучение DMT/OFDM"
        "IDENTIFICATION" -> "Проверка идентичности"
        "KEY_ESTABLISHMENT" -> "Согласование ключей"
        "CHANNEL_VALIDATION" -> "Проверка защищённого канала"
        "CONNECTED", "KEEPALIVE", "KEEPALIVE_ACK" -> "Акустический канал установлен"
        "RETRAINING" -> "Повторное обучение канала"
        "RECOVERY" -> "Восстановление акустического соединения"
        "DISCONNECTED" -> "Соединение отсутствует"
        else -> state.ifBlank { "Состояние неизвестно" }
    }

    private fun startAcousticDiscovery(peerEmail: String) {
        acousticDiscoveryMonitorJob?.cancel()
        acousticDiscoveryMonitorJob = null
        val expectedPeerEmail = peerEmail.trim().lowercase(Locale.ROOT)
        val observerToken = UUID.randomUUID().toString()
        acousticDiscoveryObserverToken = observerToken
        acousticPeerModemState = "Поиск акустического позывного"
        acousticUiEvents = emptyList()
        acousticMonitorVisible = true
        acousticUiPeerEmail = expectedPeerEmail
        acousticUiPeerNodeId = ""
        acousticUiSessionId = observerToken
        acousticUiStartedAt = System.currentTimeMillis()
        acousticUiStage = "scanning"
        acousticUiStatus = "Acoustic v2: поиск полного Ed25519-позывного. Адрес собеседника будет подтверждён после криптографической идентификации."
        acousticSignalWaveform = emptyList()
        acousticSpectrumHistory = emptyList()
        lifecycleScope.launch {
            try {
                val runtime = (application as? McApplication)?.ensureUtRuntimeStarted(profileContext)
                    ?: throw IllegalStateException("UT Runtime недоступен")
                val adapter = runtime.adapter(DmtOfdmAudioAdapter.ADAPTER_ID) as? DmtOfdmAudioAdapter
                    ?: throw IllegalStateException("DMT/OFDM адаптер не зарегистрирован")
                val settings = AudioAdapterSettingsStore(applicationContext, profileContext).load()
                if (!settings.enabled) throw IllegalStateException("Акустический адаптер выключен в настройках UT")
                adapter.setSignalMonitoringEnabled(true)
                if (!adapter.isReceiverRunning()) adapter.startReceiving()
                delay(300L)
                if (!adapter.isReceiverRunning()) throw IllegalStateException("Микрофон не перешёл в режим приёма")
                appendAcousticMonitorEvent("Acoustic v2: DMT callsign discovery запущен")
                acousticUiStatus = "Сканирование запущено. Дождитесь позывного второго устройства; знакомство, обучение и проверка ключей выполняются автоматически."
                acousticDiscoveryMonitorJob = lifecycleScope.launch {
                    var lastState = ""
                    var observedConnectedSession = ""
                    while (isActive && acousticDiscoveryObserverToken == observerToken) {
                        val snapshot = adapter.protocolSnapshot()
                        val peerNodeId = snapshot.peerNodeId
                        val trusted = peerNodeId?.let { identity.trustedPeerIdentityForNodeId(it) }
                        if (peerNodeId != null) {
                            acousticUiPeerNodeId = peerNodeId
                            if (trusted != null) acousticUiPeerEmail = trusted.email
                        }
                        val state = snapshot.state.name
                        val protocolSession = adapter.activeProtocolSessionId()
                        if (state != lastState) {
                            val description = when (state) {
                                "DISCONNECTED" -> "Акустический канал отключён"
                                "DISCOVERY" -> "Поиск акустического позывного"
                                "RENDEZVOUS" -> "Согласование ролей и rendezvous"
                                "CHANNEL_SURVEY" -> "Проверка доступности канала"
                                "CHANNEL_TRAINING" -> "Двустороннее обучение DMT/OFDM"
                                "IDENTIFICATION" -> "Проверка криптографической идентичности"
                                "KEY_ESTABLISHMENT" -> "Согласование ключей сеанса"
                                "CHANNEL_VALIDATION" -> "Проверка защищённого канала"
                                "CONNECTED" -> "SHOWTIME: акустический канал готов"
                                "RETRAINING" -> "Повторное обучение канала"
                                "RECOVERY" -> "Восстановление акустического соединения"
                                else -> state
                            }
                            acousticPeerModemState = description
                            acousticUiStage = when (state) {
                                "DISCONNECTED" -> "idle"
                                "DISCOVERY" -> "scanning"
                                "RENDEZVOUS" -> "rendezvous"
                                "CHANNEL_SURVEY", "CHANNEL_TRAINING" -> "training"
                                "IDENTIFICATION", "KEY_ESTABLISHMENT", "CHANNEL_VALIDATION" -> "identification"
                                "CONNECTED" -> "completed"
                                "RETRAINING", "RECOVERY" -> "reconnecting"
                                else -> state.lowercase(Locale.ROOT)
                            }
                            acousticUiStatus = if (trusted != null) description + " · " + trusted.email else description
                            appendAcousticMonitorEvent(description)
                            lastState = state
                        }
                        if (state == "CONNECTED" && protocolSession != null && trusted != null) {
                            acousticUiSessionId = protocolSession
                            if (observedConnectedSession != protocolSession) {
                                observedConnectedSession = protocolSession
                                runOnUiThread { chats = repo.chats() }
                            }
                        } else if (observedConnectedSession.isNotBlank()) {
                            observedConnectedSession = ""
                        }
                        delay(500L)
                    }
                }
            } catch (error: Exception) {
                acousticUiStage = "failed"
                acousticUiStatus = "Не удалось запустить Acoustic v2 discovery: " + (error.message ?: error.javaClass.simpleName)
                logger.error("ACOUSTIC_V2_DISCOVERY_START_FAILED type=" + error.javaClass.name +
                    " message=" + error.message.orEmpty().take(500))
            }
        }
    }

    private fun setAcousticMonitorSampling(enabled: Boolean, source: String) {
        lifecycleScope.launch {
            val runtime = try {
                (application as? McApplication)?.ensureUtRuntimeStarted(profileContext)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                logger.error("ACOUSTIC_MONITOR_SAMPLING_SETUP_FAILED source=" + source + " type=" + error.javaClass.simpleName)
                null
            }
            val adapter = runtime?.adapter(DmtOfdmAudioAdapter.ADAPTER_ID) as? DmtOfdmAudioAdapter
            if (adapter == null) {
                logger.warn("ACOUSTIC_MONITOR_SAMPLING_UNAVAILABLE source=" + source + " enabled=" + enabled)
                if (enabled) startUtIntegration()
                return@launch
            }
            val shouldSample = acousticMonitorSamplingEnabled(acousticMonitorVisible, enabled)
            adapter.setSignalMonitoringEnabled(shouldSample)
            if (shouldSample && utSignalJob?.isActive != true) startUtIntegration()
            logger.info("ACOUSTIC_MONITOR_SAMPLING source=" + source + " requested=" + enabled + " effective=" + shouldSample + " receiverRunning=" + adapter.isReceiverRunning() + " signalCollectorActive=" + (utSignalJob?.isActive == true))
        }
    }

    private fun stopAcousticSession() {
        acousticDiscoveryMonitorJob?.cancel()
        acousticDiscoveryMonitorJob = null
        acousticDiscoveryObserverToken = ""
        val sessionId = acousticUiSessionId
        acousticUiStage = "cancelled"
        acousticUiStatus = "Акустическая сессия остановлена."
        acousticReceiverStatus = "Передача остановлена. Приёмник продолжает слушать."
        lifecycleScope.launch {
            val runtime = (application as? McApplication)?.ensureUtRuntimeStarted(profileContext)
            val adapter = runtime?.adapter(DmtOfdmAudioAdapter.ADAPTER_ID) as? DmtOfdmAudioAdapter

                val forcedStop = runCatching { adapter?.cancelActiveTransmission("monitor_button") }.getOrNull() ?: false

            logger.info(
                "ACOUSTIC_TX_STOPPED source=monitor_button " +
                    "forcedStop=$forcedStop " +
                    "receiverStillRunning=${adapter?.isReceiverRunning() == true}"
            )
        }
    }

    private fun dismissAcousticMonitor() {
        if (acousticUiSessionId.isNotBlank() &&
            acousticUiStage !in setOf("idle", "failed", "cancelled")
        ) {
            // The monitor is diagnostics only: closing it must not cancel an in-progress
            // KEY_OFFER retry loop, handshake, or established acoustic chat.
            acousticMonitorVisible = false
            logger.info("ACOUSTIC_CHAT_SESSION_PERSISTED session=$acousticUiSessionId peer=$acousticUiPeerEmail stage=$acousticUiStage")
            return
        }
        stopAcousticSession()
        acousticUiSessionId = ""
        acousticUiPeerEmail = ""
        acousticUiPeerNodeId = ""
        acousticUiStage = "idle"
        acousticUiStartedAt = 0L
        acousticUiEvents = emptyList()
    }

    private fun restartUtIntegrationCollectors() {
        utInboxJob?.cancel()
        utEventsJob?.cancel()
        utDiagnosticsJob?.cancel()
        utSignalJob?.cancel()
        utInboxJob = null
        utEventsJob = null
        utDiagnosticsJob = null
        utSignalJob = null
        if (McUtFeatureFlags.isRuntimeEnabled(applicationContext)) startUtIntegration()
    }

    private fun startUtIntegration() {
        if (!McUtFeatureFlags.isRuntimeEnabled(applicationContext)) return
        val app = application as? McApplication ?: return
        lifecycleScope.launch {
            val runtime = try {
                app.ensureUtRuntimeStarted(profileContext)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                logger.error("MC_UT_RUNTIME_START_FAILED type=${error.javaClass.simpleName}")
                null
            } ?: return@launch

            val audioAdapter = runtime.adapter(DmtOfdmAudioAdapter.ADAPTER_ID) as? DmtOfdmAudioAdapter
            val inboxActive = utInboxJob?.isActive == true
            val eventsActive = utEventsJob?.isActive == true
            val diagnosticsActive = utDiagnosticsJob?.isActive == true
            val signalActive = utSignalJob?.isActive == true
            if (!shouldStartUtIntegrationCollectors(
                    inboxActive, eventsActive, diagnosticsActive, signalActive, audioAdapter != null
                )) return@launch
            if (!inboxActive || !eventsActive || !diagnosticsActive) recoverUtDeliveryStates(runtime)

            if (!inboxActive) {
                utInboxJob = launch {
                    runtime.incomingTransfers().collect { transfer ->
                        try {
                            val (senderEmail, envelopePublicKey) =
                                McUtApplicationCodec.senderIdentity(transfer.payload)
                            val pinned = identity.trustedPeerPublicKey(senderEmail)
                                ?: identity.peerKeyCandidate(senderEmail)
                                ?: envelopePublicKey.also { candidate ->
                                    require(identity.rememberPeerKeyCandidate(senderEmail, candidate)) {
                                        "Unable to retain verified first-contact MC key candidate"
                                    }
                                }
                            require(pinned == envelopePublicKey) { "UT envelope key differs from verified MC identity candidate" }
                            require(McUtNodeIdentity.fromPublicKey(pinned) == transfer.senderNodeId) {
                                "UT sender node ID does not match pinned MC identity"
                            }
                            val parsed = McUtApplicationCodec.decode(
                                transfer.payload,
                                accountEmail.ifBlank { repo.myEmail() },
                                pinned,
                                recipientEncryptionPrivateKey = identity.encryptionKeyPair().private,
                                ownEncryptionPublicKey = identity.encryptionPublicKey()
                            )
                            if (identity.isEncryptionEnabled() &&
                                parsed.messageType in setOf("text", "edit", "delete") &&
                                !parsed.isEncrypted
                            ) {
                                throw SecurityException("MC E2E is enabled; plaintext incoming content is rejected")
                            }
                            if (parsed.senderEncryptionPublicKey.isNotBlank() &&
                                !identity.pinPeerEncryptionPublicKey(parsed.sender, parsed.senderEncryptionPublicKey)
                            ) {
                                throw SecurityException("MC peer X25519 key changed or could not be pinned")
                            }
                            if (parsed.messageType in setOf("text", "edit", "delete") &&
                                parsed.sender.equals(p2pUiPeer, true)
                            ) {
                                p2pLastUserMessageAtMs = System.currentTimeMillis()
                            }
                            val transport = when (transfer.adapterId) {
                                GmailAdapter.ADAPTER_ID -> "gmail"
                                IpP2pAdapter.ADAPTER_ID -> "p2p"
                                DmtOfdmAudioAdapter.ADAPTER_ID -> "audio"
                                else -> "ut"
                            }
                            applyEmbeddedStatusReceipts(parsed, transport)
                            if (McUtApplicationCodec.isP2pControlType(parsed.messageType)) {
                                handleP2PControlEvent(parsed)
                                if (!finalizeGmailIncomingTransfer(runtime, transfer)) {
                                    logger.warn("MC_UT_INBOX_LEFT_PENDING reason=GMAIL_HISTORY_FINALIZE_FAILED transferId=${transfer.transferId}")
                                    return@collect
                                }
                                val committed = runtime.markIncomingDelivered(transfer.senderNodeId, transfer.transferId)
                                if (!committed) logger.warn("MC_UT_INBOX_MARK_DELIVERED_NOT_CHANGED transferId=${transfer.transferId}")
                                logger.info("MC_UT_P2P_CONTROL_ACCEPTED type=${parsed.messageType} transferId=${transfer.transferId} adapter=${transfer.adapterId}")
                            } else if (parsed.messageType == "receipt") {
                                val receipt = JSONObject(parsed.text)
                                val originalMessageId = receipt.getString("messageId")
                                val originalVersion = receipt.getLong("messageVersion")
                                val receiptState = runCatching {
                                    McStatusReceiptState.valueOf(receipt.optString("status", "DELIVERED"))
                                }.getOrNull() ?: throw IllegalArgumentException("Invalid MC receipt status")
                                val expectedReceiptId = McUtApplicationCodec.receiptMessageIdFor(
                                    originalMessageId, originalVersion, receiptState
                                )
                                require(
                                    originalMessageId.isNotBlank() &&
                                        originalVersion > 0L &&
                                        parsed.messageVersion == 2L &&
                                        parsed.messageId == expectedReceiptId &&
                                        parsed.chatId.equals(accountEmail.ifBlank { repo.myEmail() }, true)
                                ) {
                                    "Invalid MC import receipt"
                                }
                                val nextReceiptState = if (receiptState == McStatusReceiptState.READ)
                                    DeliveryState.READ else DeliveryState.DELIVERED
                                val receiptSource = if (receiptState == McStatusReceiptState.READ)
                                    "MC_READ_RECEIPT" else "MC_RECEIPT"
                                val result = repo.applyDeliveryState(
                                    chatEmail = parsed.sender,
                                    protocolMessageId = originalMessageId,
                                    messageVersion = originalVersion,
                                    nextState = nextReceiptState,
                                    transport = transport,
                                    eventTimeMs = System.currentTimeMillis(),
                                    source = receiptSource
                                )
                                if (result != DeliveryStateUpdateResult.APPLIED) {
                                    logger.warn("message_status_transition_rejected source=$receiptSource messageId=$originalMessageId version=$originalVersion result=$result")
                                } else {
                                    logger.info("message_status_transition source=$receiptSource messageId=$originalMessageId version=$originalVersion state=$nextReceiptState transport=$transport")
                                }
                                if (!finalizeGmailIncomingTransfer(runtime, transfer)) {
                                    logger.warn("MC_UT_INBOX_LEFT_PENDING reason=GMAIL_HISTORY_FINALIZE_FAILED transferId=${transfer.transferId}")
                                    return@collect
                                }
                                val committed = runtime.markIncomingDelivered(transfer.senderNodeId, transfer.transferId)
                                if (!committed) logger.warn("MC_UT_INBOX_MARK_DELIVERED_NOT_CHANGED transferId=${transfer.transferId}")
                                runOnUiThread { chats = repo.chats() }
                                logger.info("MC_UT_IMPORT_RECEIPT_ACCEPTED transferId=${transfer.transferId} messageId=$originalMessageId version=$originalVersion adapter=${transfer.adapterId}")
                            } else {
                                val incomingResult = processIncomingUtMessageBeforeSignal(
                                    importAndPublish = {
                                        val imported = repo.importUtMessage(parsed, transport)
                                        if (parsed.messageType in setOf("text", "edit", "delete")) {
                                            repo.enqueueStatusReceipt(
                                                McStatusReceipt(
                                                    chatEmail = parsed.sender,
                                                    messageId = parsed.messageId,
                                                    messageVersion = parsed.messageVersion,
                                                    state = McStatusReceiptState.DELIVERED,
                                                    eventTimeMs = System.currentTimeMillis()
                                                )
                                            )
                                        }
                                        runOnUiThread {
                                            chats = repo.chats()
                                            if (imported && parsed.messageType == "text") playIncomingSound()
                                        }
                                        logger.info("MC_UT_USER_MESSAGE_PUBLISHED transferId=${transfer.transferId} messageId=${parsed.messageId}")
                                        imported
                                    },
                                    processSignal = {
                                        if (parsed.p2pSignal.isNotBlank()) {
                                            val signal = JSONObject(parsed.p2pSignal)
                                            signal.optJSONObject("request")?.let { request ->
                                                val requestSession = request.optString("sessionId")
                                                if (p2pUiPeer.equals(parsed.sender, true) && p2pUiSessionId == requestSession) {
                                                    p2pRemoteReport = request.optString("report")
                                                    val remoteCandidates = McP2PDiagnostics.Candidates.fromJson(
                                                        request.optJSONObject("candidates") ?: JSONObject()
                                                    )
                                                    p2pRemoteCandidates = remoteCandidates
                                                    p2pDiagnostics.updateDirectDataChannelBackups(
                                                        requestSession, udpEndpointsForCandidates(remoteCandidates)
                                                    )
                                                    logger.info("P2P_INBAND_REQUEST_PARAMETERS_REFRESHED session=$requestSession peer=${parsed.sender}")
                                                } else {
                                                    handleP2PControlEvent(parsed.copy(
                                                        messageType = "p2p_report_request", text = request.toString()
                                                    ))
                                                }
                                            }
                                            when (signal.optString("kind")) {
                                                "request" -> handleP2PControlEvent(parsed.copy(
                                                    messageType = "p2p_report_request", text = parsed.p2pSignal
                                                ))
                                                "response" -> handleP2PControlEvent(parsed.copy(
                                                    messageType = "p2p_report_response", text = parsed.p2pSignal
                                                ))
                                                "update" -> {
                                                    p2pRemoteReport = signal.optString("report")
                                                    val remoteCandidates = McP2PDiagnostics.Candidates.fromJson(
                                                        signal.optJSONObject("candidates") ?: JSONObject()
                                                    )
                                                    p2pRemoteCandidates = remoteCandidates
                                                    p2pDiagnostics.updateDirectDataChannelBackups(
                                                        signal.optString("sessionId"), udpEndpointsForCandidates(remoteCandidates)
                                                    )
                                                    logger.info("P2P_INBAND_NETWORK_PARAMETERS_UPDATED peer=${parsed.sender} session=${signal.optString("sessionId")}")
                                                }
                                            }
                                            signal.optJSONArray("controls")?.let { controls ->
                                                for (index in 0 until controls.length()) {
                                                    val control = controls.optJSONObject(index) ?: continue
                                                    val type = control.optString("type")
                                                    val controlPayload = control.optString("payload")
                                                    if (type in setOf("p2p_handshake_offer", "p2p_handshake_response") &&
                                                        controlPayload.isNotBlank()
                                                    ) {
                                                        handleP2PControlEvent(parsed.copy(messageType = type, text = controlPayload))
                                                    }
                                                }
                                            }
                                            logger.info("P2P_INBAND_SIGNAL_PROCESSED transferId=${transfer.transferId} peer=${parsed.sender}")
                                        }
                                    },
                                    finalize = {
                                        sendPendingStatusReceiptsViaP2P(runtime, parsed.sender, transfer.senderNodeId)
                                        finalizeGmailIncomingTransfer(runtime, transfer)
                                    },
                                    acknowledge = {
                                        val committed = runtime.markIncomingDelivered(transfer.senderNodeId, transfer.transferId)
                                        if (!committed) logger.warn("MC_UT_INBOX_MARK_DELIVERED_NOT_CHANGED transferId=${transfer.transferId}")
                                    }
                                )
                                if (!incomingResult.acknowledged) {
                                    logger.warn("MC_UT_INBOX_LEFT_PENDING reason=GMAIL_HISTORY_FINALIZE_FAILED transferId=${transfer.transferId}")
                                    return@collect
                                }
                                logger.info("MC_UT_INCOMING_ACCEPTED transferId=${transfer.transferId} messageId=${parsed.messageId} adapter=${transfer.adapterId} duplicate=${!incomingResult.imported}")
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            // Keep the durable Inbox item pending. It is replayed on the next
                            // collector start; MC acceptance is never acknowledged on failure.
                            val origin = error.stackTrace.firstOrNull()?.let { "${it.className}.${it.methodName}:${it.lineNumber}" } ?: "unknown"
                            val reason = if (origin.startsWith("ru.mailchat.app.McRepository.importUtMessage")) {
                                error.message?.replace(Regex("[\\r\\n]+"), " ")?.take(120) ?: "validation_failed"
                            } else "unavailable"
                            logger.error("MC_UT_INCOMING_REJECTED transferId=${transfer.transferId} adapter=${transfer.adapterId} type=${error.javaClass.simpleName} origin=$origin reason=$reason")
                        }
                    }
                }
            }

            if (!diagnosticsActive) {
                utDiagnosticsJob = launch {
                    runtime.diagnostics().collect { diagnostic ->
                        when (diagnostic.code) {
                            "acoustic_peer_state_observed" -> updateAcousticPeerModemState(
                                "Наблюдается: " + acousticModemStateLabel(diagnostic.attributes["state"].orEmpty()),
                                "неаутентифицированный кадр " + (diagnostic.attributes["source"] ?: "Acoustic v2")
                            )
                            "acoustic_peer_state_confirmed" -> updateAcousticPeerModemState(
                                acousticModemStateLabel(diagnostic.attributes["state"].orEmpty()),
                                "подписанный кадр " + (diagnostic.attributes["source"] ?: "Acoustic v2")
                            )
                            "acoustic_discovery_started" -> {
                                acousticUiStage = "discovery"
                                appendAcousticMonitorEvent("DISCOVERY: поиск собеседника")
                            }
                            "acoustic_beacon_started" ->
                                appendAcousticMonitorEvent("Маяк: включён · короткие случайные передачи")
                            "acoustic_beacon_stopped" ->
                                appendAcousticMonitorEvent("Маяк: выключен · " + (diagnostic.attributes["reason"] ?: "соединение"))
                            "acoustic_callsign_detected" -> {
                                acousticUiStage = "rendezvous"
                                appendAcousticMonitorEvent("Позывной принят · немедленный CONNECT_REQUEST")
                            }
                            "acoustic_connect_request_sent" ->
                                appendAcousticMonitorEvent("RENDEZVOUS: CONNECT_REQUEST отправлен · попытка " + (diagnostic.attributes["attempt"] ?: "?"))
                            "acoustic_connect_request_received" -> {
                                acousticUiStage = "rendezvous"
                                appendAcousticMonitorEvent("RENDEZVOUS: CONNECT_REQUEST принят · отвечаем")
                            }
                            "acoustic_connect_accept_sent" ->
                                appendAcousticMonitorEvent("RENDEZVOUS: CONNECT_ACCEPT отправлен")
                            "acoustic_connect_confirm_sent" ->
                                appendAcousticMonitorEvent("RENDEZVOUS: CONNECT_CONFIRM отправлен")
                            "acoustic_rendezvous_completed" -> {
                                acousticUiStage = "channel_training"
                                appendAcousticMonitorEvent("RENDEZVOUS завершён · маяки остановлены")
                            }
                            "acoustic_channel_training_started" -> {
                                acousticUiStage = "channel_training"
                                appendAcousticMonitorEvent("CHANNEL_TRAINING: двустороннее обучение начато")
                            }
                            "acoustic_channel_training_completed" -> {
                                acousticUiStage = "identification"
                                appendAcousticMonitorEvent("CHANNEL_TRAINING: завершено · " + (diagnostic.attributes["selectedSubcarrierCount"] ?: "?") + " поднесущих")
                            }
                            "acoustic_key_exchange_started" -> {
                                acousticUiStage = "key_establishment"
                                appendAcousticMonitorEvent("IDENTIFICATION / KEY_ESTABLISHMENT: обмен ключами начат")
                            }
                            "acoustic_key_exchange_completed" -> {
                                acousticUiStage = "channel_validation"
                                appendAcousticMonitorEvent("KEY_ESTABLISHMENT: ключи подтверждены")
                            }
                            "acoustic_channel_validation_started" ->
                                appendAcousticMonitorEvent("CHANNEL_VALIDATION: защищённая проверка канала")
                            "acoustic_channel_validation_completed" ->
                                appendAcousticMonitorEvent("CHANNEL_VALIDATION: двусторонняя проверка завершена")
                            "acoustic_connected" -> {
                                acousticUiStage = "connected"
                                appendAcousticMonitorEvent("CONNECTED: акустическое соединение установлено")
                            }
                            "acoustic_connection_failed" -> {
                                acousticUiStage = "reconnecting"
                                appendAcousticMonitorEvent("Ошибка " + (diagnostic.attributes["stage"] ?: "соединения") + ": " + (diagnostic.attributes["reason"] ?: "unknown"))
                            }
                            "audio_dmt_protocol_step_wait_started" ->
                                appendAcousticMonitorEvent("PROTOCOL: ожидание " + (diagnostic.attributes["expectedType"] ?: "?") + " · окно " + (diagnostic.attributes["timeoutMs"] ?: "?") + " мс")
                            "audio_dmt_protocol_step_retry" ->
                                appendAcousticMonitorEvent("PROTOCOL: повтор " + (diagnostic.attributes["expectedType"] ?: "?") + " · попытка " + (diagnostic.attributes["attempt"] ?: "?"))
                            "audio_dmt_protocol_step_progress", "audio_dmt_protocol_step_completed" ->
                                appendAcousticMonitorEvent("PROTOCOL: подтверждён шаг " + (diagnostic.attributes["receivedType"] ?: diagnostic.attributes["expectedType"] ?: "?"))
                            "audio_dmt_protocol_step_timeout" ->
                                appendAcousticMonitorEvent("PROTOCOL: timeout шага " + (diagnostic.attributes["expectedType"] ?: "?"))
                            "audio_dmt_protocol_session_deadline" ->
                                appendAcousticMonitorEvent("PROTOCOL: абсолютный deadline " + (diagnostic.attributes["action"] ?: ""))
                            "audio_dmt_tdd_bootstrap_reply_permit" ->
                                appendAcousticMonitorEvent("TDD: разрешён ответ на первичный KEY_OFFER")
                            "audio_dmt_tdd_bootstrap_wait_for_master" ->
                                appendAcousticMonitorEvent("TDD: встречные KEY_OFFER · ожидание MASTER")
                            "audio_dmt_tdd_role_selected" ->
                                appendAcousticMonitorEvent("TDD: роль ${diagnostic.attributes["role"] ?: "?"} · собеседник ${diagnostic.attributes["peerNodeId"] ?: "?"}")
                            "audio_dmt_tdd_poll_sent" ->
                                appendAcousticMonitorEvent("TDD: POLL отправлен · seq ${diagnostic.attributes["sequence"] ?: "?"}")
                            "audio_dmt_tdd_grant_received" ->
                                appendAcousticMonitorEvent("TDD: разрешение на передачу получено · seq ${diagnostic.attributes["sequence"] ?: "?"}")
                            "audio_dmt_tdd_ack_received" ->
                                appendAcousticMonitorEvent("TDD: пустой ответ получен · seq ${diagnostic.attributes["sequence"] ?: "?"}")
                            "audio_dmt_tdd_peer_turn_completed" ->
                                appendAcousticMonitorEvent("TDD: ход собеседника завершён · возврат MASTER")
                            "audio_dmt_tdd_response_timeout" ->
                                appendAcousticMonitorEvent("TDD: ответ не получен · повторный опрос")
                            "audio_dmt_tdd_poll_failed" ->
                                appendAcousticMonitorEvent("TDD: ошибка опроса · ${diagnostic.attributes["reason"] ?: "unknown"}")
                            "audio_dmt_rendezvous_arbitration_wait" ->
                                appendAcousticMonitorEvent("RENDEZVOUS: арбитраж встречных запросов · ожидание ${diagnostic.attributes["delayMs"] ?: "?"} мс")
                            "audio_dmt_rendezvous_accept_waiter_armed" ->
                                appendAcousticMonitorEvent("RENDEZVOUS: ожидание ACCEPT · окно ${diagnostic.attributes["responseTimeoutMs"] ?: "?"} мс")
                            "audio_dmt_rendezvous_response_window_started" ->
                                appendAcousticMonitorEvent("RENDEZVOUS: RX-окно ACCEPT · попытка ${diagnostic.attributes["attempt"] ?: "?"}")
                            "audio_dmt_rendezvous_response_window_expired" ->
                                appendAcousticMonitorEvent("RENDEZVOUS: ACCEPT не получен за ${diagnostic.attributes["waitedMs"] ?: "?"} мс · разрешён повтор")
                            "audio_dmt_rendezvous_response_window_completed" ->
                                appendAcousticMonitorEvent("RENDEZVOUS: ACCEPT получен в RX-окне · попытка ${diagnostic.attributes["attempt"] ?: "?"}")
                            "audio_dmt_rendezvous_accept_waiter_signaled" ->
                                appendAcousticMonitorEvent("RENDEZVOUS: ACCEPT привязан к ожидающей сессии · ${diagnostic.attributes["waiterSignaled"] ?: "?"}")
                            "audio_dmt_rendezvous_accept_rejected", "audio_dmt_rendezvous_confirm_rejected" ->
                                appendAcousticMonitorEvent("RENDEZVOUS: устаревший/чужой ответ отклонён · ${diagnostic.attributes["reason"] ?: "unknown"}")
                            "audio_dmt_rendezvous_responder_expiry_armed" ->
                                appendAcousticMonitorEvent("RENDEZVOUS: таймер ожидания CONFIRM · ${diagnostic.attributes["timeoutMs"] ?: "?"} мс")
                            "audio_dmt_turn_started" ->
                                appendAcousticMonitorEvent("TX: начало передачи кадра ${diagnostic.attributes["frameId"] ?: "?"}")
                            "audio_dmt_turn_ended" ->
                                appendAcousticMonitorEvent("TX: конец передачи кадра ${diagnostic.attributes["frameId"] ?: "?"} · возврат к RX")
                            "audio_dmt_turn_end_received" ->
                                appendAcousticMonitorEvent("RX: получен маркер конца кадра")
                            "audio_dmt_roger_beep_audio_started" ->
                                appendAcousticMonitorEvent("♫ Roger Beep: начало звукового сигнала ${diagnostic.attributes["frequencyHz"] ?: "?"} Гц")
                            "audio_dmt_roger_beep_audio_completed" ->
                                appendAcousticMonitorEvent("♫ Roger Beep: AudioTrack завершил вывод PCM-сигнала")
                            "audio_dmt_roger_beep_audio_failed" ->
                                appendAcousticMonitorEvent("! Roger Beep: ошибка воспроизведения ${diagnostic.attributes["reason"] ?: "unknown"}")
                            "audio_dmt_roger_beep_marker_failed" ->
                                appendAcousticMonitorEvent("! Roger Beep: не удалось отправить DMT-маркер ${diagnostic.attributes["reason"] ?: "unknown"}")
                            "audio_dmt_roger_beep_sent" ->
                                appendAcousticMonitorEvent("♫ Roger Beep: звуковой сигнал и DMT-маркер отправлены")
                            "audio_dmt_roger_beep_received" ->
                                appendAcousticMonitorEvent("♫ Roger Beep: DMT-маркер принят после звукового сигнала")
                            "audio_dmt_roger_sent" ->
                                appendAcousticMonitorEvent("ROGER: отправлено подтверждение ${diagnostic.attributes["frameId"] ?: "?"}")
                            "audio_dmt_roger_received" ->
                                appendAcousticMonitorEvent("ROGER: подтверждение получено ${diagnostic.attributes["frameId"] ?: "?"}")
                            "audio_dmt_auto_gain_rx_measured" ->
                                appendAcousticMonitorEvent(
                                    "RX AGC · ${diagnostic.attributes["rxLevelDbfs"] ?: "?"} dBFS · gain ${diagnostic.attributes["rxGain"] ?: "?"}"
                                )
                            "audio_dmt_auto_gain_tx_adjusted" ->
                                appendAcousticMonitorEvent(
                                    "TX AGC · peer RX ${diagnostic.attributes["peerReceivedDbfs"] ?: "?"} dBFS · gain ${diagnostic.attributes["txGain"] ?: "?"}"
                                )
                        }
                        val attributes = diagnostic.attributes.toSortedMap().entries.joinToString(",") {
                            "${it.key}=${it.value}"
                        }
                        logger.info(
                            "MC_UT_DIAGNOSTIC code=${diagnostic.code} adapter=${diagnostic.adapterId ?: "none"} " +
                                "transferId=${diagnostic.transferId ?: "none"} detail=${diagnostic.detail ?: "none"} attributes={$attributes}"
                        )
                        if (diagnostic.adapterId == DmtOfdmAudioAdapter.ADAPTER_ID) {
                            if (diagnostic.code in setOf("audio_dmt_connection_state", "audio_dmt_channel_trained", "acoustic_state_changed")) {
                                val nextState = diagnostic.attributes["state"]
                                    ?: diagnostic.attributes["connectionState"].orEmpty()
                                val displayState = acousticModemStateLabel(nextState)
                                if (nextState.isNotBlank() && displayState != acousticLocalModemState) {
                                    acousticLocalModemState = displayState
                                    val entry = "ЛОКАЛЬНО: $displayState"
                                    if (acousticUiSessionId.isNotBlank()) appendAcousticMonitorEvent(entry)
                                    else acousticReceiverEvents = (acousticReceiverEvents + entry).takeLast(300)
                                    logger.info("ACOUSTIC_MONITOR_LOCAL_STATE state=$nextState peerNodeId=${diagnostic.attributes["peerNodeId"].orEmpty()}")
                                }
                            }
                            when (diagnostic.code) {
                                "audio_dmt_receiver_started" -> {
                                    acousticReceiverRunning = true
                                    if (acousticUiSessionId.isBlank()) acousticUiStage = "listening"
                                    acousticReceiverStartedAt = System.currentTimeMillis()
                                    acousticReceiverStatus = "Микрофон активен. Ожидаем входящий сигнал."
                                    acousticReceiverEvents = (acousticReceiverEvents + "Приёмник запущен").takeLast(300)
                                }
                                "audio_dmt_receiver_stopped" -> {
                                    acousticReceiverRunning = false
                                    acousticReceiverStatus = "Приёмник остановлен."
                                    acousticReceiverEvents = (acousticReceiverEvents + "Приёмник остановлен").takeLast(300)
                                }
                                "audio_dmt_receiver_paused_for_tx" -> {
                                    acousticReceiverStatus = "Микрофон приостановлен на время локальной передачи."
                                    acousticReceiverEvents = (acousticReceiverEvents + "TX: микрофон приостановлен").takeLast(300)
                                }
                                "audio_dmt_receiver_resumed_after_tx" -> {
                                    // This means start was requested, not that AudioRecord is recording.
                                    acousticReceiverStatus = if (acousticReceiverRunning)
                                        "Передача завершена. Микрофон снова слушает."
                                    else "Передача завершена. Микрофон запускается…"
                                    acousticReceiverEvents = (acousticReceiverEvents + "RX: запуск микрофона").takeLast(300)
                                }
                            }
                            val summary = when (diagnostic.code) {
                                "acoustic_discovery_started", "acoustic_beacon_started" -> "Слушаю эфир"
                                "audio_dmt_callsign_transmit_started" -> "Отправляю маяк"
                                "audio_dmt_callsign_transmitted" -> "Маяк отправлен · слушаю эфир"
                                "acoustic_callsign_detected", "audio_dmt_callsign_received" -> "Найден абонент"
                                "audio_dmt_rendezvous_request_sent", "audio_dmt_rendezvous_accept_sent",
                                "audio_dmt_rendezvous_confirm_sent" -> "Согласую rendezvous"
                                "acoustic_rendezvous_completed" -> "Rendezvous подтверждён · начинаю проверку канала"
                                "acoustic_channel_training_started" -> "Обучение канала"
                                "acoustic_channel_training_completed" -> "Обучение завершено · идентификация абонента"
                                "acoustic_key_exchange_started" -> "Авторизация"
                                "acoustic_key_exchange_completed" -> "Авторизация завершена · проверка канала"
                                "acoustic_channel_validation_started" -> "Проверка канала"
                                "acoustic_connected" -> "Акустический канал установлен"
                                "acoustic_connection_failed" -> "Ошибка связи: ${diagnostic.attributes["reason"] ?: "причина не указана"}"
                                "audio_dmt_discovery_restarted" -> "Восстанавливаю связь · слушаю эфир"
                                "audio_dmt_receiver_started" -> "Приём: микрофон активен"
                                "audio_dmt_waveform_started" -> "DMT/OFDM: начата передача кадра ${diagnostic.attributes["payloadBytes"] ?: "?"} Б"
                                "audio_dmt_waveform_completed" -> "DMT/OFDM: аудиокадр передан"
                                "audio_dmt_frame_received" -> "DMT/OFDM: UT-кадр принят (${diagnostic.attributes["bytes"] ?: "?"} Б)"
                                "audio_dmt_channel_trained" -> "Обучение канала: ${diagnostic.attributes["activeSubcarriers"] ?: "?"}/${diagnostic.attributes["totalSubcarriers"] ?: "?"} поднесущих · SNR ${diagnostic.attributes["estimatedSnrDb"] ?: "?"} дБ"
                                "audio_dmt_packet_rejected" -> "DMT/OFDM: кадр отклонён (${diagnostic.attributes["reason"] ?: "ошибка"})"
                                "audio_dmt_transmit_cancelled" -> "DMT/OFDM: передача отменена"
                                "audio_dmt_receiver_failed" -> "Приёмник: ошибка"
                                else -> null
                            }
                            if (summary != null) {
                                if (acousticUiSessionId.isNotBlank()) {
                                    acousticUiStatus = summary
                                    appendAcousticMonitorEvent(summary)
                                } else if (acousticReceiverRunning) {
                                    acousticReceiverStatus = summary
                                    acousticReceiverEvents = (acousticReceiverEvents + summary).takeLast(300)
                                }
                            }
                        }
                        if (diagnostic.code == "peer_receipt_observed" &&
                            diagnostic.adapterId == DmtOfdmAudioAdapter.ADAPTER_ID &&
                            acousticUiSessionId.isNotBlank()
                        ) {
                            acousticUiStatus = "UT подтвердил получение кадра собеседником"
                            appendAcousticMonitorEvent("✓ Подтверждение UT получено")
                        }
                    }
                }
            }

            if (!signalActive && audioAdapter != null) {
                utSignalJob = launch {
                    audioAdapter.signalSnapshots().collect { snapshot ->
                        acousticMonitorSnapshotReceivedCount++
                        if (acousticMonitorSnapshotReceivedCount % 30L == 0L) {
                            logger.info("ACOUSTIC_MONITOR_SNAPSHOT_RECEIVED count=" + acousticMonitorSnapshotReceivedCount + " visible=" + acousticMonitorVisible + " levelDbfs=" + snapshot.levelDb)
                        }
                        if (acousticMonitorVisible) {
                            acousticSignalWaveform = snapshot.waveform.take(64)
                            if (snapshot.spectrum.isNotEmpty()) {
                                acousticSpectrumHistory = (acousticSpectrumHistory + listOf(snapshot.spectrum.take(32))).takeLast(48)
                            }
                            acousticSignalLevelDb = snapshot.levelDb
                        }
                    }
                }
            }

            if (utEventsJob?.isActive != true) {
                utEventsJob = launch {
                    runtime.transferEvents().collect { event ->
                        if (event !is TransferEvent.StateChanged) return@collect
                        if (event.state == TransferState.COMPLETED) {
                            val isP2PStatusTransfer = pendingP2PStatusReceiptTransferIds.remove(event.transferId.value)
                            pendingStatusReceiptTransfers.remove(event.transferId.value)?.let { receipts ->
                                val removed = repo.acknowledgeStatusReceipts(receipts)
                                if (isP2PStatusTransfer) receipts.forEach { pendingP2PStatusReceiptKeys.remove(it.stableKey()) }
                                logger.info("MC_STATUS_RECEIPT_QUEUE_ACK transferId=${event.transferId} count=$removed")
                            }
                        } else if (event.state in setOf(TransferState.FAILED, TransferState.EXPIRED)) {
                            val isP2PStatusTransfer = pendingP2PStatusReceiptTransferIds.remove(event.transferId.value)
                            val receipts = pendingStatusReceiptTransfers.remove(event.transferId.value).orEmpty()
                            if (isP2PStatusTransfer) receipts.forEach { pendingP2PStatusReceiptKeys.remove(it.stableKey()) }
                        }
                        val target = repo.chats().firstNotNullOfOrNull { chat ->
                            chat.messages.firstOrNull { item ->
                                !item.incoming && McUtApplicationCodec.transferIdFor(item) == event.transferId
                            }?.let { chat.email to it }
                        } ?: return@collect
                        val transport = when (event.adapterId) {
                            McUtDeliveryStatePolicy.P2P_ADAPTER_ID -> "p2p"
                            McUtDeliveryStatePolicy.GMAIL_ADAPTER_ID -> "gmail"
                            DmtOfdmAudioAdapter.ADAPTER_ID -> "audio"
                            else -> if (event.state == TransferState.FAILED || event.state == TransferState.EXPIRED) {
                                target.second.transport.ifBlank { "ut" }
                            } else null
                        }
                        val nextState = McUtDeliveryStatePolicy.toDeliveryState(event.state, event.adapterId)
                        if (nextState == null || transport == null) {
                            if (event.state in setOf(TransferState.COMPLETED, TransferState.FAILED, TransferState.EXPIRED)) {
                                logger.warn("message_status_mapping_error transferId=${event.transferId} adapter=${event.adapterId ?: "unknown"} state=${event.state}")
                            }
                            return@collect
                        }
                        val previousState = target.second.state
                        val result = repo.applyDeliveryState(
                            chatEmail = target.first,
                            protocolMessageId = target.second.protocolMessageId,
                            messageVersion = target.second.version,
                            nextState = nextState,
                            transport = transport,
                            eventTimeMs = event.timestampMs,
                            source = "UT_TRANSFER_EVENT"
                        )
                        if (result == DeliveryStateUpdateResult.APPLIED) {
                            runOnUiThread { chats = repo.chats() }
                            logger.info("message_status_transition messageId=${target.second.protocolMessageId} transferId=${event.transferId} adapter=$transport old=$previousState new=$nextState source=UT_TRANSFER_EVENT eventTimeMs=${event.timestampMs}")
                        } else {
                            logger.info("message_status_transition_rejected messageId=${target.second.protocolMessageId} transferId=${event.transferId} adapter=$transport current=$previousState attempted=$nextState result=$result source=UT_TRANSFER_EVENT eventTimeMs=${event.timestampMs}")
                        }
                        logger.info("MC_UT_TRANSFER_STATE transferId=${event.transferId} state=${event.state} adapter=${event.adapterId ?: "unknown"} transport=$transport")
                    }
                }
            }
        }
    }

    private fun startP2PIdleMonitor(peerEmail: String, sessionId: String) {
        p2pIdleMonitorJob?.cancel()
        p2pLastUserMessageAtMs = System.currentTimeMillis()
        p2pIdleMonitorJob = lifecycleScope.launch {
            while (isActive && p2pUiSessionId == sessionId && p2pUiPeer.equals(peerEmail, true)) {
                delay(15_000L)
                val idleMs = System.currentTimeMillis() - p2pLastUserMessageAtMs
                if (idleMs >= 300_000L) {
                    McP2PRuntime.cancelMonitor(profileContext, sessionId)
                    p2pDiagnostics.clearDirectDataChannel(sessionId)
                    pendingP2PHandshakes.remove(sessionId)
                    p2pPeerPath = null
                    activeP2PTest = null
                    p2pLocalCandidates = null
                    p2pRemoteCandidates = null
                    pendingP2PInBandResponses.remove(peerEmail.trim().lowercase(Locale.ROOT))
                    pendingP2PInBandControls.remove(peerEmail.trim().lowercase(Locale.ROOT))
                    p2pUiStage = "disconnected"
                    p2pUiStatus = "P2P отключён после 5 минут без пользовательских сообщений. Следующее сообщение запустит новое соединение."
                    persistP2PUiState()
                    logger.info("P2P_IDLE_DISCONNECTED session=$sessionId peer=$peerEmail idleMs=$idleMs")
                    break
                }
            }
        }
    }

    private suspend fun prepareP2PInBandSignal(peerEmail: String): String? =
        p2pPreparationMutex.withLock { prepareP2PInBandSignalLocked(peerEmail) }

    private suspend fun prepareP2PInBandSignalLocked(peerEmail: String): String? {
        val peer = peerEmail.trim().lowercase(Locale.ROOT)
        val selection = UtAdapterSelectionStore(applicationContext, profileContext).load()
        if (!selection.p2pEnabled) return null
        val currentDirectReady = p2pUiPeer.equals(peer, true) && p2pUiSessionId.isNotBlank() &&
            p2pDiagnostics.hasDirectDataChannel(p2pUiSessionId)
        if (!selection.gmailEnabled && !currentDirectReady) return null
        if (!ensureP2PPeerTrusted(peer)) return null

        val previousSessionId = p2pUiSessionId
        val previousConnectedLost = p2pUiPeer.equals(peer, true) && p2pUiStage == "connected" &&
            previousSessionId.isNotBlank() && !p2pDiagnostics.hasDirectDataChannel(previousSessionId)
        if (previousConnectedLost) {
            p2pIdleMonitorJob?.cancel()
            McP2PRuntime.cancelMonitor(profileContext, previousSessionId)
            p2pDiagnostics.clearDirectDataChannel(previousSessionId)
            pendingP2PHandshakes.remove(previousSessionId)
            p2pPeerPath = null
            activeP2PTest = null
            p2pLocalCandidates = null
            p2pRemoteCandidates = null
            pendingP2PInBandResponses.remove(peer)
            pendingP2PInBandControls.remove(peer)
            p2pLastProbeAtMs = 0L
            p2pUiStage = "disconnected"
            logger.warn("P2P_STALE_CONNECTED_STATE_RESET session=$previousSessionId peer=$peer")
        }
        val samePeerSession = p2pUiPeer.equals(peer, true) &&
            p2pUiSessionId.isNotBlank() &&
            p2pUiStage !in setOf("idle", "failed", "disconnected", "cancelled")
        val sessionId = if (samePeerSession) p2pUiSessionId else UUID.randomUUID().toString()
        val connected = samePeerSession && p2pDiagnostics.hasDirectDataChannel(sessionId)
        val snapshot = networkDiagnostics.refreshNow()

        if (!samePeerSession) {
            p2pPeerEmail = peer
            p2pUiPeer = peer
            p2pUiSessionId = sessionId
            p2pUiRole = "initiator"
            p2pUiStage = "preparing"
            p2pUiStartedAt = System.currentTimeMillis()
            p2pUiStatus = "Первое сообщение содержит запрос прямого P2P-соединения. Пока канал не готов, сообщения идут через Gmail."
            persistP2PUiState()
            p2pLocalCandidates = p2pDiagnostics.startListeners(
                snapshot, sessionId, "initiator", diagnostics.installationId
            )
            activeP2PTest = ActiveP2PTest(sessionId, peer, System.currentTimeMillis())
            startP2PIdleMonitor(peer, sessionId)
            p2pDiagnostics.traceLifecycle(sessionId, "P2P_SESSION_BEGIN", "initiator", diagnostics.installationId, "inband_request", snapshot.networkType)
            logger.info("P2P_INBAND_SESSION_STARTED session=$sessionId peer=$peer network=${snapshot.networkType}")
            p2pUiStage = "waiting_peer"
            p2pUiStatus = "Запрос P2P передан внутри пользовательского сообщения. Ожидаем ответный обмен."
            persistP2PUiState()
            val wasFastPolling = repo.startFastPolling()
            repo.recordFastPollInterval(5)
            logger.info("FAST_POLL_STARTED reason=P2P_INBAND_REQUEST session=$sessionId reset=$wasFastPolling durationSeconds=180 firstIntervalSeconds=5")
            restartAutoSyncLoop()
            McSyncScheduler.scheduleNext(applicationContext, profileContext, replace = true)
        } else {
            if (activeP2PTest?.sessionId != sessionId) {
                activeP2PTest = ActiveP2PTest(
                    sessionId, peer, p2pUiStartedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
                )
            }
            // startListeners reuses the existing sockets when the network fingerprint
            // is unchanged, and refreshes the advertised endpoints after an interface change.
            p2pLocalCandidates = p2pDiagnostics.startListeners(
                snapshot, sessionId, p2pUiRole.ifBlank { "initiator" }, diagnostics.installationId
            )
            p2pLastUserMessageAtMs = System.currentTimeMillis()
            if (p2pIdleMonitorJob?.isActive != true) startP2PIdleMonitor(peer, sessionId)
        }

        registerP2PCandidateSignalHandler(sessionId, peer)
        val report = snapshot.toReport() + "\n\n" + p2pDiagnostics.localSocketReport()
        val candidates = p2pLocalCandidates?.toJson() ?: JSONObject()
        val request = JSONObject()
            .put("kind", "request")
            .put("sessionId", sessionId)
            .put("createdAt", System.currentTimeMillis())
            .put("report", report)
            .put("candidates", candidates)
        val response = pendingP2PInBandResponses[peer]
        val signal = if (!response.isNullOrBlank()) {
            JSONObject(response)
                .put("queuedResponseAt", JSONObject(response).optLong("createdAt"))
                .put("createdAt", System.currentTimeMillis())
                .put("report", report)
                .put("candidates", candidates)
                .put("request", request)
        } else request
        pendingP2PInBandControls[peer]?.let { controls ->
            signal.put("controls", JSONArray(controls))
        }
        logger.info("P2P_INBAND_SIGNAL_PREPARED peer=$peer session=${signal.optString("sessionId")} kind=${signal.optString("kind")} connected=$connected candidates=$candidates")
        return signal.toString()
    }

    private fun sendMessage(to: String, message: McMessage, messageType: String, done: (String?) -> Unit) {
        val acousticSessionActive = isAcousticSessionActiveFor(to)
        val p2pSessionActive = !acousticSessionActive &&
            UtAdapterSelectionStore(applicationContext, profileContext).load().p2pEnabled &&
            p2pUiPeer.equals(to, true) && McP2PConnectionStatePolicy.isActive(p2pUiStage)
        lifecycleScope.launch {
            try {
                val p2pSignal = try {
                    prepareP2PInBandSignal(to)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (signalError: Exception) {
                    logger.warn("P2P_INBAND_SIGNAL_PREPARE_FAILED peer=$to reason=${signalError.javaClass.simpleName}")
                    null
                }
                submitMessageViaUt(to, message, p2pSessionActive, p2pSignal)
                done(null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val origin = error.stackTrace.firstOrNull()?.let { "${it.className}.${it.methodName}:${it.lineNumber}" } ?: "unknown"
                val reason = if (error is IllegalStateException) error.message?.replace(Regex("[\\r\\n]+"), " ")?.take(120) ?: "state_rejected" else "unavailable"
                logger.error("MC_UT_MESSAGE_SEND_FAILED messageId=${message.protocolMessageId} type=${error.javaClass.simpleName} origin=$origin reason=$reason")
                done(error.message ?: "Ошибка отправки через UT")
            }
        }
    }

    private suspend fun sendP2PEvent(to: String, payload: String, type: String) {
        require(type in setOf(
            "p2p_report_request", "p2p_report_response", "p2p_disconnect",
            "p2p_handshake_offer", "p2p_handshake_response"
        )) { "Unsupported P2P control event type" }
        // Every P2P control event is sent immediately through Gmail UT. Waiting for
        // another user message here would deadlock automatic setup when the peer is idle.
        if (!McUtFeatureFlags.isRuntimeEnabled(applicationContext)) {
            throw IllegalStateException("UT выключен; P2P control message не отправлено")
        }
        val account = (accountEmail.ifBlank { repo.myEmail() }).trim().lowercase(Locale.ROOT)
        val peer = to.trim().lowercase(Locale.ROOT)
        require(account.isNotBlank()) { "Не определён аккаунт MC отправителя" }
        val recipientKey = identity.trustedPeerPublicKey(peer) ?: identity.peerKeyCandidate(peer)
        val recipientNodeId = recipientKey?.let(McUtNodeIdentity::fromPublicKey)
            ?: McUtNodeIdentity.forGmailAddress(peer)
        val app = application as? McApplication
            ?: throw IllegalStateException("UT Runtime недоступен")
        val runtime = app.ensureUtRuntimeStarted(profileContext)
            ?: throw IllegalStateException("Не удалось запустить UT Runtime")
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
        logger.info("P2P_CONTROL_UT_QUEUED type=$type to=$peer transferId=$transferId")
    }

    private fun ensureP2PPeerTrusted(peer: String): Boolean {
        val candidate = repo.chats()
            .firstOrNull { it.email.equals(peer, true) }
            ?.messages
            ?.filter { it.incoming && it.sender.equals(peer, true) && it.senderPublicKey.isNotBlank() }
            ?.maxByOrNull { it.timestamp }
            ?.senderPublicKey
            ?.takeIf { it.isNotBlank() }
            ?: identity.peerKeyCandidate(peer)
        if (candidate.isNullOrBlank()) {
            p2pStatus = "Нет ключа собеседника из проверенного входящего сообщения MC. Сначала получите от него сообщение."
            return false
        }
        val previous = identity.trustedPeerPublicKey(peer)
        return when (identity.peerKeyStatus(peer, candidate)) {
            McPeerTrustPolicy.Decision.TRUSTED -> true
            McPeerTrustPolicy.Decision.TRUST_REQUIRED -> {
                pendingPeerTrust = PendingPeerTrust(peer, candidate, null)
                false
            }
            McPeerTrustPolicy.Decision.KEY_CHANGED -> {
                pendingPeerTrust = PendingPeerTrust(peer, candidate, previous)
                false
            }
            McPeerTrustPolicy.Decision.INVALID_KEY -> {
                p2pStatus = "Получен некорректный публичный ключ собеседника. P2P заблокирован."
                false
            }
        }
    }

    private fun canonicalP2PChatId(first: String, second: String): String =
        listOf(first.trim().lowercase(Locale.ROOT), second.trim().lowercase(Locale.ROOT)).sorted().first()

    private fun udpEndpointFor(method: String, candidates: McP2PDiagnostics.Candidates): InetSocketAddress? {
        val pair = when (method) {
            "IPv4/UDP" -> candidates.ipv4 to candidates.udp4
            "IPv6/UDP" -> candidates.ipv6 to candidates.udp6
            else -> return null
        }
        if (pair.first.isBlank() || pair.second !in 1..65535) return null
        return runCatching { InetSocketAddress(InetAddress.getByName(pair.first), pair.second) }.getOrNull()
    }

    private fun udpEndpointsForCandidates(candidates: McP2PDiagnostics.Candidates): List<InetSocketAddress> =
        buildList {
            if (candidates.hostIpv4.isNotBlank() && candidates.hostUdp4 in 1..65535) {
                runCatching { InetSocketAddress(InetAddress.getByName(candidates.hostIpv4), candidates.hostUdp4) }
                    .getOrNull()?.let(::add)
            }
            listOf("IPv4/UDP", "IPv6/UDP").mapNotNullTo(this) { udpEndpointFor(it, candidates) }
        }.distinct()

    private fun configureP2PDataChannel(
        sessionId: String,
        peer: String,
        endpoint: InetSocketAddress,
        peerPublicKey: String,
        backupEndpoints: List<InetSocketAddress> = emptyList()
    ) {
        val own = accountEmail.ifBlank { repo.myEmail() }.trim().lowercase(Locale.ROOT)
        require(identity.trustedPeerPublicKey(peer) == peerPublicKey) { "P2P peer key is no longer pinned" }
        p2pDiagnostics.configureDirectDataChannel(
            sessionId, own, peer, canonicalP2PChatId(own, peer), peerPublicKey, endpoint,
            identity.keyPair(), backupPeerEndpoints = backupEndpoints
        ) { frame -> persistIncomingP2PFrame(frame) }
        logger.info("P2P_DATA_CHANNEL_READY session=$sessionId peer=$peer endpoint=$endpoint backups=${backupEndpoints.size}")
    }

    private suspend fun persistIncomingP2PFrame(verified: McP2PFrameCodec.VerifiedFrame): Boolean {
        val frame = verified.frame
        if (frame.kind == "handshake_offer" || frame.kind == "handshake_response") {
            val lock = p2pHandshakeLocks.computeIfAbsent(frame.sessionId) { Mutex() }
            return lock.withLock { persistIncomingP2PFrameUnlocked(verified) }
        }
        return persistIncomingP2PFrameUnlocked(verified)
    }

    private suspend fun persistIncomingP2PFrameUnlocked(verified: McP2PFrameCodec.VerifiedFrame): Boolean {
        val frame = verified.frame
        if (frame.kind == "handshake_offer") {
            val sessionId = frame.sessionId
            require(sessionId == p2pUiSessionId && frame.sender.equals(p2pUiPeer, true))
            require(frame.recipient.equals(accountEmail.ifBlank { repo.myEmail() }, true))
            val envelope = JSONObject(String(frame.payload, Charsets.UTF_8))
            require(envelope.optString("sessionId") == sessionId)
            val offer = McP2PHandshakeCodec.decodeOffer(envelope.optString("offer"))
            require(offer.sessionId == sessionId && offer.initiator.equals(frame.sender, true) &&
                offer.responder.equals(frame.recipient, true))
            val pinned = identity.trustedPeerPublicKey(frame.sender)
                ?: throw IllegalStateException("Ключ инициатора не закреплён")
            val cachedResponse = completedP2PHandshakeResponses[sessionId]
            if (cachedResponse != null) {
                require(cachedResponse.nonce == offer.nonce) {
                    "Для этой P2P-сессии уже принят другой handshake nonce"
                }
                val resent = p2pDiagnostics.sendDirectDataFrame(
                    sessionId, "handshake_response", cachedResponse.messageId, cachedResponse.payload
                )
                require(resent) { "Не удалось повторно подтвердить UDP handshake response" }
                logger.info("P2P_HANDSHAKE_DUPLICATE_OFFER_ACKED session=$sessionId")
                return true
            }
            val responder = McP2PHandshake.acceptOffer(offer, pinned, identity.keyPair())
            if (!McP2PSessionStore(this, profileContext).claimHandshakeOffer(sessionId, frame.sender, offer.nonce)) {
                throw IllegalStateException("Handshake offer уже использован; повтор без сохранённого ответа отклонён")
            }
            val responseEnvelope = JSONObject().put("sessionId", sessionId)
                .put("response", McP2PHandshakeCodec.encodeResponse(responder.response))
            val responsePayload = responseEnvelope.toString().toByteArray(Charsets.UTF_8)
            val responseMessageId = UUID.nameUUIDFromBytes(
                ("MC-P2P-HANDSHAKE-RESPONSE|$sessionId|${offer.nonce}").toByteArray(Charsets.UTF_8)
            ).toString()
            val cached = CachedP2PHandshakeResponse(offer.nonce, responseMessageId, responsePayload)
            completedP2PHandshakeResponses[sessionId] = cached
            val responseSent = p2pDiagnostics.sendDirectDataFrame(
                sessionId, "handshake_response", responseMessageId, responsePayload
            )
            require(responseSent) { "Не удалось получить подтверждение UDP handshake response" }
            require(p2pDiagnostics.markDirectDataChannelAuthenticated(sessionId)) {
                "Не удалось активировать аутентифицированный UDP-канал"
            }
            p2pUiStage = "connected"
            p2pUiStatus = "P2P: прямое соединение установлено. Личность собеседника подтверждена Ed25519."
            persistP2PUiState()
            (application as? McApplication)?.ensureUtRuntimeStarted(profileContext)?.let { runtime ->
                sendPendingStatusReceiptsViaP2P(runtime, frame.sender, McUtNodeIdentity.fromPublicKey(pinned))
            }
            logger.info("P2P_HANDSHAKE_SUCCEEDED transport=UDP role=responder session=" + sessionId + " peer=" + frame.sender)
            return true
        }
        if (frame.kind == "handshake_response") {
            val sessionId = frame.sessionId
            require(sessionId == p2pUiSessionId && frame.sender.equals(p2pUiPeer, true))
            require(frame.recipient.equals(accountEmail.ifBlank { repo.myEmail() }, true))
            val envelope = JSONObject(String(frame.payload, Charsets.UTF_8))
            require(envelope.optString("sessionId") == sessionId)
            val state = pendingP2PHandshakes[sessionId]
            if (state == null) {
                require(p2pDiagnostics.hasDirectDataChannel(sessionId)) {
                    "Нет ожидающего handshake offer и сессия ещё не аутентифицирована"
                }
                logger.info("P2P_HANDSHAKE_DUPLICATE_RESPONSE_ACKED session=$sessionId")
                return true
            }
            require(frame.sender.equals(state.offer.responder, true))
            require(frame.recipient.equals(state.offer.initiator, true))
            val pinned = identity.trustedPeerPublicKey(frame.sender)
                ?: throw IllegalStateException("Ключ ответчика не закреплён")
            val response = McP2PHandshakeCodec.decodeResponse(envelope.optString("response"))
            McP2PHandshake.finishInitiator(state, response, pinned)
            pendingP2PHandshakes.remove(sessionId, state)
            require(p2pDiagnostics.markDirectDataChannelAuthenticated(sessionId)) {
                "Не удалось активировать аутентифицированный UDP-канал"
            }
            p2pUiStage = "connected"
            p2pUiStatus = "P2P: прямое соединение установлено. Личность собеседника подтверждена Ed25519."
            persistP2PUiState()
            (application as? McApplication)?.ensureUtRuntimeStarted(profileContext)?.let { runtime ->
                sendPendingStatusReceiptsViaP2P(runtime, frame.sender, McUtNodeIdentity.fromPublicKey(pinned))
            }
            logger.info("P2P_HANDSHAKE_SUCCEEDED transport=UDP role=initiator session=" + sessionId + " peer=" + frame.sender)
            return true
        }
        return synchronized(p2pIncomingMessageLock) {
        if (frame.kind == "disconnect") {
            return@synchronized try {
                val own = accountEmail.ifBlank { repo.myEmail() }.trim().lowercase(Locale.ROOT)
                require(frame.recipient.equals(own, true))
                val command = JSONObject(String(frame.payload, Charsets.UTF_8))
                require(command.optString("kind") == "disconnect" && command.optString("sessionId") == frame.sessionId)
                lifecycleScope.launch {
                    delay(350L) // allow the encrypted ACK to leave the listener before closing it
                    p2pIdleMonitorJob?.cancel()
                    pendingP2PInBandResponses.remove(frame.sender.trim().lowercase(Locale.ROOT))
                    pendingP2PInBandControls.remove(frame.sender.trim().lowercase(Locale.ROOT))
                    McP2PRuntime.cancelMonitor(profileContext, frame.sessionId)
                    p2pDiagnostics.clearDirectDataChannel(frame.sessionId)
                    p2pPeerPath = null
                    p2pUiStage = "disconnected"
                    p2pUiStatus = "Собеседник завершил P2P-сессию по прямому каналу."
                    persistP2PUiState()
                    logger.info("P2P_DISCONNECT_RECEIVED_OVER_DATA_CHANNEL session=" + frame.sessionId)
                }
                true
            } catch (e: Exception) {
                logger.warn("P2P_DISCONNECT_FRAME_REJECTED session=" + frame.sessionId + " reason=" + e.javaClass.simpleName)
                false
            }
        }
        if (frame.kind != "message") return@synchronized false
        try {
            val own = accountEmail.ifBlank { repo.myEmail() }.trim().lowercase(Locale.ROOT)
            require(frame.recipient.equals(own, true))
            require(frame.chatId == canonicalP2PChatId(frame.sender, frame.recipient))
            val payload = JSONObject(String(frame.payload, Charsets.UTF_8))
            require(payload.optString("protocol") == "MC-P2P-MESSAGE" && payload.optInt("version") == 1)
            val messageId = payload.optString("messageId")
            require(messageId == frame.messageId && messageId.isNotBlank())
            val body = payload.optString("text")
            require(body.isNotBlank() && body.toByteArray(Charsets.UTF_8).size <= McP2PFrameCodec.MAX_PAYLOAD_BYTES)
            val timestamp = payload.optLong("timestamp", 0L)
            val sequence = payload.optLong("messageSequence", 0L)
            val version = payload.optLong("messageVersion", 0L)
            require(timestamp > 0L && sequence > 0L && version == 1L)
            val current = repo.chats()
            val chat = current.firstOrNull { it.email.equals(frame.sender, true) } ?: McChat(frame.sender)
            val existing = chat.messages.firstOrNull {
                it.protocolMessageId == messageId && it.version == version && it.sender.equals(frame.sender, true)
            }
            if (existing != null) return@synchronized existing.text == body
            require(chat.messages.none { it.protocolMessageId == messageId && it.sender.equals(frame.sender, true) }) {
                "P2P message id collision"
            }
            val incoming = McMessage(
                id = "p2p:" + messageId, chatId = frame.sender, sender = frame.sender, recipient = own,
                text = body, timestamp = timestamp, incoming = true, state = DeliveryState.DELIVERED,
                sequence = sequence, version = version, transport = "p2p", protocolMessageId = messageId,
                senderPublicKey = verified.senderPublicKey
            )
            val updated = current.filterNot { it.email.equals(frame.sender, true) } +
                chat.copy(messages = repo.orderedMessages(chat.messages + incoming))
            repo.save(updated)
            runOnUiThread { chats = repo.chats() }
            logger.info("P2P_CHAT_MESSAGE_PERSISTED session=" + frame.sessionId + " messageId=" + messageId)
            true
        } catch (e: Exception) {
            logger.error("P2P_CHAT_MESSAGE_REJECTED messageId=" + frame.messageId + " reason=" + e.javaClass.simpleName)
            false
        }
        }
    }

    private fun registerP2PPeerProbeHandler(
        sessionId: String,
        peer: String,
        advertisedCandidates: McP2PDiagnostics.Candidates,
        allowObservedSessionSource: Boolean = false
    ) {
        val pinned = identity.trustedPeerPublicKey(peer) ?: return
        val expectedAddresses = listOf(advertisedCandidates.ipv4, advertisedCandidates.ipv6)
            .filter { it.isNotBlank() }
            .mapNotNull { value -> runCatching { InetAddress.getByName(value) }.getOrNull() }
        p2pDiagnostics.registerPeerProbeHandler(sessionId) { source ->
            // The UDP source port may differ under NAT, but its address must match
            // an address advertised in the signed/authenticated Gmail invitation.
            if (!allowObservedSessionSource && expectedAddresses.none { it == source.address }) {
                logger.warn("P2P_PEER_PROBE_SOURCE_REJECTED session=$sessionId peer=$peer source=$source reason=address_not_advertised")
                return@registerPeerProbeHandler
            }
            if (allowObservedSessionSource && p2pUiSessionId != sessionId) {
                logger.warn("P2P_PEER_PROBE_SOURCE_REJECTED session=$sessionId peer=$peer source=$source reason=stale_local_session")
                return@registerPeerProbeHandler
            }
            if (p2pPeerPath?.sessionId == sessionId) return@registerPeerProbeHandler
            val method = if (source.address is java.net.Inet6Address) "IPv6/UDP" else "IPv4/UDP"
            val backups = udpEndpointsForCandidates(advertisedCandidates).filterNot { it == source }
            p2pPeerPath = P2PPeerPath(sessionId, peer.trim().lowercase(Locale.ROOT), source, method, backups)
            configureP2PDataChannel(sessionId, peer, source, pinned, backups)
            logger.info("P2P_PEER_UDP_SOURCE_OBSERVED session=$sessionId peer=$peer endpoint=$source channelPrepared=true")
        }
        logger.info("P2P_PEER_PROBE_HANDLER_REGISTERED session=$sessionId peer=$peer")
    }

    private fun registerP2PCandidateSignalHandler(sessionId: String, peer: String) {
        val own = accountEmail.ifBlank { repo.myEmail() }.trim().lowercase(Locale.ROOT)
        val remote = peer.trim().lowercase(Locale.ROOT)
        val pinned = identity.trustedPeerPublicKey(remote) ?: run {
            logger.warn("P2P_CANDIDATE_SIGNAL_HANDLER_NOT_REGISTERED session=$sessionId reason=peer_key_not_pinned")
            return
        }
        p2pDiagnostics.registerCandidateSignalHandler(sessionId) { wire, source ->
            val verified = McP2PCandidateSignalCodec.verify(
                wire, sessionId, remote, own, pinned
            )
            if (p2pDiagnostics.hasDirectDataChannel(sessionId)) {
                p2pDiagnostics.updateDirectDataChannelBackups(sessionId, udpEndpointsForCandidates(verified.candidates))
                logger.info("P2P_CANDIDATE_SIGNAL_IGNORED_ALREADY_CONNECTED session=$sessionId peer=$remote")
                return@registerCandidateSignalHandler
            }
            val nonceKey = "$sessionId:${verified.nonce}"
            if (!p2pCandidateSignalNonces.add(nonceKey)) {
                logger.info("P2P_CANDIDATE_SIGNAL_DUPLICATE session=$sessionId peer=$remote source=$source")
                return@registerCandidateSignalHandler
            }
            if (!p2pReverseProbeSessions.add(sessionId)) {
                logger.info("P2P_CANDIDATE_SIGNAL_ALREADY_PROBING session=$sessionId peer=$remote")
                return@registerCandidateSignalHandler
            }
            logger.info("P2P_CANDIDATE_SIGNAL_VERIFIED session=$sessionId peer=$remote source=$source candidates=${verified.candidates.toJson()}")
            lifecycleScope.launch {
                try {
                    // Give the responder's already-running B->A probes priority.
                    delay(1_200L)
                    if (p2pPeerPath?.sessionId == sessionId || p2pDiagnostics.hasDirectDataChannel(sessionId)) {
                        logger.info("P2P_REVERSE_PROBES_SKIPPED session=$sessionId reason=peer_initiated_path_observed")
                        p2pReverseProbeSessions.remove(sessionId)
                        return@launch
                    }
                    runInitiatorCandidateProbes(sessionId, remote, verified.candidates, "udp_candidate_signal")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    p2pReverseProbeSessions.remove(sessionId)
                    logger.error("P2P_CANDIDATE_REVERSE_PROBE_FAILED session=$sessionId reason=${error.javaClass.simpleName}")
                }
            }
        }
        logger.info("P2P_CANDIDATE_SIGNAL_HANDLER_REGISTERED session=$sessionId peer=$remote")
    }

    private suspend fun runInitiatorCandidateProbes(
        sessionId: String,
        peer: String,
        peerCandidates: McP2PDiagnostics.Candidates,
        source: String
    ) {
        if (p2pPeerPath?.sessionId == sessionId || p2pDiagnostics.hasDirectDataChannel(sessionId)) {
            logger.info("P2P_REVERSE_PROBES_SKIPPED session=$sessionId reason=peer_initiated_path_observed")
            p2pReverseProbeSessions.remove(sessionId)
            return
        }
        if (p2pUiSessionId != sessionId || !p2pUiPeer.equals(peer, true)) {
            p2pReverseProbeSessions.remove(sessionId)
            logger.info("P2P_CANDIDATE_REVERSE_PROBE_IGNORED_STALE session=$sessionId peer=$peer")
            return
        }
        p2pRemoteCandidates = peerCandidates
        p2pDiagnostics.updateDirectDataChannelBackups(sessionId, udpEndpointsForCandidates(peerCandidates))
        p2pUiStage = "probing"
        p2pUiStatus = "Получены и проверены UDP-кандидаты. Запускаем обратные пробы без ожидания Gmail."
        persistP2PUiState()
        p2pLastProbeAtMs = System.currentTimeMillis()
        val startedAt = System.currentTimeMillis()
        logger.info("P2P_REVERSE_PROBES_BEGIN session=$sessionId source=$source candidates=${peerCandidates.toJson()}")
        val results = p2pDiagnostics.testPeer(sessionId, peerCandidates, "initiator", diagnostics.installationId)
        results.forEachIndexed { index, result ->
            logger.info("P2P_REVERSE_PROBE_RESULT session=$sessionId index=${index + 1} method=${result.method} endpoint=${result.endpoint} success=${result.success} rttMs=${result.rttMs ?: -1} reason=${result.reason}")
        }
        val successful = results.filter { it.success }
        logger.info("P2P_REVERSE_PROBES_END session=$sessionId success=${successful.size}/${results.size} durationMs=${System.currentTimeMillis() - startedAt}")
        p2pResults = results.joinToString("\n") { it.asLine() }.ifBlank { "Нет кандидатов для прямой проверки" }
        val udpSelected = successful.firstOrNull { it.method.endsWith("/UDP") }
        val selected = udpSelected ?: successful.firstOrNull()
        if (udpSelected != null) {
            val endpoint = udpSelected.peerObservedEndpoint ?: udpEndpointFor(udpSelected.method, peerCandidates)
            if (endpoint != null) {
                val backups = successful.mapNotNull { it.peerObservedEndpoint ?: udpEndpointFor(it.method, peerCandidates) }
                    .filterNot { it == endpoint }.distinct()
                p2pPeerPath = P2PPeerPath(sessionId, peer, endpoint, udpSelected.method, backups)
                logger.info("P2P_REVERSE_PATH_SELECTED session=$sessionId endpoint=$endpoint backups=${backups.size}")
            }
        }
        if (selected != null && udpSelected != null) {
            p2pUiTransport = selected.method
            p2pUiRttMs = selected.rttMs
            p2pUiPacketsSent = selected.packetsSent
            p2pUiPacketsReceived = selected.packetsAcked
            p2pUiLostPackets = (selected.packetsSent - selected.packetsAcked).coerceAtLeast(0)
            p2pStatus = "Обратный прямой путь подтверждён: ${selected.method}"
            launchP2PStabilityMonitor(sessionId, peerCandidates, selected.method, "initiator", selectedP2PMonitorEndpoint(sessionId, selected))
            beginP2PHandshake(sessionId, peer)
        } else {
            p2pStatus = "Обратный прямой путь не подтверждён. Ожидаем резервный Gmail-ответ."
            p2pReverseProbeSessions.remove(sessionId)
            logger.warn("P2P_REVERSE_PATH_NOT_CONFIRMED session=$sessionId source=$source")
        }
    }

    private suspend fun beginP2PHandshake(sessionId: String, peer: String) {
        val path = p2pPeerPath?.takeIf { it.sessionId == sessionId && it.peerEmail.equals(peer, true) }
            ?: throw IllegalStateException("Нет проверенного UDP endpoint для handshake")
        val pinned = identity.trustedPeerPublicKey(peer)
            ?: throw IllegalStateException("Нет закреплённого ключа собеседника")
        val startedAt = System.nanoTime()
        val state = McP2PHandshake.createOffer(identity.keyPair(), sessionId, accountEmail.ifBlank { repo.myEmail() }, peer)
        check(pendingP2PHandshakes.putIfAbsent(sessionId, state) == null) { "Handshake уже запущен для этой сессии" }
        val envelope = JSONObject().put("sessionId", sessionId)
            .put("offer", McP2PHandshakeCodec.encodeOffer(state.offer))
        try {
            configureP2PDataChannel(sessionId, peer, path.endpoint, pinned, path.backupEndpoints)
            p2pUiStage = "handshaking"
            p2pUiStatus = "Прямой UDP-путь найден. Выполняем Ed25519 handshake непосредственно по UDP."
            persistP2PUiState()
            logger.info("P2P_HANDSHAKE_UDP_STARTED session=$sessionId peer=$peer endpoint=${path.endpoint}")
            val accepted = p2pDiagnostics.sendDirectDataFrame(
                sessionId, "handshake_offer", UUID.randomUUID().toString(),
                envelope.toString().toByteArray(Charsets.UTF_8)
            )
            require(accepted && p2pDiagnostics.hasDirectDataChannel(sessionId)) {
                "Не получено подтверждение прямого UDP handshake"
            }
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
            logger.info("P2P_HANDSHAKE_UDP_COMPLETED session=$sessionId peer=$peer durationMs=$elapsedMs")
        } catch (e: Exception) {
            pendingP2PHandshakes.remove(sessionId, state)
            if (!p2pDiagnostics.hasDirectDataChannel(sessionId)) {
                p2pUiStage = "failed"
                p2pUiStatus = "Прямой UDP handshake не завершён: " + (e.message ?: e.javaClass.simpleName)
                persistP2PUiState()
            }
            throw e
        }
    }

    private suspend fun handleP2PHandshakeOffer(parsed: McProtocol.Parsed) {
        val envelope = JSONObject(parsed.text)
        val sessionId = envelope.optString("sessionId")
        require(sessionId.isNotBlank() && sessionId == p2pUiSessionId)
        require(parsed.sender.equals(p2pUiPeer, true))
        require(parsed.recipient.equals(accountEmail.ifBlank { repo.myEmail() }, true))
        val path = p2pPeerPath?.takeIf { it.sessionId == sessionId && it.peerEmail.equals(parsed.sender, true) }
            ?: throw IllegalStateException("Для handshake нет подтверждённого UDP endpoint")
        val offer = McP2PHandshakeCodec.decodeOffer(envelope.optString("offer"))
        require(offer.sessionId == sessionId && offer.initiator.equals(parsed.sender, true) &&
            offer.responder.equals(parsed.recipient, true))
        val pinned = identity.trustedPeerPublicKey(parsed.sender)
            ?: throw IllegalStateException("Ключ инициатора не закреплён")
        val responder = McP2PHandshake.acceptOffer(offer, pinned, identity.keyPair())
        if (!McP2PSessionStore(this, profileContext).claimHandshakeOffer(sessionId, parsed.sender, offer.nonce)) {
            throw IllegalStateException("Повторный P2P handshake offer отклонён")
        }
        try {
            configureP2PDataChannel(sessionId, parsed.sender, path.endpoint, pinned, path.backupEndpoints)
            val responseEnvelope = JSONObject().put("sessionId", sessionId)
                .put("response", McP2PHandshakeCodec.encodeResponse(responder.response))
            val responseSent = p2pDiagnostics.sendDirectDataFrame(
                sessionId, "handshake_response", UUID.randomUUID().toString(),
                responseEnvelope.toString().toByteArray(Charsets.UTF_8)
            )
            require(responseSent && p2pDiagnostics.hasDirectDataChannel(sessionId)) {
                "Ответ Ed25519 handshake не доставлен по прямому UDP-каналу"
            }
            p2pDiagnostics.markDirectDataChannelAuthenticated(sessionId)
            p2pUiStage = "connected"
            p2pUiStatus = "P2P-канал аутентифицирован ключами Ed25519. Текст передаётся открыто."
            persistP2PUiState()
            logger.info("P2P_HANDSHAKE_SUCCEEDED role=responder session=" + sessionId + " peer=" + parsed.sender)
        } catch (e: Exception) {
            p2pDiagnostics.clearDirectDataChannel(sessionId)
            throw e
        }
    }

    private suspend fun handleP2PHandshakeResponse(parsed: McProtocol.Parsed) {
        val envelope = JSONObject(parsed.text)
        val sessionId = envelope.optString("sessionId")
        val state = pendingP2PHandshakes[sessionId]
            ?: throw IllegalStateException("Нет ожидающего handshake offer для ответа")
        require(sessionId == p2pUiSessionId && parsed.sender.equals(state.offer.responder, true))
        require(parsed.recipient.equals(state.offer.initiator, true))
        val path = p2pPeerPath?.takeIf { it.sessionId == sessionId && it.peerEmail.equals(parsed.sender, true) }
            ?: throw IllegalStateException("Проверенный UDP endpoint потерян")
        val pinned = identity.trustedPeerPublicKey(parsed.sender)
            ?: throw IllegalStateException("Ключ ответчика не закреплён")
        val response = McP2PHandshakeCodec.decodeResponse(envelope.optString("response"))
        McP2PHandshake.finishInitiator(state, response, pinned)
        try {
            configureP2PDataChannel(sessionId, parsed.sender, path.endpoint, pinned, path.backupEndpoints)
            pendingP2PHandshakes.remove(sessionId, state)
            p2pDiagnostics.markDirectDataChannelAuthenticated(sessionId)
            p2pUiStage = "connected"
            p2pUiStatus = "P2P-канал аутентифицирован ключами Ed25519. Текст передаётся открыто."
            persistP2PUiState()
            logger.info("P2P_HANDSHAKE_SUCCEEDED role=initiator session=" + sessionId + " peer=" + parsed.sender)
        } catch (e: Exception) {
            p2pDiagnostics.clearDirectDataChannel(sessionId)
            throw e
        }
    }

    private fun startP2PTest(peerEmail: String) {
        p2pPeerPath = null
        pendingP2PHandshakes.clear()
        completedP2PHandshakeResponses.clear()
        val peer = peerEmail.trim().lowercase()
        if (p2pUiPeer.equals(peer, true) && p2pUiSessionId.isNotBlank() && McP2PConnectionStatePolicy.isActive(p2pUiStage)) { disconnectP2P(peer); return }
        if (p2pUiStage == "disconnecting") return
        if (!peer.contains("@") || peer.length > 254) {
            p2pStatus = "Укажите корректный адрес MC-собеседника"
            return
        }
        if (repo.chats().none { it.email.equals(peer, true) }) {
            p2pStatus = "Сначала добавьте собеседника в список чатов MC"
            return
        }
        if (token == null) {
            p2pStatus = "Сначала подключите Gmail"
            return
        }
        if (!ensureP2PPeerTrusted(peer)) return
        if (activeP2PTest != null) {
            p2pStatus = "Тест P2P уже выполняется"
            return
        }
        lifecycleScope.launch {
            try {
                p2pPeerEmail = peer
                p2pResults = ""
                p2pRemoteReport = ""
                p2pStatus = "Обновляем сетевые параметры и запускаем P2P-порты..."
                val sessionId = UUID.randomUUID().toString()
                p2pUiSessionId = sessionId
                p2pUiPeer = peer
                p2pUiRole = "initiator"
                p2pUiStage = "preparing"
                p2pUiStatus = "Подготавливаем сетевые интерфейсы и P2P-сокеты"
                p2pUiStartedAt = System.currentTimeMillis()
                p2pUiTransport = ""
                p2pUiRttMs = null
                p2pUiPacketsSent = 0
                p2pUiPacketsReceived = 0
                p2pUiLostPackets = 0
                p2pUiBytesSent = 0L
                p2pUiBytesReceived = 0L
                p2pUiSendBytesPerSecond = 0L
                p2pUiReceiveBytesPerSecond = 0L
                persistP2PUiState()
                val snapshot = networkDiagnostics.refreshNow()
                val candidates = p2pDiagnostics.startListeners(snapshot, sessionId, "initiator", diagnostics.installationId)
                p2pLocalCandidates = candidates
                // Register before sending the invitation: B probes as soon as its listener is ready.
                registerP2PPeerProbeHandler(
                    sessionId, peer, McP2PDiagnostics.Candidates("", "", 0, 0, 0, 0),
                    allowObservedSessionSource = true
                )
                registerP2PCandidateSignalHandler(sessionId, peer)
                val localReport = snapshot.toReport() + "\n\n" + p2pDiagnostics.localSocketReport()
                activeP2PTest = ActiveP2PTest(sessionId, peer, System.currentTimeMillis())
                p2pDiagnostics.traceLifecycle(sessionId, "P2P_SESSION_BEGIN", "initiator", diagnostics.installationId, "started", snapshot.networkType)
                logger.info("P2P_SESSION_BEGIN role=initiator session=${sessionId} peer=${peer} installation=${diagnostics.installationId} network=${snapshot.networkType}")
                logger.info("P2P_LOCAL_REPORT_BEGIN session=${sessionId} source=initiator chars=${localReport.length}\n${localReport}\nP2P_LOCAL_REPORT_END session=${sessionId}")
                logger.info("P2P_LOCAL_CANDIDATES session=${sessionId} candidates=${candidates.toJson()}")
                logger.info("P2P_INBAND_REQUEST_READY session=${sessionId} peer=${peer} reportChars=${localReport.length} candidates=${candidates.toJson()} nextUserMessage=true")
                val wasFastPolling = repo.startFastPolling()
                repo.recordFastPollInterval(5)
                logger.info("FAST_POLL_STARTED reason=P2P_REQUEST session=${sessionId} reset=${wasFastPolling} durationSeconds=180 firstIntervalSeconds=5")
                p2pUiStage = "waiting_peer"
                p2pUiStatus = "Запрос отправлен. Часто проверяем Gmail и ожидаем ответ абонента."
                persistP2PUiState()
                restartAutoSyncLoop()
                McSyncScheduler.scheduleNext(applicationContext, profileContext, replace = true)
                p2pStatus = "Запрос отправлен. Ожидаем автоматический ответ второго телефона..."
                lifecycleScope.launch {
                    // A request may take up to 5 minutes to reach the peer, and its
                    // response has its own 5-minute freshness window. Keep the
                    // matching initiator session alive for that full protocol window.
                    delay(600_000L)
                    if (activeP2PTest?.sessionId == sessionId) {
                        activeP2PTest = null
                        p2pStatus = "Истекло 10 минут ожидания ответного сетевого отчёта. Запустите тест повторно."
                        logger.warn("P2P_TEST_TIMEOUT session=" + sessionId + " peer=" + peer + " reason=protocol_response_window_expired maxWaitMs=600000")
                    }
                }
                logger.info("P2P_TEST_STARTED session=" + sessionId + " peer=" + peer + " candidates=" + candidates.toJson())
            } catch (e: Exception) {
                activeP2PTest = null
                p2pUiStage = "failed"
                p2pUiStatus = "Не удалось начать тест: " + (e.message ?: e.javaClass.simpleName)
                p2pStatus = p2pUiStatus
                logger.error("P2P_TEST_START_FAILED: " + e.javaClass.simpleName + ": " + e.message.orEmpty().take(240))
            }
        }
    }

    private fun disconnectP2P(peerEmail: String) {
        val sessionId = p2pUiSessionId
        val peer = peerEmail.trim().lowercase()
        if (sessionId.isBlank() || !p2pUiPeer.equals(peer, true)) return
        p2pUiStage = "disconnecting"
        p2pUiStatus = "Завершаем P2P-сессию и уведомляем собеседника…"
        persistP2PUiState()
        logger.info("P2P_DISCONNECT_REQUESTED session=$sessionId peer=$peer source=network_monitor_stop")
        p2pIdleMonitorJob?.cancel()
        pendingP2PInBandResponses.remove(peer)
        pendingP2PInBandControls.remove(peer)
        lifecycleScope.launch {
            try {
                val payload = JSONObject().put("kind", "disconnect").put("sessionId", sessionId).put("createdAt", System.currentTimeMillis())
                val directDisconnectSent = if (p2pDiagnostics.hasDirectDataChannel(sessionId)) {
                    p2pDiagnostics.sendDirectDataFrame(
                        sessionId, "disconnect", UUID.randomUUID().toString(), payload.toString().toByteArray(Charsets.UTF_8)
                    )
                } else false
                if (directDisconnectSent) {
                    logger.info("P2P_DISCONNECT_COMMAND_SENT_OVER_DATA_CHANNEL session=" + sessionId + " peer=" + peer)
                } else {
                    sendP2PEvent(peer, payload.toString(), "p2p_disconnect")
                    logger.info("P2P_DISCONNECT_COMMAND_SENT_OVER_GMAIL_SIGNALING session=" + sessionId + " peer=" + peer)
                }
                McP2PRuntime.cancelMonitor(profileContext, sessionId)
                p2pDiagnostics.clearDirectDataChannel(sessionId)
                p2pLocalCandidates = null
                p2pRemoteCandidates = null
                pendingP2PHandshakes.remove(sessionId)
                p2pPeerPath = null
                activeP2PTest = null
                p2pUiStage = "disconnected"
                p2pUiStatus = "P2P-сессия завершена. Следующее исходящее сообщение запустит новое соединение."
                persistP2PUiState()
                logger.info("P2P_SESSION_DISCONNECTED session=$sessionId peer=$peer local=true notificationSent=true")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                McP2PRuntime.cancelMonitor(profileContext, sessionId); p2pDiagnostics.clearDirectDataChannel(sessionId)
                p2pLocalCandidates = null; p2pRemoteCandidates = null
                pendingP2PHandshakes.remove(sessionId); p2pPeerPath = null; activeP2PTest = null
                p2pUiStage = "disconnected"
                p2pUiStatus = "Локальный канал закрыт; уведомление собеседнику не отправлено: " + (e.message ?: e.javaClass.simpleName)
                persistP2PUiState()
                logger.warn("P2P_DISCONNECT_NOTIFY_FAILED session=$sessionId reason=${e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun handleP2PDisconnect(parsed: McProtocol.Parsed) {
        val payload = JSONObject(parsed.text)
        val sessionId = payload.optString("sessionId")
        require(payload.optString("kind") == "disconnect") { "Неверный тип P2P disconnect" }
        require(sessionId.isNotBlank() && sessionId == p2pUiSessionId) { "P2P disconnect относится к другой сессии" }
        require(parsed.sender.equals(p2pUiPeer, true)) { "P2P disconnect пришёл не от собеседника текущей сессии" }
        p2pIdleMonitorJob?.cancel()
        pendingP2PInBandResponses.remove(parsed.sender.trim().lowercase(Locale.ROOT))
        pendingP2PInBandControls.remove(parsed.sender.trim().lowercase(Locale.ROOT))
        McP2PRuntime.cancelMonitor(profileContext, sessionId); p2pDiagnostics.clearDirectDataChannel(sessionId)
        p2pDiagnostics.stopListeners()
        p2pLocalCandidates = null; p2pRemoteCandidates = null
        pendingP2PHandshakes.remove(sessionId); p2pPeerPath = null; activeP2PTest = null
        p2pUiStage = "disconnected"
        p2pUiStatus = "Собеседник завершил P2P-сессию. Следующее исходящее сообщение запустит новое соединение."
        persistP2PUiState()
        logger.info("P2P_SESSION_DISCONNECTED session=$sessionId peer=${parsed.sender} local=false remote=true")
    }

    private fun rememberP2PRequest(sessionId: String): Boolean =
        McP2PSessionStore(this, profileContext).claimRequest(sessionId, "foreground")

    private suspend fun handleP2PReportRequest(parsed: McProtocol.Parsed) {
        val payload = JSONObject(parsed.text)
        val sessionId = payload.optString("sessionId")
        val createdAt = payload.optLong("createdAt", 0L)
        require(payload.optString("kind") == "request") { "Неверный тип запроса сетевого отчёта" }
        require(runCatching { UUID.fromString(sessionId) }.isSuccess) { "Некорректный ID P2P-сессии" }
        require(createdAt > 0L && System.currentTimeMillis() - createdAt in 0L..300_000L) { "Запрос P2P устарел" }
        require(!parsed.sender.equals(parsed.recipient, true)) { "Запрос не может быть адресован самому себе" }
        require(parsed.recipient.equals(accountEmail.ifBlank { repo.myEmail() }, true)) { "Запрос адресован другому аккаунту" }
        val requestReport = payload.optString("report")
        val requestCandidates = McP2PDiagnostics.Candidates.fromJson(payload.optJSONObject("candidates") ?: JSONObject())
        val previousRemoteCandidateJson = p2pRemoteCandidates?.toJson()?.toString()
        val remoteCandidatesChanged = previousRemoteCandidateJson != requestCandidates.toJson().toString()
        val existingSessionId = p2pUiSessionId
        val competingLocalInitiator = p2pUiPeer.equals(parsed.sender, true) &&
            existingSessionId.isNotBlank() && existingSessionId != sessionId &&
            (activeP2PTest?.sessionId == existingSessionId || p2pUiStage in setOf("preparing", "waiting_peer")) &&
            !p2pDiagnostics.hasDirectDataChannel(existingSessionId)
        if (competingLocalInitiator) {
            val localEmail = accountEmail.ifBlank { repo.myEmail() }
            if (McP2PSessionCollisionPolicy.shouldKeepLocalInitiator(localEmail, parsed.sender)) {
                logger.warn("P2P_SIMULTANEOUS_INITIATION_COLLISION localSession=$existingSessionId remoteSession=$sessionId peer=${parsed.sender} action=keep_local_initiator")
                return
            }
            p2pIdleMonitorJob?.cancel()
            McP2PRuntime.cancelMonitor(profileContext, existingSessionId)
            p2pDiagnostics.clearDirectDataChannel(existingSessionId)
            pendingP2PHandshakes.remove(existingSessionId)
            p2pPeerPath = null
            activeP2PTest = null
            p2pLocalCandidates = null
            p2pRemoteCandidates = null
            pendingP2PInBandResponses.remove(parsed.sender.trim().lowercase(Locale.ROOT))
            pendingP2PInBandControls.remove(parsed.sender.trim().lowercase(Locale.ROOT))
            p2pLastProbeAtMs = 0L
            p2pUiStage = "disconnected"
            logger.warn("P2P_SIMULTANEOUS_INITIATION_COLLISION localSession=$existingSessionId remoteSession=$sessionId peer=${parsed.sender} action=accept_remote_initiator")
        }
        p2pRemoteCandidates = requestCandidates
        p2pLastUserMessageAtMs = System.currentTimeMillis()
        p2pRemoteReport = requestReport
        if (p2pUiPeer.equals(parsed.sender, true) && existingSessionId.isNotBlank() &&
            existingSessionId != sessionId && p2pDiagnostics.hasDirectDataChannel(existingSessionId)
        ) {
            p2pIdleMonitorJob?.cancel()
            McP2PRuntime.cancelMonitor(profileContext, existingSessionId)
            p2pDiagnostics.clearDirectDataChannel(existingSessionId)
            pendingP2PHandshakes.remove(existingSessionId)
            p2pPeerPath = null
            activeP2PTest = null
            p2pLocalCandidates = null
            pendingP2PInBandResponses.remove(parsed.sender.trim().lowercase(Locale.ROOT))
            pendingP2PInBandControls.remove(parsed.sender.trim().lowercase(Locale.ROOT))
            p2pLastProbeAtMs = 0L
            p2pUiStage = "disconnected"
            logger.warn("P2P_NEW_SESSION_REPLACES_STALE_PEER_SESSION oldSession=$existingSessionId newSession=$sessionId peer=${parsed.sender}")
        }
        if (p2pUiPeer.equals(parsed.sender, true) && p2pUiSessionId == sessionId &&
            p2pDiagnostics.hasDirectDataChannel(sessionId)
        ) {
            p2pDiagnostics.updateDirectDataChannelBackups(
                sessionId, udpEndpointsForCandidates(requestCandidates)
            )
            logger.info("P2P_INBAND_REQUEST_IGNORED_ALREADY_CONNECTED session=$sessionId peer=${parsed.sender} parametersUpdated=true")
            return
        }
        val firstRequest = rememberP2PRequest(sessionId)
        if (!firstRequest) {
            // A duplicate must never start another 90-second punch attempt.
            // Refresh endpoints only; the original session owner continues its probe.
            if (p2pUiPeer.equals(parsed.sender, true) && p2pUiSessionId == sessionId) {
                p2pDiagnostics.updateDirectDataChannelBackups(
                    sessionId, udpEndpointsForCandidates(requestCandidates)
                )
            }
            logger.info("P2P_DUPLICATE_REQUEST_IGNORED session=$sessionId peer=${parsed.sender} candidatesChanged=$remoteCandidatesChanged")
            return
        }
        logger.info("P2P_REMOTE_CANDIDATES session=$sessionId source=initiator candidates=$requestCandidates")
        p2pDiagnostics.traceLifecycle(sessionId, "P2P_SESSION_BEGIN", "responder", diagnostics.installationId, "request_accepted", "requestAgeMs=" + (System.currentTimeMillis() - createdAt))
        logger.info("P2P_SESSION_BEGIN role=responder session=${sessionId} peer=${parsed.sender} requestAgeMs=${System.currentTimeMillis() - createdAt} requestReportChars=${requestReport.length}")
        logger.info("P2P_REMOTE_REPORT_BEGIN session=${sessionId} source=initiator chars=${requestReport.length}\n${requestReport}\nP2P_REMOTE_REPORT_END session=${sessionId}")
        p2pPeerEmail = parsed.sender.trim().lowercase()
        activeP2PTest = ActiveP2PTest(sessionId, parsed.sender, System.currentTimeMillis())
        p2pUiSessionId = sessionId
        p2pUiPeer = parsed.sender.trim().lowercase()
        startP2PIdleMonitor(parsed.sender, sessionId)
        p2pUiRole = "responder"
        p2pUiStage = "request_received"
        p2pUiStatus = "Получен запрос от абонента. Подготавливаем ответ и сетевые кандидаты."
        p2pUiStartedAt = System.currentTimeMillis()
        persistP2PUiState()
        p2pUiTransport = ""
        p2pUiRttMs = null
        p2pUiPacketsSent = 0
        p2pUiPacketsReceived = 0
        p2pUiLostPackets = 0
        p2pStatus = "Получен запрос от " + parsed.sender + ". Формируем ответный сетевой отчёт..."
        val snapshot = networkDiagnostics.refreshNow()
        val responderProbeResult = CompletableDeferred<List<McP2PDiagnostics.ProbeResult>>()
        val candidates = p2pDiagnostics.startListeners(
            snapshot, sessionId, "responder", diagnostics.installationId,
            onListenersReady = {
                lifecycleScope.launch {
                    try {
                        p2pUiStage = "probing"
                        p2pUiStatus = "UDP listener готов. Начинаем пробы параллельно со сбором STUN-кандидатов."
                        p2pLastProbeAtMs = System.currentTimeMillis()
                        logger.info("P2P_RESPONDER_PROBES_BEGIN_EARLY session=" + sessionId)
                        responderProbeResult.complete(
                            p2pDiagnostics.testPeer(sessionId, requestCandidates, "responder", diagnostics.installationId)
                        )
                    } catch (error: Exception) {
                        responderProbeResult.completeExceptionally(error)
                    }
                }
            }
        )
        p2pLocalCandidates = candidates
        registerP2PPeerProbeHandler(sessionId, parsed.sender, requestCandidates)
        val localReport = snapshot.toReport() + "\n\n" + p2pDiagnostics.localSocketReport()
        logger.info("P2P_LOCAL_REPORT_BEGIN session=${sessionId} source=responder chars=${localReport.length}\n${localReport}\nP2P_LOCAL_REPORT_END session=${sessionId}")
        logger.info("P2P_LOCAL_CANDIDATES session=${sessionId} candidates=${candidates.toJson()}")
        val response = JSONObject()
            .put("kind", "response")
            .put("sessionId", sessionId)
            .put("createdAt", System.currentTimeMillis())
            .put("report", localReport)
            .put("candidates", candidates.toJson())
        logger.info("P2P_REPORT_RESPONSE_PREPARED session=${sessionId} peer=${parsed.sender} reportChars=${localReport.length} candidates=${candidates.toJson()}")
        p2pUiStage = "responding"
        p2pUiStatus = "Кандидаты собраны. Передаём их по UDP; Gmail-ответ будет отправлен только при необходимости."
        persistP2PUiState()
        val ownEmail = accountEmail.ifBlank { repo.myEmail() }
        val candidateSignalSentAtMs = System.currentTimeMillis()
        val candidateSignalDelivery = CompletableDeferred<Boolean>()
        lifecycleScope.launch(Dispatchers.IO) {
            val acknowledged = runCatching {
                val wire = McP2PCandidateSignalCodec.encode(
                    sessionId, ownEmail, parsed.sender, candidates, System.currentTimeMillis(), identity.keyPair()
                )
                p2pDiagnostics.sendCandidateSignal(sessionId, requestCandidates, wire)
            }.onFailure { error ->
                logger.warn("P2P_CANDIDATE_SIGNAL_SEND_FAILED session=$sessionId reason=${error.javaClass.simpleName}")
            }.getOrDefault(false)
            candidateSignalDelivery.complete(acknowledged)
            logger.info("P2P_CANDIDATE_SIGNAL_DELIVERY session=$sessionId acknowledged=$acknowledged")
        }

        // Gmail fallback and responder hole-punching have independent lifecycles.
        // Do not move fallback back below responderProbeResult.await(): that await can consume the full punch window.
        // A definitive candidate-signal failure must not wait for the 15-second UDP probes.
        lifecycleScope.launch {
            val candidateSignalAcknowledged = candidateSignalDelivery.await()
            logger.info(
                "P2P_CANDIDATE_SIGNAL_FALLBACK_TRIGGER session=$sessionId acknowledged=$candidateSignalAcknowledged " +
                    "probeState=${if (responderProbeResult.isCompleted) "COMPLETED" else "RUNNING"}"
            )
            try {
                sendP2PFallbackIfNeeded(
                    sessionId,
                    parsed.sender,
                    response.toString(),
                    candidateSignalAcknowledged,
                    candidateSignalSentAtMs,
                    responderProbeResult
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                logger.error("P2P_GMAIL_FALLBACK_FAILED session=$sessionId reason=${error.javaClass.simpleName}")
            }
        }

        // Keep the 15-second UDP punch running even when Gmail fallback starts.
        lifecycleScope.launch {
            try {
                p2pUiStage = "probing"
                p2pUiStatus = "Ответ отправлен. Проверяем прямые UDP/TCP-кандидаты второго устройства."
                persistP2PUiState()
                val responderProbeStartedAt = p2pLastProbeAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                logger.info("P2P_RESPONDER_PROBES_AWAIT session=$sessionId candidates=" + requestCandidates.toJson())
                val responderResults = responderProbeResult.await()
                responderResults.forEachIndexed { index, result ->
                    logger.info("P2P_RESPONDER_PROBE_RESULT session=$sessionId index=${index + 1}" +
                        " method=${result.method} endpoint=${result.endpoint} success=${result.success}" +
                        " rttMs=${result.rttMs ?: -1} reason=${result.reason}")
                }
                logger.info("P2P_RESPONDER_PROBES_END session=$sessionId count=${responderResults.size}" +
                    " durationMs=${System.currentTimeMillis() - responderProbeStartedAt}")
                val responderSuccessful = responderResults.filter { it.success }
                p2pStatus = if (responderSuccessful.isNotEmpty()) {
                    "Ответчик подтвердил прямой путь: " + responderSuccessful.joinToString { it.method }
                } else {
                    "Отчёт отправлен. Ответчик не подтвердил входящий прямой путь."
                }
                logger.info("P2P_RESPONDER_TEST_FINISHED session=$sessionId success=" +
                    responderSuccessful.size + "/${responderResults.size} result=" +
                    responderResults.joinToString("; ") { it.asLine() })
                val udpSelected = responderSuccessful.firstOrNull { it.method.endsWith("/UDP") }
                val selected = udpSelected ?: responderSuccessful.firstOrNull()
                if (udpSelected != null) {
                    val endpoint = udpSelected.peerObservedEndpoint
                        ?: udpEndpointFor(udpSelected.method, requestCandidates)
                    if (endpoint != null) {
                        val backupEndpoints = responderSuccessful
                            .mapNotNull { it.peerObservedEndpoint ?: udpEndpointFor(it.method, requestCandidates) }
                            .filterNot { it == endpoint }
                            .distinct()
                        if (p2pPeerPath?.sessionId != sessionId) {
                            p2pPeerPath = P2PPeerPath(
                                sessionId, parsed.sender.trim().lowercase(Locale.ROOT), endpoint, udpSelected.method, backupEndpoints
                            )
                            val pinned = identity.trustedPeerPublicKey(parsed.sender)
                                ?: throw IllegalStateException("Ключ инициатора не закреплён")
                            configureP2PDataChannel(sessionId, parsed.sender, endpoint, pinned, backupEndpoints)
                            logger.info("P2P_B_TO_A_PATH_SELECTED session=$sessionId peer=${parsed.sender} endpoint=$endpoint")
                            beginP2PHandshake(sessionId, parsed.sender)
                        } else {
                            p2pDiagnostics.updateDirectDataChannelBackups(sessionId, backupEndpoints)
                        }
                        logger.info("P2P_HANDSHAKE_UDP_RECEIVER_READY session=$sessionId peer=${parsed.sender} endpoint=$endpoint backups=${backupEndpoints.size}")
                    }
                }
                if (selected != null) {
                    p2pUiTransport = selected.method
                    p2pUiRttMs = selected.rttMs
                    p2pUiPacketsSent = selected.packetsSent
                    p2pUiPacketsReceived = selected.packetsAcked
                    p2pUiLostPackets = (selected.packetsSent - selected.packetsAcked).coerceAtLeast(0)
                    if (selected.method == "IPv4/UDP" || selected.method == "IPv6/UDP") {
                        launchP2PStabilityMonitor(sessionId, requestCandidates, selected.method, "responder", selectedP2PMonitorEndpoint(sessionId, selected))
                    } else {
                        p2pUiStage = "failed"
                        p2pUiStatus = "Прямой TCP-путь проверен, но защищённый P2P data-channel по TCP не реализован. Сессия не подключена."
                        logger.warn("P2P_TCP_PATH_NOT_PRODUCTION_CHANNEL session=$sessionId peer=${parsed.sender}")
                        persistP2PUiState()
                        activeP2PTest = null
                    }
                } else {
                    p2pUiStage = "failed"
                    p2pUiStatus = "Прямой путь пока не подтверждён."
                    persistP2PUiState()
                    activeP2PTest = null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                logger.error("P2P_RESPONDER_BACKGROUND_PROBE_FAILED session=$sessionId type=${error.javaClass.simpleName}")
                if (p2pUiSessionId == sessionId) {
                    p2pUiStage = "failed"
                    p2pUiStatus = "Проверка P2P прервана: " + error.javaClass.simpleName
                    persistP2PUiState()
                }
            }
        }
    }

    private suspend fun sendP2PFallbackIfNeeded(
        sessionId: String,
        peer: String,
        responsePayload: String,
        candidateSignalAcknowledged: Boolean,
        candidateSignalSentAtMs: Long,
        responderProbeResult: CompletableDeferred<List<McP2PDiagnostics.ProbeResult>>
    ) {
        // If UDP candidate delivery failed definitively, send Gmail now. If it was
        // acknowledged, preserve the existing reverse-probe window.
        val deadline = candidateSignalSentAtMs + 15_000L
        while (McP2PConditionalFallbackPolicy.shouldWaitForReverseProbe(
                candidateSignalAcknowledged,
                p2pDiagnostics.hasDirectDataChannel(sessionId),
                System.currentTimeMillis() >= deadline
            )
        ) {
            delay((deadline - System.currentTimeMillis()).coerceIn(1L, 500L))
        }

        if (!p2pFallbackSessionGate.claim(sessionId)) {
            logger.info("P2P_GMAIL_FALLBACK_SKIPPED session=$sessionId reason=duplicate_callback")
            return
        }
        if (p2pUiSessionId != sessionId) {
            logger.info("P2P_GMAIL_FALLBACK_SKIPPED session=$sessionId reason=stale_session activeSession=$p2pUiSessionId")
            return
        }
        val authenticated = p2pDiagnostics.hasDirectDataChannel(sessionId)
        if (!McP2PConditionalFallbackPolicy.shouldSendFallback(authenticated)) {
            McP2PSessionStore(this, profileContext).completeRequest(sessionId)
            logger.info("P2P_GMAIL_FALLBACK_SKIPPED session=$sessionId reason=direct_channel_authenticated probeState=${if (responderProbeResult.isCompleted) "COMPLETED" else "RUNNING"}")
            return
        }

        logger.info(
            "P2P_GMAIL_FALLBACK_START session=$sessionId peer=$peer " +
                "candidateSignalAcknowledged=$candidateSignalAcknowledged directAuthenticated=$authenticated " +
                "probeState=${if (responderProbeResult.isCompleted) "COMPLETED" else "RUNNING"}"
        )
        sendP2PEvent(peer, responsePayload, "p2p_report_response")
        McP2PSessionStore(this, profileContext).completeRequest(sessionId)
        logger.info("P2P_GMAIL_FALLBACK_SENT session=$sessionId peer=$peer candidateSignalAcknowledged=$candidateSignalAcknowledged")
    }

    private suspend fun handleP2PReportResponse(parsed: McProtocol.Parsed) {
        val active = activeP2PTest
        if (active == null) {
            logger.info("P2P_RESPONSE_IGNORED_NO_ACTIVE_SESSION messageId=" + parsed.messageId)
            return
        }
        require(parsed.sender.equals(active.peerEmail, true)) { "Ответ пришёл не от выбранного собеседника" }
        require(parsed.recipient.equals(accountEmail.ifBlank { repo.myEmail() }, true)) { "Ответ адресован другому аккаунту" }
        val payload = JSONObject(parsed.text)
        require(payload.optString("kind") == "response") { "Неверный тип ответного отчёта" }
        require(payload.optString("sessionId") == active.sessionId) { "ID сессии в отчёте не совпадает с запросом" }
        val createdAt = payload.optLong("createdAt", 0L)
        require(createdAt > 0L && System.currentTimeMillis() - createdAt in 0L..300_000L) { "Ответный отчёт устарел" }
        if (McP2PConditionalFallbackPolicy.shouldIgnoreLateFallback(
                p2pDiagnostics.hasDirectDataChannel(active.sessionId)
            )
        ) {
            logger.info("P2P_GMAIL_RESPONSE_IGNORED_ALREADY_CONNECTED session=${active.sessionId} peer=${parsed.sender}")
            return
        }
        if (p2pReverseProbeSessions.contains(active.sessionId)) {
            logger.info("P2P_GMAIL_RESPONSE_IGNORED_REVERSE_PROBE_ACTIVE session=${active.sessionId} peer=${parsed.sender}")
            return
        }
        val responseStore = McP2PSessionStore(this, profileContext)
        if (!responseStore.claimResponse(active.sessionId, "foreground")) {
            logger.info("P2P_DUPLICATE_RESPONSE_IGNORED session=" + active.sessionId + " messageId=" + parsed.messageId)
            return
        }
        val peerCandidates = McP2PDiagnostics.Candidates.fromJson(payload.optJSONObject("candidates") ?: JSONObject())
        p2pRemoteCandidates = peerCandidates
        p2pDiagnostics.updateDirectDataChannelBackups(
            active.sessionId, udpEndpointsForCandidates(peerCandidates)
        )
        val remoteReport = payload.optString("report")
        p2pRemoteReport = remoteReport.take(12_000)
        val peerHasCandidate =
            (peerCandidates.hostIpv4.isNotBlank() && peerCandidates.hostUdp4 > 0) ||
            (peerCandidates.ipv4.isNotBlank() && (peerCandidates.tcp4 > 0 || peerCandidates.udp4 > 0)) ||
            (peerCandidates.ipv6.isNotBlank() && (peerCandidates.tcp6 > 0 || peerCandidates.udp6 > 0))
        if (!peerHasCandidate) {
            val reason = "В ответном отчёте нет подтверждённых публичных P2P-кандидатов"
            logger.warn("P2P_PEER_NO_USABLE_CANDIDATES session=" + active.sessionId +
                " peer=" + parsed.sender + " candidates=" + peerCandidates.toJson() + " reason=no_verified_public_endpoint")
            p2pResults = reason
            p2pStatus = "Отчёт второго телефона получен, но прямых кандидатов для проверки нет."
            p2pUiStage = "failed"
            p2pUiStatus = reason
            persistP2PUiState()
            p2pDiagnostics.traceLifecycle(active.sessionId, "P2P_SESSION_FAILED", "initiator",
                diagnostics.installationId, "no_candidates", reason)
            logger.warn("P2P_TEST_FINISHED session=" + active.sessionId + " success=0/0 reason=no_candidates")
            responseStore.completeResponse(active.sessionId)
            activeP2PTest = null
            return
        }
        logger.info("P2P_REMOTE_REPORT_BEGIN session=${active.sessionId} source=responder chars=${remoteReport.length}\n${remoteReport}\nP2P_REMOTE_REPORT_END session=${active.sessionId}")
        logger.info("P2P_REPORT_RESPONSE_VALIDATED session=" + active.sessionId + " peer=" + parsed.sender + " responseAgeMs=${System.currentTimeMillis() - createdAt} candidates=" + peerCandidates.toJson())
        p2pUiStage = "probing"
        p2pUiStatus = "Ответ абонента проверен. Проверяем прямые UDP/TCP-кандидаты."
        persistP2PUiState()
        p2pStatus = "Отчёт второго телефона получен и проверен. Выполняем прямые TCP/UDP-пробы..."
        // Keep long UDP probing out of the sequential UT Inbox collector.
        lifecycleScope.launch {
            try {
            val probeStartedAt = System.currentTimeMillis()
            p2pLastProbeAtMs = probeStartedAt
            logger.info("P2P_PROBES_BEGIN session=${active.sessionId} candidates=" + peerCandidates.toJson())
            val results = p2pDiagnostics.testPeer(active.sessionId, peerCandidates, "initiator", diagnostics.installationId)
            results.forEachIndexed { index, result ->
                logger.info("P2P_PROBE_RESULT session=${active.sessionId} index=${index + 1} method=${result.method} endpoint=${result.endpoint} success=${result.success} rttMs=${result.rttMs ?: -1} reason=${result.reason}")
            }
            logger.info("P2P_PROBES_END session=${active.sessionId} count=${results.size} durationMs=${System.currentTimeMillis() - probeStartedAt}")
            p2pResults = results.joinToString("\n") { it.asLine() }.ifBlank { "Нет кандидатов для прямой проверки" }
            val successful = results.filter { it.success }
            p2pStatus = if (successful.isNotEmpty()) {
                "Прямое соединение подтверждено: " + successful.joinToString { it.method }
            } else {
                "Прямое соединение не подтверждено. Ни один проверенный кандидат не ответил."
            }
            logger.info("P2P_TEST_FINISHED session=" + active.sessionId + " success=" + successful.size + "/" + results.size + " totalDurationMs=${System.currentTimeMillis() - active.startedAt}; " + p2pResults)
            responseStore.completeResponse(active.sessionId)
            val udpSelected = successful.firstOrNull { it.method.endsWith("/UDP") }
            val selected = udpSelected ?: successful.firstOrNull()
            if (udpSelected != null) {
                val endpoint = udpSelected.peerObservedEndpoint
                    ?: udpEndpointFor(udpSelected.method, peerCandidates)
                if (endpoint != null) {
                    val backupEndpoints = successful
                        .mapNotNull { it.peerObservedEndpoint ?: udpEndpointFor(it.method, peerCandidates) }
                        .filterNot { it == endpoint }
                        .distinct()
                    p2pPeerPath = P2PPeerPath(
                        active.sessionId, active.peerEmail.trim().lowercase(), endpoint, udpSelected.method, backupEndpoints
                    )
                    logger.info("P2P_STANDBY_PATHS_READY session=${active.sessionId} primary=$endpoint backups=${backupEndpoints.size}")
                }
            }
            if (selected != null) {
                p2pUiTransport = selected.method
                p2pUiRttMs = selected.rttMs
                p2pUiPacketsSent = selected.packetsSent
                p2pUiPacketsReceived = selected.packetsAcked
                p2pUiLostPackets = (selected.packetsSent - selected.packetsAcked).coerceAtLeast(0)
                if (selected.method == "IPv4/UDP" || selected.method == "IPv6/UDP") {
                    launchP2PStabilityMonitor(active.sessionId, peerCandidates, selected.method, "initiator", selectedP2PMonitorEndpoint(active.sessionId, selected))
                    beginP2PHandshake(active.sessionId, active.peerEmail)
                } else {
                    p2pUiStage = "failed"
                    p2pUiStatus = "Прямой TCP-путь проверен, но защищённый P2P data-channel по TCP не реализован. Сессия не подключена."
                    logger.warn("P2P_TCP_PATH_NOT_PRODUCTION_CHANNEL session=" + active.sessionId + " peer=" + active.peerEmail)
                    persistP2PUiState()
                    activeP2PTest = null
                }
            } else {
                p2pUiStage = "failed"
                p2pUiStatus = "Прямое соединение не подтверждено."
                persistP2PUiState()
                activeP2PTest = null
            }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                logger.error("P2P_INITIATOR_BACKGROUND_PROBE_FAILED session=${active.sessionId} type=${error.javaClass.simpleName}")
                if (p2pUiSessionId == active.sessionId) {
                    p2pUiStage = "failed"
                    p2pUiStatus = "Проверка P2P прервана: " + error.javaClass.simpleName
                    persistP2PUiState()
                }
                activeP2PTest = null
            }
        }
    }

    private fun selectedP2PMonitorEndpoint(
        sessionId: String,
        selected: McP2PDiagnostics.ProbeResult
    ): String {
        val endpoint = p2pPeerPath?.takeIf { it.sessionId == sessionId }?.endpoint
            ?: selected.peerObservedEndpoint
        return endpoint?.let {
            (it.address?.hostAddress ?: it.hostString) + ":" + it.port
        } ?: selected.endpoint
    }

    private fun launchP2PStabilityMonitor(
        sessionId: String,
        peerCandidates: McP2PDiagnostics.Candidates,
        method: String,
        role: String,
        selectedEndpoint: String
    ) {
        p2pUiStage = "stability"
        p2pUiStatus = "Прямой UDP-путь подтверждён. Проверяем 20 секунд; пакет раз в секунду. Защищённый канал устанавливается отдельно."
        persistP2PUiState()
        McP2PRuntime.launchMonitor(profileContext, sessionId) {
            try {
                val stability = p2pDiagnostics.monitorUdpPeer(
                    sessionId, peerCandidates, method, role, diagnostics.installationId,
                    selectedEndpoint = selectedEndpoint
                ) { sample ->
                    runOnUiThread {
                        if (p2pUiSessionId == sessionId) {
                            p2pUiPacketsSent = sample.packetsSent
                            p2pUiPacketsReceived = sample.packetsReceived
                            p2pUiLostPackets = sample.lostPackets
                            p2pUiRttMs = sample.lastRttMs
                            p2pUiBytesSent = sample.bytesSent
                            p2pUiBytesReceived = sample.bytesReceived
                            p2pUiSendBytesPerSecond = sample.sendBytesPerSecond
                            p2pUiReceiveBytesPerSecond = sample.receiveBytesPerSecond
                            if (p2pUiStage == "stability") {
                                p2pUiStatus = if (sample.connected) {
                                    "UDP-путь отвечает. Проверка: " + (sample.elapsedMs / 1000L) + " / 20 секунд."
                                } else {
                                    "Нет ответа от абонента. Проверяем восстановление…"
                                }
                            }
                            persistP2PUiState()
                        }
                    }
                }
                if (p2pUiSessionId == sessionId) {
                    val channelReady = p2pDiagnostics.hasDirectDataChannel(sessionId)
                    p2pUiStage = McP2PConnectionStatePolicy.stageAfterStability(p2pUiStage, channelReady)
                    p2pUiStatus = when {
                        channelReady -> "Аутентифицированный P2P-канал активен. Проверка завершена; потери: " +
                            stability.packetLossPercent + "%. UDP listener оставлен активным."
                        p2pUiStage == "handshaking" -> "UDP-путь проверен. Ожидается завершение аутентифицированного handshake; отправка пока заблокирована."
                        p2pUiStage == "failed" -> "UDP-путь проверен, но зашифрованный data-channel отсутствует. Требуется переподключение."
                        else -> p2pUiStatus
                    }
                    logger.info("P2P_STABILITY_MONITOR_COMPLETED session=" + sessionId +
                        " packetsSent=" + stability.packetsSent + " packetsReceived=" + stability.packetsReceived +
                        " lostPackets=" + stability.lostPackets + " dataChannelReady=" + channelReady +
                        " resultingStage=" + p2pUiStage)
                    persistP2PUiState()
                }
            } catch (e: CancellationException) {
                logger.info("P2P_STABILITY_MONITOR_CANCELLED session=$sessionId reason=coroutine_cancelled")
                throw e
            } catch (e: Exception) {
                if (p2pUiSessionId == sessionId && p2pUiStage !in setOf("disconnecting", "disconnected")) {
                    p2pUiStage = "failed"
                    p2pUiStatus = "Проверка устойчивости прервана: " + (e.message ?: e.javaClass.simpleName)
                    persistP2PUiState()
                }
                logger.error("P2P_STABILITY_MONITOR_FAILED session=" + sessionId + " reason=" + e.javaClass.simpleName)
            } finally {
                if (activeP2PTest?.sessionId == sessionId) activeP2PTest = null
            }
        }
    }

    private fun persistP2PUiState() {
        if (p2pUiSessionId.isBlank() || p2pUiPeer.isBlank()) return
        runCatching {
            McP2PSessionStore(this, profileContext).saveMonitorState(
                sessionId = p2pUiSessionId,
                peerEmail = p2pUiPeer,
                role = p2pUiRole,
                stage = p2pUiStage,
                statusText = p2pUiStatus,
                startedAt = p2pUiStartedAt,
                transport = p2pUiTransport,
                rttMs = p2pUiRttMs,
                packetsSent = p2pUiPacketsSent,
                packetsReceived = p2pUiPacketsReceived,
                lostPackets = p2pUiLostPackets,
                bytesSent = p2pUiBytesSent,
                bytesReceived = p2pUiBytesReceived,
                sendBytesPerSecond = p2pUiSendBytesPerSecond,
                receiveBytesPerSecond = p2pUiReceiveBytesPerSecond
            )
        }.onFailure { logger.warn("P2P_UI_STATE_PERSIST_FAILED: " + it.javaClass.simpleName) }
    }

    private fun restoreP2PUiState(peerEmail: String) {
        if (peerEmail.isBlank()) return
        val state = McP2PSessionStore(this, profileContext).monitorState(peerEmail) ?: return
        p2pUiSessionId = state.optString("sessionId")
        p2pUiPeer = state.optString("peerEmail")
        p2pUiRole = state.optString("role")
        p2pUiStage = state.optString("stage", "idle")
        p2pUiStatus = state.optString("status")
        if (p2pUiStage in setOf("connected", "handshaking", "stability") &&
            !p2pDiagnostics.hasDirectDataChannel(p2pUiSessionId)) {
            p2pUiStage = "disconnected"
            p2pUiStatus = "После перезапуска приложения прямой канал закрыт. Следующее исходящее сообщение запустит новое соединение."
            logger.info("P2P_STALE_SESSION_CLEARED session=" + p2pUiSessionId + " reason=data_channel_not_restored")
        }
        p2pUiStartedAt = state.optLong("startedAt", 0L)
        p2pUiTransport = state.optString("transport")
        p2pUiRttMs = if (state.isNull("rttMs")) null else state.optLong("rttMs")
        p2pUiPacketsSent = state.optInt("packetsSent", 0)
        p2pUiPacketsReceived = state.optInt("packetsReceived", 0)
        p2pUiLostPackets = state.optInt("lostPackets", 0)
        p2pUiBytesSent = state.optLong("bytesSent", 0L)
        p2pUiBytesReceived = state.optLong("bytesReceived", 0L)
        p2pUiSendBytesPerSecond = state.optLong("sendBytesPerSecond", 0L)
        p2pUiReceiveBytesPerSecond = state.optLong("receiveBytesPerSecond", 0L)
        p2pStatus = p2pUiStatus
        if (p2pUiRole == "initiator" && p2pUiStage == "waiting_peer") {
            activeP2PTest = ActiveP2PTest(p2pUiSessionId, p2pUiPeer, p2pUiStartedAt)
        }
        logger.info("P2P_UI_STATE_RESTORED session=" + p2pUiSessionId + " peer=" + p2pUiPeer + " stage=" + p2pUiStage)
    }

    private val syncQueue = mutableListOf<Pair<String, MutableList<(String) -> Unit>>>()
    private var syncQueueDraining = false

    private fun syncNow(source: String = "ручная", done: (String) -> Unit = {}) {
        if (token == null) {
            done("Нет подключения Gmail")
            return
        }
        if (syncQueueDraining) {
            if (syncQueue.isEmpty()) syncQueue.add(source to mutableListOf(done))
            else syncQueue[0].second.add(done)
            return
        }
        syncQueue.add(source to mutableListOf(done))
        syncQueueDraining = true
        syncInProgress = true
        lifecycleScope.launch {
            try {
                while (syncQueue.isNotEmpty()) {
                    val request = syncQueue.removeAt(0)
                    var result = "Проверка завершена"
                    try {
                        performSync(request.first) { result = it }
                    } catch (e: CancellationException) {
                        result = "Проверка отменена"
                        throw e
                    } catch (e: Exception) {
                        result = e.message ?: "Ошибка проверки"
                        logger.error("Ошибка запуска проверки: ${e.javaClass.simpleName}: ${result.take(200)}")
                    } finally {
                        request.second.forEach { callback -> runCatching { callback(result) } }
                    }
                }
            } finally {
                syncQueue.forEach { request ->
                    request.second.forEach { callback ->
                        runCatching { callback("Проверка отменена") }
                    }
                }
                syncQueue.clear()
                syncQueueDraining = false
                syncInProgress = false
            }
        }
    }

    private suspend fun performSync(source: String, done: (String) -> Unit) {
        if (token == null) { done("Нет подключения Gmail"); return }
        if (!UtAdapterSelectionStore(applicationContext, profileContext).load().gmailEnabled) {
            done("Адаптер Gmail отключён в настройках UT")
            return
        }
        val gmailAdapter = activeGmailAdapter()
        val quotaWaitMs = gmailAdapter.quotaCooldownRemainingMs()
        if (quotaWaitMs > 0L) {
            val seconds = (quotaWaitMs + 999L) / 1000L
            val message = "Синхронизация Gmail приостановлена из-за лимита API. Повтор через $seconds сек."
            logger.warn("GMAIL_QUOTA_SYNC_SKIPPED source=$source retryAfterSeconds=$seconds")
            done(message)
            return
        }
        val lockOwner = UUID.randomUUID().toString()
        var lockAcquired = false
        var lockHeartbeatJob: Job? = null
        var nextHistoryId = ""
        var result = "Проверка завершена"
        try {
            val lockWaitStartedAt = System.currentTimeMillis()
            var lastLockWaitLogAt = lockWaitStartedAt
            while (!repo.acquireSyncLock(lockOwner)) {
                if (token == null) {
                    result = "Нет подключения Gmail"
                    return
                }
                val now = System.currentTimeMillis()
                if (SyncLockWaitPolicy.hasTimedOut(lockWaitStartedAt, now)) {
                    result = "Не удалось начать проверку: предыдущая синхронизация не освободила блокировку"
                    logger.error("Проверка отменена: блокировка синхронизации не освободилась за ${SyncLockWaitPolicy.MAX_WAIT_MS / 1000} с")
                    return
                }
                if (SyncLockWaitPolicy.shouldLog(lastLockWaitLogAt, now)) {
                    logger.info("Ожидание освобождения блокировки синхронизации")
                    lastLockWaitLogAt = now
                }
                delay(500)
            }
            lockAcquired = true
            lockHeartbeatJob = CoroutineScope(currentCoroutineContext()).launch {
                while (isActive) {
                    delay(SyncLockLeasePolicy.HEARTBEAT_INTERVAL_MS)
                    if (!repo.renewSyncLock(lockOwner)) {
                        logger.error("Потеряна блокировка синхронизации; текущая операция будет остановлена")
                        throw IllegalStateException("Блокировка синхронизации передана другой операции")
                    }
                }
            }
            val since = repo.baseline().coerceAtLeast(1L)
            logger.info("Начата $source проверка почты. Точка синхронизации: " + repo.historyId().ifBlank { since.toString() })
                val labelId = repo.mcLabelId().ifBlank {
                    gmailAdapter.ensureMcLabel().also(repo::setMcLabelId)
                }
                logger.add("Получение изменений Gmail через History API")
                val historyIncoming = withContext(Dispatchers.IO) {
                        val completedPending = repo.pendingHistoryIds().filter(repo::isProcessed)
                        repo.removePendingHistoryIds(completedPending)
                        val cursor = repo.historyId()
                        if (cursor.isNotBlank()) {
                            try {
                                val changes = gmailAdapter.history(cursor)
                                nextHistoryId = changes.historyId
                                val plan = GmailHistorySyncPolicy.plan(changes.messageIds, changes.deletedMessageIds)
                                plan.deletedIds.forEach { id ->
                                    logger.debug("Gmail History: подтверждено удаление письма; Gmail ID=$id")
                                    repo.markProcessed(id)
                                    repo.removePendingHistoryIds(listOf(id))
                                    repo.removeDeferredUtTransportMessages(listOf(id))
                                }
                                repo.addPendingHistoryIds(plan.idsToFetch)
                                val allPending = repo.pendingHistoryIds()
                                val processedIds = repo.processedIds()
                                val selfSentPendingIds = allPending.filter(repo::isSelfSentGmailId)
                                val retryDueIds = allPending.filter(repo::isPendingHistoryRetryDue)
                                val retryDueSet = retryDueIds.toSet()
                                val alreadyProcessedFromThisHistory = plan.idsToFetch.count {
                                    it in processedIds && it !in selfSentPendingIds
                                }
                                // A self-sent Gmail ID is marked processed by the send path,
                                // but must still be fetched once to create its incoming copy.
                                val deferredUtIds = if (McUtFeatureFlags.isRuntimeEnabled(applicationContext)) {
                                    repo.pendingDeferredUtTransportIds()
                                } else emptySet()
                                val pendingIds = (
                                    GmailHistorySyncPolicy.fetchablePendingIds(
                                        allPending, processedIds, retryDueIds, selfSentPendingIds
                                    ) + deferredUtIds
                                ).distinct()
                                val waitingRetry = allPending.count {
                                    (it !in processedIds || it in selfSentPendingIds) && it !in retryDueSet
                                }
                                logger.debug(
                                    "Gmail History: новых ID в текущем окне=${plan.idsToFetch.size}; " +
                                        "из них уже обработано=$alreadyProcessedFromThisHistory; " +
                                        "в очереди всего=${allPending.size}; ожидают повтора=$waitingRetry; " +
                                        "к загрузке сейчас=${pendingIds.size}"
                                )
                                val fetched = gmailAdapter.getMessages(pendingIds)
                                val fetchedIds = fetched.map { it.id }.toSet()
                                val disappeared = GmailHistorySyncPolicy.confirmedNotFoundIds(pendingIds, fetchedIds)
                                disappeared.forEach { id ->
                                    logger.debug("Gmail History: Gmail подтвердил отсутствие письма (HTTP 404); ID=$id")
                                    repo.markProcessed(id)
                                }
                                if (disappeared.isNotEmpty()) {
                                    repo.removePendingHistoryIds(disappeared)
                                    repo.removeDeferredUtTransportMessages(disappeared)
                                }
                                logger.debug("Gmail History: запрошено ID=${pendingIds.size}; получено=${fetchedIds.size}; подтверждённо удалено=${disappeared.size}")
                                val trashedIds = fetched.filter { it.trashed }.map { it.id }
                                trashedIds.forEach { id ->
                                    logger.debug("Gmail: письмо уже находится в корзине TRASH; импорт пропущен; ID=$id")
                                    repo.markProcessed(id)
                                    repo.markSelfSentImported(id)
                                }
                                if (trashedIds.isNotEmpty()) {
                                    repo.removePendingHistoryIds(trashedIds)
                                    repo.removeDeferredUtTransportMessages(trashedIds)
                                }
                                fetched.filterNot { it.trashed }
                            } catch (e: GmailAdapterException) {
                                if (e.statusCode != 404) throw e
                                logger.error("Gmail historyId устарел; выполняется восстановительная синхронизация")
                                nextHistoryId = gmailAdapter.profile().historyId
                                val recovered = gmailAdapter.list("after:$since {in:inbox in:spam}", 50, repo.processedIds())
                                repo.addPendingHistoryIds(recovered.map { it.id })
                                recovered
                            }
                        } else {
                            logger.info("Для этого аккаунта ещё нет History cursor; выполняется первичная выборка после контрольной даты")
                            nextHistoryId = gmailAdapter.profile().historyId
                            val recovered = gmailAdapter.list("after:$since {in:inbox in:spam}", 50, repo.processedIds())
                            repo.addPendingHistoryIds(recovered.map { it.id })
                            recovered
                        }
                    }
                val recoveryIncoming = if (!repo.dsnRecoveryCompleted()) {
                    logger.info("Выполняется однократное восстановление уведомлений Gmail о недоставке за последние 30 дней")
                    gmailAdapter.list(
                        "newer_than:30d {from:mailer-daemon from:postmaster}",
                        50,
                        emptySet()
                    ).also {
                        repo.markDsnRecoveryCompleted()
                        logger.info("Однократная выборка уведомлений о недоставке завершена; найдено писем: ${it.size}")
                    }
                } else emptyList()
                val incoming = (historyIncoming + recoveryIncoming).distinctBy { it.id }
                suspend fun labelIncomingOrAcceptDeletion(messageId: String): String? {
                    return try {
                        gmailAdapter.labelIncoming(messageId, labelId)
                    } catch (e: GmailAdapterException) {
                        if (!GmailHistorySyncPolicy.isConfirmedDeletionStatus(e.statusCode)) throw e
                        logger.debug("Gmail: письмо удалено до установки метки MC; локальная копия сохранена; ID=$messageId")
                        null
                    }
                }

                logger.add("Gmail: получено новых сообщений для проверки: ${incoming.size}")

                var utPayloadsQueued = 0
                var skipped = 0
                // Submit each single-email UT payload before waiting for MC import
                // and local Gmail History finalization.
                val utPersistenceWaiters = linkedMapOf<Pair<String, String>, Triple<GmailAdapter, String, TransferId>>()

                for (mail in incoming) {
                    if (repo.isProcessed(mail.id) && !repo.isSelfSentGmailId(mail.id) &&
                        !repo.isDeferredUtTransportMessage(mail.id) && !mail.isDeliveryStatusNotification
                    ) {
                        repo.removePendingHistoryIds(listOf(mail.id))
                        skipped++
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
                            } else {
                                logger.debug("DSN для несуществующего адреса не сопоставлен однозначно; локальные сообщения не изменены. Gmail ID=${mail.id}")
                            }
                        } else {
                            logger.debug("DSN обработан без изменения статуса MC: причина не подтверждает несуществующий адрес или отсутствует точное сопоставление")
                        }
                        repo.markProcessed(mail.id)
                        repo.removePendingHistoryIds(listOf(mail.id))
                        skipped++
                        continue
                    }

                    logger.debug("Обработка письма Gmail ID: ${mail.id}")

                    val mcBlock = mail.body.substringAfter("-----BEGIN MC DATA-----", "").substringBefore("-----END MC DATA-----")
                    val bodyMarkers = mail.body.contains("-----BEGIN MC DATA-----") && mail.body.contains("-----END MC DATA-----")
                    val bodySignature = mcBlock.contains("X-MC-Signature:", ignoreCase = true)
                    val headerSignature = mail.headers.keys.any { it.equals("x-mc-signature", true) }
                    logger.debug("MC DATA extracted: bodyMarkers=$bodyMarkers, bodySignature=$bodySignature, mimeHeaderSignature=$headerSignature, signaturePresent=${bodySignature || headerSignature}")
                    val signatureLines = (mcBlock.lineSequence()
                        .filter { it.contains("signature", ignoreCase = true) }.toList() +
                        mail.headers.filterKeys { it.contains("signature", ignoreCase = true) }
                            .map { (key, value) -> "$key: length=${value.length}" })
                    logger.debug("MC signature diagnostics: " + signatureLines.map { line ->
                        "length=${line.length}, colon=${line.indexOf(':')}, chars=" +
                            line.takeWhile { it != ':' }.map { it.code.toString(16) }.joinToString(",")
                    }.joinToString("; "))

                    val verification = McProtocol.verifyDetailed(
                        mail, accountEmail.ifBlank { repo.myEmail() }
                    )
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
                            repo.markSelfSentImported(mail.id)
                            logger.error("Сообщение MC отклонено и помещено в карантин. Gmail ID: ${mail.id}; код: ${verification.errorCode}; причина: $reason")
                            skipped++
                            continue
                        }
                        // A normal non-MC email is a terminal skip, not a failed MC event.
                        repo.markProcessed(mail.id)
                        repo.markSelfSentImported(mail.id)
                        repo.removePendingHistoryIds(listOf(mail.id))
                        repo.removeDeferredUtTransportMessages(listOf(mail.id))
                        skipped++
                        continue
                    }
                    logger.info("Криптографическая подпись подтверждена. MC messageId: " + parsed.messageId)

                    if (parsed.messageType == "ut_payload") {
                        val runtime = (application as? McApplication)?.ensureUtRuntimeStarted(profileContext)
                        val gmailAdapter = runtime?.adapter(GmailAdapter.ADAPTER_ID) as? GmailAdapter
                        if (gmailAdapter == null) {
                            repo.deferUtTransportMessage(mail.id)
                            logger.warn("UT_GMAIL_DEFERRED gmailId=${mail.id} reason=runtime_unavailable")
                            skipped++
                            continue
                        }
                        val peerKey = identity.trustedPeerPublicKey(parsed.sender)
                            ?: identity.peerKeyCandidate(parsed.sender)
                            ?: parsed.senderPublicKey.also { candidate ->
                                require(identity.rememberPeerKeyCandidate(parsed.sender, candidate)) {
                                    "Unable to retain verified Gmail peer key candidate"
                                }
                            }
                        require(peerKey == parsed.senderPublicKey) { "Gmail UT sender key differs from MC identity" }
                        val senderNodeId = McUtNodeIdentity.fromPublicKey(peerKey)
                        val transferId = TransferId(parsed.messageId)
                        val createdAtMs = parsed.timestamp * 1000L
                        require(gmailAdapter.acceptVerifiedIncomingPayload(
                            senderAddress = parsed.sender,
                            senderNodeId = senderNodeId,
                            transferId = transferId,
                            createdAtMs = createdAtMs,
                            payload = parsed.text.toByteArray(Charsets.UTF_8),
                            gmailMessageId = mail.id
                        )) {
                            "Gmail UT adapter rejected verified incoming payload"
                        }
                        utPersistenceWaiters[senderNodeId to transferId.value] =
                            Triple(gmailAdapter, senderNodeId, transferId)
                        utPayloadsQueued++
                        logger.info("UT_GMAIL_FRAME_ACCEPTED gmailId=${mail.id} transferId=${transferId.value} senderNodeId=$senderNodeId")
                        continue
                    }

                    // All current MC user and control messages arrive as UT payloads.
                    // Old direct Gmail messages and old receipt/control envelopes are
                    // consumed for mailbox progress but never imported outside UT.
                    labelIncomingOrAcceptDeletion(mail.id)?.let(repo::setMcLabelId)
                    repo.markProcessed(mail.id)
                    repo.removePendingHistoryIds(listOf(mail.id))
                    repo.removeDeferredUtTransportMessages(listOf(mail.id))
                    val ownAccount = (accountEmail.ifBlank { repo.myEmail() }).trim()
                    if (parsed.sender.trim().equals(ownAccount, true)) {
                        repo.markSelfSentImported(mail.id)
                    }
                    logger.info("LEGACY_GMAIL_DIRECT_MESSAGE_IGNORED type=${parsed.messageType} gmailId=${mail.id}")
                    skipped++
                    continue
                }

                utPersistenceWaiters.forEach { (transferKey, waiter) ->
                    val durable = waiter.first.awaitDurablePersistence(waiter.second, waiter.third)
                    if (durable) {
                        logger.info("UT_GMAIL_TRANSFER_DURABLE senderNodeId=${transferKey.first}; transferId=${transferKey.second}")
                    } else {
                        logger.error("UT_GMAIL_TRANSFER_PENDING senderNodeId=${transferKey.first}; transferId=${transferKey.second}; Gmail History IDs remain pending")
                    }
                }

                val pendingForResolution = repo.pendingHistoryIds()
                val unresolvedHistoryIds = GmailHistorySyncPolicy.unresolvedIds(
                    pendingForResolution,
                    repo.processedIds(),
                    pendingForResolution.filter(repo::isSelfSentGmailId)
                )
                if (unresolvedHistoryIds.isNotEmpty()) {
                    logger.error("Gmail History: cursor не продвигается; необработанные ID=${unresolvedHistoryIds.size}; примеры=${unresolvedHistoryIds.take(5).joinToString()}")
                    throw IllegalStateException("Остались необработанные Gmail ID: ${unresolvedHistoryIds.size}; History cursor сохранён без продвижения")
                }
                if (nextHistoryId.isNotBlank()) repo.setHistoryId(nextHistoryId)
                chats = repo.chats()
                logger.info("Синхронизация завершена. History cursor сохранён; обработка повторных Gmail ID исключена")
                logger.info("GMAIL_UT_PAYLOADS_SUBMITTED count=$utPayloadsQueued")
                logger.add("Проверка Gmail завершена. Передано в UT: $utPayloadsQueued; пропущено: $skipped; всего проверено: ${incoming.size}")
                result = "Проверка завершена. Передано в UT: $utPayloadsQueued"
            } catch (e: CancellationException) {
                result = "Проверка отменена"
                logger.info("Проверка почты отменена")
                throw e
            } catch (e: Exception) {
                result = e.message ?: "Ошибка синхронизации"
                logger.error("Ошибка синхронизации: ${e.javaClass.simpleName}: ${result.take(250)}")
            } finally {
                try {
                    lockHeartbeatJob?.cancel()
                    if (lockAcquired) repo.releaseSyncLock(lockOwner)
                } finally {
                    authChanged++
                    runCatching { done(result) }
                }
            }
    }
    @OptIn(ExperimentalMaterial3Api::class)

    @Composable private fun McApp() {
        var selected by remember {
            mutableStateOf(repo.lastChat().takeIf { saved -> saved.isNotBlank() && chats.any { it.email.equals(saved, true) } })
        }
        var settings by remember { mutableStateOf(false) }
        var utSettings by remember { mutableStateOf(false) }
        var gmailAdapterSettingsPage by remember { mutableStateOf(false) }
        var audioAdapterSettingsPage by remember { mutableStateOf(false) }
        val audioSettingsStore = remember(profileContext.profileId) {
            AudioAdapterSettingsStore(this@MainActivity, profileContext)
        }
        var audioSettings by remember(profileContext.profileId) {
            mutableStateOf(audioSettingsStore.load())
        }
        val adapterSelectionStore = remember(profileContext.profileId) {
            UtAdapterSelectionStore(this@MainActivity, profileContext)
        }
        var adapterSelection by remember(profileContext.profileId) {
            mutableStateOf(adapterSelectionStore.load())
        }
        var profileManagement by remember { mutableStateOf(false) }
        var profileSettingsTarget by remember { mutableStateOf<ProfileRecord?>(null) }
        var profileGmailSettingsPage by remember { mutableStateOf(false) }
        val profileSettingsContext = remember(profileSettingsTarget?.id) {
            profileSettingsTarget?.id?.let(profileManager::profileById)
        }
        val profileSettingsAuth = remember(profileSettingsTarget?.id) {
            profileSettingsContext?.let { target ->
                if (target.profileId == profileContext.profileId) auth else McAuth(this@MainActivity, target)
            }
        }
        val profileSettingsRepo = remember(profileSettingsTarget?.id) {
            profileSettingsContext?.let { McRepository(this@MainActivity, it) }
        }
        DisposableEffect(profileSettingsTarget?.id) {
            onDispose {
                if (profileSettingsContext?.profileId != profileContext.profileId) profileSettingsAuth?.close()
            }
        }
        var profileRecords by remember { mutableStateOf(profileManager.profiles()) }
        var showCreateProfile by remember { mutableStateOf(false) }
        var newProfileName by remember { mutableStateOf("") }
        var profileCreationError by remember { mutableStateOf("") }
        var profileToRename by remember { mutableStateOf<ProfileRecord?>(null) }
        var profileToDelete by remember { mutableStateOf<ProfileRecord?>(null) }
        var profileNameInput by remember { mutableStateOf("") }
        var profileManagementStatus by remember { mutableStateOf("") }
        var deletingProfileId by remember { mutableStateOf<ProfileId?>(null) }
        var networkSettings by remember { mutableStateOf(false) }
        val networkSnapshot by networkDiagnostics.state.collectAsState()
        var chatAppearanceSettings by remember { mutableStateOf(false) }
        var chatMetadataAlphaPercent by remember { mutableIntStateOf(repo.chatMetadataAlphaPercent()) }
        var chatMetadataFontSizeSp by remember { mutableIntStateOf(repo.chatMetadataFontSizeSp()) }
        var chatCardAlphaPercent by remember { mutableIntStateOf(repo.chatCardAlphaPercent()) }
        var chatMessageFontSizeSp by remember { mutableIntStateOf(repo.chatMessageFontSizeSp()) }
        var logs by remember { mutableStateOf(false) }
        var showNew by remember { mutableStateOf(false) }
        var editContactProfile by remember { mutableStateOf(false) }
        var contactName by remember { mutableStateOf("") }
        var status by remember { mutableStateOf("") }
        var logText by remember { mutableStateOf(logger.read()) }
        var logSize by remember { mutableLongStateOf(logger.sizeBytes()) }
        var githubTokenInput by remember { mutableStateOf("") }
        var diagnosticsStatus by remember { mutableStateOf("") }
        var diagnosticsMode by remember { mutableStateOf(diagnostics.mode()) }
        var uploadingLogs by remember { mutableStateOf(false) }
        var connectingGithub by remember { mutableStateOf(false) }
        var automaticUpdates by remember { mutableStateOf(updateManager.automaticEnabled()) }
        var updateIntervalMinutes by remember { mutableStateOf(updateManager.autoUpdateIntervalMinutes().toString()) }
        var openSeconds by remember { mutableStateOf(repo.openIntervalSeconds().toString()) }
        var minimizedSeconds by remember { mutableStateOf(repo.minimizedIntervalSeconds().toString()) }
        var closedSeconds by remember { mutableStateOf(repo.closedIntervalSeconds().toString()) }
        var showMailCheckIndicator by remember { mutableStateOf(repo.showMailCheckIndicatorEnabled()) }
        var diagnosticClick by remember { mutableStateOf(repo.diagnosticClickEnabled()) }
        var showTechnicalInfo by remember { mutableStateOf(repo.showTechnicalInfoEnabled()) }
        var encryptionEnabled by remember { mutableStateOf(identity.isEncryptionEnabled()) }
        var utRuntimeEnabled by remember { mutableStateOf(McUtFeatureFlags.isRuntimeEnabled(applicationContext)) }
        val pendingDeleteDeadlines = remember { mutableStateMapOf<String, Long>().apply { putAll(repo.pendingChatDeletions()) } }
        var deleteCountdownNow by remember { mutableLongStateOf(System.currentTimeMillis()) }
        val logListState = rememberLazyListState()
        val logLines = remember(logText) { logText.lineSequence().filter { it.isNotBlank() }.toList() }
        val selectedChat = chats.firstOrNull { selected != null && it.email.equals(selected, true) }
        val layoutDirection = LocalLayoutDirection.current

        LaunchedEffect(logs) {
            while (logs) {
                val latest = logger.read()
                if (latest != logText) logText = latest
                logSize = logger.sizeBytes()
                delay(250)
            }
        }
        LaunchedEffect(logs, logLines.size) {
            if (logs && logLines.isNotEmpty()) logListState.scrollToItem(logLines.lastIndex)
        }
        LaunchedEffect(Unit) {
            while (true) {
                deleteCountdownNow = System.currentTimeMillis()
                val expired = pendingDeleteDeadlines.filterValues { it <= deleteCountdownNow }.keys.toList()
                expired.forEach { email ->
                    repo.deleteChat(email)
                    pendingDeleteDeadlines.remove(email)
                    chats = repo.chats()
                    logger.info("Удаление диалога окончательно подтверждено: $email")
                }
                delay(100)
            }
        }
        val applySyncSettings = {
            repo.saveSyncSettings(
                (openSeconds.toIntOrNull() ?: repo.openIntervalSeconds()).coerceAtLeast(60),
                minimizedSeconds.toIntOrNull() ?: repo.minimizedIntervalSeconds(),
                closedSeconds.toIntOrNull() ?: repo.closedIntervalSeconds(),
                diagnosticClick,
                showTechnicalInfo,
                showMailCheckIndicator
            )
            McSyncScheduler.schedule(this@MainActivity, repo.closedIntervalSeconds(), profileContext)
            restartAutoSyncLoop()
            logger.add("Настройки интервалов синхронизации применены")
        }
        val clipboardManager = remember {
            getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        }
        val refresh = authChanged
        BackHandler(enabled = settings || profileManagement || profileSettingsTarget != null || logs || chatAppearanceSettings || networkSettings || utSettings || gmailAdapterSettingsPage || audioAdapterSettingsPage || selected != null) {
            when {
                profileGmailSettingsPage -> profileGmailSettingsPage = false
                profileSettingsTarget != null -> profileSettingsTarget = null
                audioAdapterSettingsPage -> { audioAdapterSettingsPage = false; utSettings = true }
                gmailAdapterSettingsPage -> { applySyncSettings(); gmailAdapterSettingsPage = false; utSettings = true }
                utSettings -> { utSettings = false; settings = true }
                networkSettings -> { networkSettings = false; settings = true }
                profileManagement -> { profileManagement = false; settings = true }
                chatAppearanceSettings -> chatAppearanceSettings = false
                logs -> logs = false
                settings -> { applySyncSettings(); settings = false }
                selected != null -> { selected = null; repo.setLastChat(null) }
            }
        }
        MaterialTheme(colorScheme = darkColorScheme(primary = Blue, background = Color(0xFF101820), surface = Color(0xFF172330), onSurface = Color(0xFFEAF0F6))) {
            Scaffold(
                modifier = Modifier,
                floatingActionButton = {
                    if (!settings && profileSettingsTarget == null && !profileManagement && !logs && !chatAppearanceSettings && !networkSettings && !utSettings && !gmailAdapterSettingsPage && !audioAdapterSettingsPage && selected == null) {
                        FloatingActionButton(onClick = { showNew = true }, shape = CircleShape) {
                            Icon(Icons.Default.Add, contentDescription = "Новый чат")
                        }
                    }
                },
                bottomBar = {
                    val deletions = pendingDeleteDeadlines.entries.sortedBy { it.value }
                    if (deletions.isNotEmpty()) Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).padding(bottom = 72.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(18.dp), tonalElevation = 4.dp, shadowElevation = 6.dp
                    ) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                            deletions.forEach { deletion ->
                                val secondsLeft = ceil(((deletion.value - deleteCountdownNow).coerceAtLeast(0L)) / 1000.0).toInt()
                                if (secondsLeft > 0) Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val deletionName = chats.firstOrNull { it.email.equals(deletion.key, true) }?.title?.takeIf { !it.equals(deletion.key, true) } ?: deletion.key
                                    Text("Удаление ${deletionName} через $secondsLeft", modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium, fontSize = 13.sp, maxLines = 1)
                                    TextButton(onClick = {
                                        repo.cancelChatDeletion(deletion.key)
                                        pendingDeleteDeadlines.remove(deletion.key)
                                        logger.info("Удаление диалога отменено: ${deletion.key}")
                                    }) { Text("Отмена") }
                                }
                            }
                        }
                    }
                },
                topBar = {
                Column {
                TopAppBar(title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable(
                            enabled = selectedChat == null && !logs && !settings && !profileManagement &&
                                profileSettingsTarget == null && !chatAppearanceSettings && !networkSettings &&
                                !utSettings && !gmailAdapterSettingsPage && !profileGmailSettingsPage && !audioAdapterSettingsPage
                        ) {
                            profileRecords = profileManager.profiles()
                            profileManagement = true
                            profileManagementStatus = ""
                        }
                    ) {
                        if (!logs && !settings && !profileManagement && !chatAppearanceSettings && !networkSettings && !utSettings && !gmailAdapterSettingsPage && !audioAdapterSettingsPage) {
                            if (selectedChat != null) {
                                HeaderAvatar(
                                    selectedChat.avatarUrl,
                                    selectedChat.senderName?.takeIf { it.isNotBlank() } ?: selectedChat.title
                                )
                            } else {
                                val ownName = repo.ownProfileName().ifBlank {
                                    accountEmail.ifBlank { repo.myEmail() }
                                }
                                HeaderAvatar(repo.ownProfileAvatar(), ownName)
                            }
                        }
                        Column(
                            Modifier.weight(1f).height(40.dp),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                when {
                                    logs -> "Логирование"
                                    networkSettings -> "Сетевые параметры"
                                    utSettings -> "Настройки UT"
                                    profileGmailSettingsPage -> "Gmail"
                                    profileSettingsTarget != null -> profileSettingsTarget?.displayName ?: "Профиль"
                                    gmailAdapterSettingsPage -> "Адаптер Gmail"
                                    audioAdapterSettingsPage -> "Адаптер Audio"
                                    profileManagement -> "Профили"
                                    chatAppearanceSettings -> "Настройка чата"
                                    settings -> "Настройки"
                                    authResolving -> "Подключение..."
                                    else -> selectedChat?.title ?: "MC"
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                lineHeight = 19.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val subtitle = if (selectedChat != null) {
                                selectedChat.email.takeIf { !selectedChat.title.equals(selectedChat.email, true) }.orEmpty()
                            } else {
                                listOf(
                                    profileContext.profile.displayName,
                                    (accountEmail.ifBlank { repo.myEmail() }).takeIf { token != null || it.isNotBlank() }
                                ).filterNotNull().filter { it.isNotBlank() }.distinct().joinToString(" · ")
                            }
                            if (subtitle.isNotBlank()) Text(
                                subtitle,
                                fontSize = 12.sp,
                                lineHeight = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }, navigationIcon = {
                    if (selected != null || settings || profileManagement || profileSettingsTarget != null || logs || chatAppearanceSettings || networkSettings || utSettings || gmailAdapterSettingsPage || audioAdapterSettingsPage) IconButton(onClick = {
                        when {
                            profileGmailSettingsPage -> profileGmailSettingsPage = false
                            profileSettingsTarget != null -> profileSettingsTarget = null
                            audioAdapterSettingsPage -> { audioAdapterSettingsPage = false; utSettings = true }
                            gmailAdapterSettingsPage -> { applySyncSettings(); gmailAdapterSettingsPage = false; utSettings = true }
                            utSettings -> { utSettings = false; settings = true }
                            networkSettings -> { networkSettings = false; settings = true }
                            profileManagement -> { profileManagement = false; settings = true }
                            chatAppearanceSettings -> chatAppearanceSettings = false
                                        logs -> logs = false
                            settings -> { applySyncSettings(); settings = false }
                            selected != null -> { selected = null; repo.setLastChat(null) }
                        }
                    }) { Icon(Icons.Default.ArrowBack, "Назад") }
                }, actions = {
                    if (!settings && profileSettingsTarget == null && !profileManagement && !logs && !chatAppearanceSettings && !networkSettings && !utSettings && !gmailAdapterSettingsPage && !audioAdapterSettingsPage && selected == null) {
                        IconButton(onClick = { settings = true }) { Icon(Icons.Default.Settings, "Настройки") }
                    } else if (!settings && !profileManagement && profileSettingsTarget == null && !profileGmailSettingsPage && !logs && !networkSettings && !utSettings && !gmailAdapterSettingsPage && !audioAdapterSettingsPage && selectedChat != null) {
                        IconButton(onClick = {
                            contactName = if (selectedChat.nameManuallySet) selectedChat.title else selectedChat.senderName.orEmpty()
                            editContactProfile = true
                        }) { Icon(Icons.Default.Edit, "Профиль собеседника") }
                    }
                }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Navy))
                if (!logs && !settings && !profileManagement && profileSettingsTarget == null && !chatAppearanceSettings && !networkSettings && !gmailAdapterSettingsPage && !profileGmailSettingsPage &&
                    selectedChat != null && acousticMonitorVisible &&
                    (acousticUiPeerEmail.isBlank() || acousticUiPeerEmail.equals(selectedChat.email, true))
                ) {
                    val hasHandshakeSession = acousticUiSessionId.isNotBlank()
                    AcousticMonitorCard(
                        sessionId = acousticUiSessionId.ifBlank { "listening" },
                        stage = acousticUiStage.takeIf { hasHandshakeSession } ?: "listening",
                        status = if (!audioSettings.enabled) "Акустический адаптер отключён. Открытие монитора не запускает микрофон." else if (hasHandshakeSession) acousticUiStatus else acousticReceiverStatus,
                        peer = if (hasHandshakeSession) acousticUiPeerEmail.ifBlank { acousticUiPeerNodeId } else "Ожидание входящего собеседника",
                        profile = acousticUiProfile.ifBlank { "Профиль адаптера · " + "DMT/OFDM · 32 поднесущие · QPSK · FFT 512 · CP 64 · 48 кГц" },
                        startedAt = if (hasHandshakeSession) acousticUiStartedAt else acousticReceiverStartedAt,
                        events = if (hasHandshakeSession) acousticUiEvents else acousticReceiverEvents,
                        waveform = acousticSignalWaveform,
                        spectrumHistory = acousticSpectrumHistory,
                        signalLevelDb = acousticSignalLevelDb,
                        graph = AcousticMonitorGraphUiState(acousticGraphMode) { acousticGraphMode = it },
                        localModemState = acousticModemStateLabel(acousticLocalModemState),
                        peerModemState = acousticPeerModemState,
                        audioEnabled = audioSettings.enabled,
                        onAudioEnabledChange = { enabled ->
                            lifecycleScope.launch {
                                val changed = (application as? McApplication)?.setUtAdapterEnabled(
                                    DmtOfdmAudioAdapter.ADAPTER_ID, enabled, profileContext
                                ) == true
                                if (changed) {
                                    audioSettings = audioSettings.copy(enabled = enabled)
                                    setAcousticMonitorSampling(acousticMonitorSamplingEnabled(acousticMonitorVisible, enabled), "monitor_adapter_toggle")
                                    acousticLocalModemState = if (enabled) "DISCOVERY" else "DISCONNECTED"
                                    acousticPeerModemState = "Нет данных от собеседника"
                                    acousticUiStage = if (enabled) "discovery" else "cancelled"
                                    acousticUiStatus = if (enabled) "Акустический адаптер запущен. Поиск позывного." else "Акустический адаптер остановлен."
                                    acousticReceiverStatus = if (enabled) "Акустический адаптер запущен. Поиск позывного." else "Акустический адаптер остановлен."
                                    restartUtIntegrationCollectors()
                                    status = if (enabled) "Акустический адаптер запущен." else "Акустический адаптер остановлен."
                                } else {
                                    audioSettings = audioSettingsStore.load()
                                    status = "Не удалось изменить состояние акустического адаптера."
                                }
                            }
                        },
                        onStart = { startAcousticDiscovery(selectedChat.email) },
                        onCancel = { stopAcousticSession() },
                        onResetPeerTrust = { pendingAcousticTrustResetPeer = selectedChat.email },
                        onDismiss = {
                            acousticMonitorVisible = false
                            setAcousticMonitorSampling(false, "dismiss")
                            logger.info("ACOUSTIC_MONITOR_CLOSE source=user")
                            if (hasHandshakeSession) dismissAcousticMonitor()
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (!logs && !settings && !profileManagement && !chatAppearanceSettings && !networkSettings && !gmailAdapterSettingsPage &&
                    selectedChat != null && p2pUiSessionId.isNotBlank() &&
                    p2pUiPeer.equals(selectedChat.email, true)
                ) {
                    P2PMonitorCard(
                        sessionId = p2pUiSessionId, stage = p2pUiStage, status = p2pUiStatus,
                        startedAt = p2pUiStartedAt, transport = p2pUiTransport, rttMs = p2pUiRttMs,
                        packetsSent = p2pUiPacketsSent, packetsReceived = p2pUiPacketsReceived,
                        lostPackets = p2pUiLostPackets, bytesSent = p2pUiBytesSent, bytesReceived = p2pUiBytesReceived,
                        sendBytesPerSecond = p2pUiSendBytesPerSecond, receiveBytesPerSecond = p2pUiReceiveBytesPerSecond,
                        events = p2pUiEvents,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                }
            }) { padding ->
                when {
                    authResolving -> Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator()
                            Text("Проверяем подключение к Gmail...")
                        }
                    }
                    logs -> Column(Modifier.padding(padding).fillMaxSize().padding(12.dp)) {
                        Text("Размер файла: ${logSize} байт", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = {
                                    syncNow {
                                        status = it
                                        logText = logger.read()
                                        logSize = logger.sizeBytes()
                                    }
                                },
                                enabled = token != null && !syncInProgress
                            ) {
                                Text(if (syncInProgress) "Проверяем..." else "Проверить почту")
                            }
                            IconButton(onClick = {
                                clipboardManager.setPrimaryClip(
                                    ClipData.newPlainText("MC log", logText)
                                )
                            }) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Копировать лог")
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = {
                                logger.clear()
                                logText = logger.read()
                                logSize = logger.sizeBytes()
                            }) { Text("Очистить лог") }
                        }
                        Button(
                            onClick = {
                                lifecycleScope.launch {
                                    uploadingLogs = true
                                    diagnosticsStatus = "Отправляем журнал в GitHub..."
                                    try {
                                        diagnosticsStatus = diagnostics.upload(logText, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
                                        logger.info("Диагностический журнал отправлен в GitHub")
                                    } catch (e: Exception) {
                                        val errorDetails = generateSequence<Throwable>(e) { it.cause }
                                            .take(5)
                                            .joinToString(" <- ") { cause ->
                                                "${cause.javaClass.name}: ${cause.message?.take(300) ?: "(без сообщения)"}"
                                            }
                                            .take(1200)
                                        diagnosticsStatus = "Ошибка отправки: $errorDetails"
                                        logger.error("Ошибка отправки диагностического журнала: $errorDetails")
                                    } finally {
                                        uploadingLogs = false
                                        logText = logger.read()
                                        logSize = logger.sizeBytes()
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = diagnostics.isConnected() && !uploadingLogs && logText.isNotBlank()
                        ) { Text(if (uploadingLogs) "Отправка..." else "Отправить журнал в GitHub") }
                        if (diagnosticsStatus.isNotBlank()) Text(diagnosticsStatus, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        LazyColumn(
                            state = logListState,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            contentPadding = PaddingValues(vertical = 6.dp)
                        ) {
                            items(logLines) { line ->
                                val color = when {
                                    line.contains("[SERVER]") -> Color(0xFF55D68B)
                                    line.contains("[ERROR]") || line.contains("[WARN]") -> Color(0xFFFF6262)
                                    else -> Color.White
                                }
                                Text(line, color = color, fontSize = 12.sp, lineHeight = 17.sp,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp))
                            }
                        }
                    }
                    gmailAdapterSettingsPage -> GmailAdapterSettingsScreen(
                        openSeconds = openSeconds, minimizedSeconds = minimizedSeconds, closedSeconds = closedSeconds,
                        showTechnicalInfo = showTechnicalInfo, showMailCheckIndicator = showMailCheckIndicator, diagnosticClick = diagnosticClick,
                        onOpenSecondsChange = { openSeconds = it }, onMinimizedSecondsChange = { minimizedSeconds = it }, onClosedSecondsChange = { closedSeconds = it },
                        onShowTechnicalInfoChange = { showTechnicalInfo = it }, onShowMailCheckIndicatorChange = { showMailCheckIndicator = it }, onDiagnosticClickChange = { diagnosticClick = it },
                        modifier = Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())
                    )
                    audioAdapterSettingsPage -> AudioAdapterSettingsScreen(
                        settings = audioSettings,
                        hasMicrophonePermission = audioPermissionGranted,
                        onSettingsChange = { updated ->
                            val normalized = updated.normalized()
                            audioSettings = normalized
                            if (!audioSettingsStore.save(normalized)) {
                                logger.error("UT_AUDIO_SETTINGS_SAVE_FAILED profileId=${profileContext.profileId.value}")
                            }
                        },
                        onRequestMicrophonePermission = {
                            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 4103)
                        },
                        modifier = Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())
                    )
                    utSettings -> UtSettingsScreen(
                        runtimeEnabled = utRuntimeEnabled,
                        onRuntimeEnabledChange = { enabled ->
                            utRuntimeEnabled = enabled
                            lifecycleScope.launch {
                                val changed = (application as? McApplication)?.setUtRuntimeEnabled(enabled, profileContext) == true
                                if (changed && enabled) {
                                    startUtIntegration()
                                    status = "UT включён. Адаптеры UT запущены."
                                } else if (changed) {
                                    utInboxJob?.cancel()
                                    utEventsJob?.cancel()
                                    utInboxJob = null
                                    utEventsJob = null
                                    status = "UT выключен. Незавершённые передачи сохранены."
                                } else {
                                    utRuntimeEnabled = McUtFeatureFlags.isRuntimeEnabled(applicationContext)
                                    status = "Не удалось изменить состояние UT Runtime."
                                }
                            }
                        },
                        gmailEnabled = adapterSelection.gmailEnabled,
                        onGmailEnabledChange = { enabled ->
                            lifecycleScope.launch {
                                val changed = (application as? McApplication)?.setUtAdapterEnabled(
                                    GmailAdapter.ADAPTER_ID, enabled, profileContext
                                ) == true
                                if (changed) {
                                    adapterSelection = adapterSelection.copy(gmailEnabled = enabled)
                                    restartUtIntegrationCollectors()
                                    if (enabled) loadProfileAndSetBaseline() else restartAutoSyncLoop()
                                    status = "Настройка адаптера Gmail сохранена."
                                } else {
                                    adapterSelection = adapterSelectionStore.load()
                                    status = "Не удалось изменить состояние адаптера Gmail."
                                }
                            }
                        },
                        p2pEnabled = adapterSelection.p2pEnabled,
                        onP2pEnabledChange = { enabled ->
                            lifecycleScope.launch {
                                val changed = (application as? McApplication)?.setUtAdapterEnabled(
                                    IpP2pAdapter.ADAPTER_ID, enabled, profileContext
                                ) == true
                                if (changed) {
                                    adapterSelection = adapterSelection.copy(p2pEnabled = enabled)
                                    restartUtIntegrationCollectors()
                                    status = "Настройка адаптера P2P сохранена."
                                } else {
                                    adapterSelection = adapterSelectionStore.load()
                                    status = "Не удалось изменить состояние адаптера P2P."
                                }
                            }
                        },
                        audioEnabled = audioSettings.enabled,
                        onAudioEnabledChange = { enabled ->
                            lifecycleScope.launch {
                                val changed = (application as? McApplication)?.setUtAdapterEnabled(
                                    DmtOfdmAudioAdapter.ADAPTER_ID, enabled, profileContext
                                ) == true
                                if (changed) {
                                    audioSettings = audioSettings.copy(enabled = enabled)
                                    restartUtIntegrationCollectors()
                                    status = "Настройка акустического адаптера сохранена."
                                } else {
                                    audioSettings = audioSettingsStore.load()
                                    status = "Не удалось изменить состояние акустического адаптера."
                                }
                            }
                        },
                        onGmailClick = { utSettings = false; gmailAdapterSettingsPage = true },
                        onAudioClick = { utSettings = false; audioAdapterSettingsPage = true },
                        modifier = Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())
                    )
                    networkSettings -> NetworkDiagnosticsScreen(
                        networkSnapshot,
                        Modifier.padding(padding).fillMaxSize(),
                        peerEmail = p2pPeerEmail,
                        p2pStatus = p2pStatus,
                        p2pResults = p2pResults,
                        remoteReport = p2pRemoteReport,
                        onPeerEmailChange = { p2pPeerEmail = it },
                        onStartP2P = { startP2PTest(it) },
                        onStopP2P = { disconnectP2P(p2pUiPeer.ifBlank { p2pPeerEmail }) }
                    )
                    chatAppearanceSettings -> Column(
                        Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(color = Color(0xFF145B49).copy(alpha = chatCardAlphaPercent / 100f), shape = RoundedCornerShape(14.dp)) {
                            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                Text("Пример текста сообщения", color = Color.White, fontSize = chatMessageFontSizeSp.sp, lineHeight = (chatMessageFontSizeSp * 1.125f).sp)
                                Text("изменено   14:35", color = Color.LightGray.copy(alpha = chatMetadataAlphaPercent / 100f), fontSize = chatMetadataFontSizeSp.sp, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)
                            }
                        }
                        Text("Размер шрифта сообщений", fontWeight = FontWeight.SemiBold)
                        Text("$chatMessageFontSizeSp sp", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Slider(value = chatMessageFontSizeSp.toFloat(), onValueChange = {
                            chatMessageFontSizeSp = ChatAppearanceSettingsPolicy.normalizeMessageFontSizeSp(it.roundToInt())
                            repo.saveChatAppearanceSettings(chatMetadataAlphaPercent, chatMetadataFontSizeSp, chatCardAlphaPercent, chatMessageFontSizeSp)
                        }, valueRange = ChatAppearanceSettingsPolicy.MIN_MESSAGE_FONT_SIZE_SP.toFloat()..ChatAppearanceSettingsPolicy.MAX_MESSAGE_FONT_SIZE_SP.toFloat(), steps = 13)
                        HorizontalDivider()
                        Text("Прозрачность карточек", fontWeight = FontWeight.SemiBold)
                        Text("$chatCardAlphaPercent%", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Slider(value = chatCardAlphaPercent.toFloat(), onValueChange = {
                            chatCardAlphaPercent = ChatAppearanceSettingsPolicy.normalizeCardAlphaPercent(it.roundToInt())
                            repo.saveChatAppearanceSettings(chatMetadataAlphaPercent, chatMetadataFontSizeSp, chatCardAlphaPercent, chatMessageFontSizeSp)
                        }, valueRange = 0f..100f, steps = 99)
                        HorizontalDivider()
                        Text("Размер шрифта временной метки", fontWeight = FontWeight.SemiBold)
                        Text("$chatMetadataFontSizeSp sp", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Slider(value = chatMetadataFontSizeSp.toFloat(), onValueChange = {
                            chatMetadataFontSizeSp = ChatAppearanceSettingsPolicy.normalizeFontSizeSp(it.roundToInt())
                            repo.saveChatAppearanceSettings(chatMetadataAlphaPercent, chatMetadataFontSizeSp, chatCardAlphaPercent, chatMessageFontSizeSp)
                        }, valueRange = ChatAppearanceSettingsPolicy.MIN_FONT_SIZE_SP.toFloat()..ChatAppearanceSettingsPolicy.MAX_FONT_SIZE_SP.toFloat(), steps = 7)
                        HorizontalDivider()
                        Text("Прозрачность временной метки", fontWeight = FontWeight.SemiBold)
                        Text("$chatMetadataAlphaPercent%", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Slider(value = chatMetadataAlphaPercent.toFloat(), onValueChange = {
                            chatMetadataAlphaPercent = ChatAppearanceSettingsPolicy.normalizeAlphaPercent(it.roundToInt())
                            repo.saveChatAppearanceSettings(chatMetadataAlphaPercent, chatMetadataFontSizeSp, chatCardAlphaPercent, chatMessageFontSizeSp)
                        }, valueRange = 0f..100f, steps = 99)
                        Text("Изменения применяются сразу и сохраняются автоматически.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    profileGmailSettingsPage -> Column(
                        Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val target = profileSettingsTarget
                        val targetContext = profileSettingsContext
                        val targetAuth = profileSettingsAuth
                        val targetRepo = profileSettingsRepo
                        if (target != null && targetContext != null && targetAuth != null && targetRepo != null) {
                            Text(target.displayName, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            Text("Учётная запись Gmail", fontWeight = FontWeight.SemiBold)
                            val connected = targetAuth.isConnected()
                            val savedEmail = targetRepo.myEmail()
                            Text(
                                if (connected) savedEmail.ifBlank { "Google-аккаунт подключён" } else "Не подключён",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = {
                                    try {
                                        errorText = ""
                                        targetAuth.start(this@MainActivity)
                                        logger.info("GMAIL_OAUTH_LAUNCH_REQUESTED profileId=${target.id.value} replacingExisting=$connected")
                                    } catch (error: Exception) {
                                        errorText = error.message ?: "Ошибка OAuth"
                                        logger.error("Ошибка запуска OAuth для профиля ${target.id.value}: ${errorText.take(200)}")
                                        authChanged++
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(if (connected) "Сменить Google-аккаунт" else "Авторизоваться через Google") }
                            if (connected) {
                                OutlinedButton(
                                    onClick = {
                                        targetAuth.disconnect()
                                        targetRepo.setOwnProfile(null, null)
                                        if (targetContext.profileId == profileContext.profileId) {
                                            token = null
                                            accountEmail = ""
                                        }
                                        logger.info("GMAIL_ACCOUNT_DISCONNECTED profileId=${target.id.value}")
                                        authChanged++
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Отключить аккаунт") }
                            }
                            Text(
                                "В одном профиле MailChat используется один Google-аккаунт. Его авторизация и данные хранятся отдельно от остальных профилей.",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (errorText.isNotBlank()) {
                                Text(errorText, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                            }
                        } else {
                            Text("Не удалось открыть настройки профиля.", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    profileSettingsTarget != null -> Column(
                        Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val target = profileSettingsTarget
                        if (target != null) {
                            Text("Транспорты профиля «${target.displayName}»", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            Text("Учётные записи транспортов этого профиля хранятся независимо от других профилей.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedButton(
                                onClick = { profileGmailSettingsPage = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("Gmail", fontWeight = FontWeight.SemiBold)
                                        Text(
                                            if (profileSettingsAuth?.isConnected() == true) {
                                                profileSettingsRepo?.myEmail()?.ifBlank { "Аккаунт подключён" } ?: "Аккаунт подключён"
                                            } else "Google-аккаунт не подключён",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Icon(Icons.Default.ArrowBack, contentDescription = null, modifier = Modifier.graphicsLayer(rotationZ = 180f))
                                }
                            }
                        }
                    }
                    profileManagement -> Column(
                        Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            "Профили этого приложения",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp
                        )
                        Text(
                            "Каждый профиль хранит свои учётные записи транспортов, переписки, ключи и сетевые состояния отдельно.",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            enabled = deletingProfileId == null,
                            onClick = {
                                profileManagementStatus = ""
                                newProfileName = ""
                                profileCreationError = ""
                                showCreateProfile = true
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Создать профиль")
                        }
                        profileRecords.forEach { profile ->
                            val isActive = profile.id == profileContext.profileId
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Column(
                                    Modifier.fillMaxWidth().padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().clickable {
                                            profileSettingsTarget = profile
                                            profileGmailSettingsPage = false
                                        },
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            profile.displayName,
                                            modifier = Modifier.weight(1f),
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 16.sp
                                        )
                                        Icon(Icons.Default.ArrowBack, contentDescription = "Открыть транспорты профиля", modifier = Modifier.graphicsLayer(rotationZ = 180f))
                                        if (isActive) Text(
                                            "Активен",
                                            color = Color(0xFF35C98A),
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp
                                        )
                                    }
                                    if (profile.usesLegacyIdentityStorage) {
                                        Text(
                                            "Основной профиль прежней установки — удаление запрещено",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            profileSettingsTarget = profile
                                            profileGmailSettingsPage = true
                                            errorText = ""
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text("Gmail", fontWeight = FontWeight.SemiBold)
                                            Spacer(Modifier.weight(1f))
                                            Text("Авторизация аккаунта", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Icon(Icons.Default.ArrowBack, contentDescription = "Открыть авторизацию Gmail",
                                                modifier = Modifier.graphicsLayer(rotationZ = 180f))
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        TextButton(
                                            enabled = deletingProfileId == null,
                                            onClick = {
                                            profileNameInput = profile.displayName
                                            profileToRename = profile
                                            profileManagementStatus = ""
                                        }) { Text("Переименовать") }
                                        if (!profile.usesLegacyIdentityStorage) {
                                            TextButton(
                                                enabled = !isActive && deletingProfileId == null,
                                                onClick = {
                                                    profileToDelete = profile
                                                    profileManagementStatus = ""
                                                }
                                            ) { Text(if (deletingProfileId == profile.id) "Удаление…" else "Удалить") }
                                        }
                                        if (!isActive) {
                                            TextButton(
                                                enabled = McProfileUiPolicy.MANUAL_SWITCHING_ENABLED,
                                                onClick = { activateProfileAndRecreate(profile.id) }
                                            ) { Text("Переключить") }
                                        }
                                    }
                                }
                            }
                        }
                        if (profileManagementStatus.isNotBlank()) {
                            Text(
                                profileManagementStatus,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            "Новый профиль создаётся отдельно и не становится активным автоматически. Нажмите на название профиля, чтобы открыть его транспорты и учётные записи.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    settings -> Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        OutlinedButton(
                            onClick = {
                                profileRecords = profileManager.profiles()
                                profileManagement = true
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Профили")
                                Spacer(Modifier.weight(1f))
                                Icon(Icons.Default.ArrowBack, contentDescription = null, modifier = Modifier.graphicsLayer(rotationZ = 180f))
                            }
                        }
                        MainSettingsLayoutPolicy.primarySectionOrder.forEach { section ->
                            when (section) {
                                MainSettingsSection.UT -> {
                                    Text("UT — Универсальные транспорты", fontWeight = FontWeight.Bold)
                                    OutlinedButton(
                                        onClick = { settings = false; utSettings = true },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text("Настройки UT и адаптеров")
                                            Spacer(Modifier.weight(1f))
                                            Icon(Icons.Default.ArrowBack, contentDescription = null, modifier = Modifier.graphicsLayer(rotationZ = 180f))
                                        }
                                    }
                                    HorizontalDivider()
                                }
                                MainSettingsSection.INTERFACE -> {
                                    Text("Интерфейс", fontWeight = FontWeight.Bold)
                                    OutlinedButton(onClick = { chatAppearanceSettings = true }, modifier = Modifier.fillMaxWidth()) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text("Настройка чата")
                                            Spacer(Modifier.weight(1f))
                                            Icon(Icons.Default.ArrowBack, contentDescription = null, modifier = Modifier.graphicsLayer(rotationZ = 180f))
                                        }
                                    }
                                    OutlinedButton(onClick = { settings = false; networkSettings = true }, modifier = Modifier.fillMaxWidth()) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.SettingsEthernet, contentDescription = null)
                                            Spacer(Modifier.width(10.dp))
                                            Text("Сетевые параметры")
                                            Spacer(Modifier.weight(1f))
                                            Icon(Icons.Default.ArrowBack, contentDescription = null, modifier = Modifier.graphicsLayer(rotationZ = 180f))
                                        }
                                    }
                                    HorizontalDivider()
                                }
                                MainSettingsSection.LOGGING -> {
                                    Text("Логирование", fontWeight = FontWeight.Bold)
                                    Button(onClick = { logs = true; logText = logger.read(); logSize = logger.sizeBytes() }) { Text("Открыть журнал") }
                                    HorizontalDivider()
                                    Text("Диагностика GitHub", fontWeight = FontWeight.Bold)
                                    val diagnosticsConnected = diagnostics.isConnected()
                                    Text(
                                        when (diagnosticsMode) {
                                            "BUILT_IN" -> "Режим: встроенный токен приложения"
                                            "CUSTOM" -> if (diagnosticsConnected) "Режим: ваш GitHub PAT подключён" else "Режим: свой GitHub PAT не подключён"
                                            else -> "Режим: диагностика отключена"
                                        }
                                    )
                                    Text("ID установки: ${diagnostics.installationId}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        if (diagnosticsConnected) {
                                            "Автоотправка включена: ошибки — сразу, обычные логи — примерно раз в 15 минут. Очередь хранится локально до подтверждённой отправки."
                                        } else {
                                            "Отправка остановлена. Накопленные журналы остаются на устройстве."
                                        },
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    when (diagnosticsMode) {
                                        "BUILT_IN" -> {
                                            OutlinedButton(
                                                onClick = {
                                                    diagnostics.useCustomMode()
                                                    diagnosticsMode = diagnostics.mode()
                                                    diagnosticsStatus = "Введите свой GitHub PAT"
                                                },
                                                modifier = Modifier.fillMaxWidth()
                                            ) { Text("Использовать свой токен") }
                                            OutlinedButton(
                                                onClick = {
                                                    diagnostics.disable()
                                                    diagnosticsMode = diagnostics.mode()
                                                    diagnosticsStatus = "Диагностика отключена; очередь сохранена"
                                                },
                                                modifier = Modifier.fillMaxWidth()
                                            ) { Text("Отключить диагностику") }
                                        }
                                        "CUSTOM" -> {
                                            if (diagnosticsConnected) {
                                                OutlinedButton(
                                                    onClick = {
                                                        diagnostics.useBuiltIn()
                                                        diagnosticsMode = diagnostics.mode()
                                                        diagnosticsStatus = "Встроенная диагностика включена"
                                                    },
                                                    modifier = Modifier.fillMaxWidth()
                                                ) { Text("Вернуться к встроенному токену") }
                                                OutlinedButton(
                                                    onClick = {
                                                        diagnostics.disable()
                                                        diagnosticsMode = diagnostics.mode()
                                                        diagnosticsStatus = "Диагностика отключена; очередь сохранена"
                                                    },
                                                    modifier = Modifier.fillMaxWidth()
                                                ) { Text("Отключить диагностику") }
                                            } else {
                                                OutlinedTextField(
                                                    value = githubTokenInput,
                                                    onValueChange = { githubTokenInput = it.trim() },
                                                    label = { Text("GitHub Personal Access Token") },
                                                    visualTransformation = PasswordVisualTransformation(),
                                                    singleLine = true,
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                                Button(
                                                    onClick = {
                                                        lifecycleScope.launch {
                                                            connectingGithub = true
                                                            diagnosticsStatus = "Проверяем доступ к MailChat-Diagnostics..."
                                                            try {
                                                                diagnostics.connect(githubTokenInput)
                                                                githubTokenInput = ""
                                                                diagnosticsMode = diagnostics.mode()
                                                                diagnosticsStatus = "Ваш токен подключён и сохранён зашифрованно на этой установке."
                                                                logger.info("GitHub diagnostics connected")
                                                            } catch (e: Exception) {
                                                                diagnosticsStatus = e.message ?: "Не удалось подключить GitHub"
                                                            } finally {
                                                                connectingGithub = false
                                                            }
                                                        }
                                                    },
                                                    enabled = githubTokenInput.isNotBlank() && !connectingGithub,
                                                    modifier = Modifier.fillMaxWidth()
                                                ) { Text(if (connectingGithub) "Проверка..." else "Подключить свой токен") }
                                                OutlinedButton(
                                                    onClick = {
                                                        diagnostics.disable()
                                                        diagnosticsMode = diagnostics.mode()
                                                        diagnosticsStatus = "Диагностика отключена; очередь сохранена"
                                                    },
                                                    modifier = Modifier.fillMaxWidth()
                                                ) { Text("Отключить диагностику") }
                                            }
                                        }
                                        else -> {
                                            Button(
                                                onClick = {
                                                    diagnostics.useBuiltIn()
                                                    diagnosticsMode = diagnostics.mode()
                                                    diagnosticsStatus = "Встроенная диагностика включена"
                                                },
                                                modifier = Modifier.fillMaxWidth(),
                                                enabled = BuildConfig.DIAGNOSTICS_GITHUB_TOKEN.isNotBlank()
                                            ) { Text("Включить встроенную диагностику") }
                                            OutlinedButton(
                                                onClick = {
                                                    diagnostics.useCustomMode()
                                                    diagnosticsMode = diagnostics.mode()
                                                },
                                                modifier = Modifier.fillMaxWidth()
                                            ) { Text("Подключить свой токен") }
                                            if (diagnosticsMode == "CUSTOM") {
                                                OutlinedTextField(
                                                    value = githubTokenInput,
                                                    onValueChange = { githubTokenInput = it.trim() },
                                                    label = { Text("GitHub Personal Access Token") },
                                                    visualTransformation = PasswordVisualTransformation(),
                                                    singleLine = true,
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                        }
                                    }
                                    if (diagnosticsStatus.isNotBlank()) Text(diagnosticsStatus, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        "Свой токен должен иметь Contents: Read and write только для MailChat-Diagnostics. Встроенный токен общий для всех установок приложения.",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    HorizontalDivider()
                                }
                            }
                        }
                        Text("Безопасность MC", fontWeight = FontWeight.Bold)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = encryptionEnabled,
                                onCheckedChange = { enabled ->
                                    if (enabled && !McUtFeatureFlags.isRuntimeEnabled(applicationContext)) {
                                        status = "Сначала включите транспорт UT. При включённом E2E открытая отправка запрещена."
                                    } else {
                                        encryptionEnabled = enabled
                                        if (!identity.setEncryptionEnabled(enabled)) {
                                            encryptionEnabled = identity.isEncryptionEnabled()
                                            status = "Не удалось сохранить настройку E2E для текущего профиля."
                                        } else {
                                            status = if (enabled) "E2E включено. Сообщения без подтверждённого ключа собеседника отправляться не будут."
                                                else "E2E выключено. Новые сообщения будут передаваться открытым текстом."
                                            logger.info("MC_E2E_SETTING_CHANGED enabled=$enabled profile=${profileContext.profileId.value}")
                                        }
                                    }
                                }
                            )
                            Text("Сквозное шифрование E2E", fontSize = 14.sp)
                        }
                        Text(
                            if (encryptionEnabled)
                                "Текст новых сообщений шифруется в MC до передачи в UT. В Gmail будет только служебное описание и зашифрованный пакет. Если ключ собеседника отсутствует или изменился, отправка блокируется без открытого fallback. Уже поставленные в очередь передачи сохраняют исходный режим."
                            else
                                "Шифрование выключено: текст остаётся читаемым в MC и в теле Gmail-письма. При первом сообщении ключи автоматически обмениваются через подписанное подтверждение получения. Режим уже поставленных в очередь передач не меняется.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        HorizontalDivider()
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = Color(0xFF171B25),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    "Обновление MC",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        "Проверять обновления автоматически",
                                        color = Color.White,
                                        fontSize = 14.sp
                                    )
                                    Switch(
                                        checked = automaticUpdates,
                                        onCheckedChange = {
                                            automaticUpdates = it
                                            updateManager.setAutomaticEnabled(it)
                                        },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Color.White,
                                            checkedTrackColor = Color(0xFF2878E8),
                                            uncheckedThumbColor = Color(0xFFB8C1CE),
                                            uncheckedTrackColor = Color(0xFF394252)
                                        )
                                    )
                                }
                                HorizontalDivider(color = Color(0xFF343B49))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("Интервал проверки", color = Color.White, fontSize = 14.sp)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        OutlinedTextField(
                                            value = updateIntervalMinutes,
                                            onValueChange = { value ->
                                                updateIntervalMinutes = value.filter(Char::isDigit).take(6)
                                                val parsed = updateIntervalMinutes.toIntOrNull()
                                                if (parsed != null && parsed in 15..525600) {
                                                    updateManager.setAutoUpdateIntervalMinutes(parsed)
                                                    updateStatus = "Интервал сохранён: $parsed мин."
                                                }
                                            },
                                            singleLine = true,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            modifier = Modifier.width(76.dp).height(52.dp),
                                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                                color = Color.White,
                                                textAlign = TextAlign.Center
                                            ),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = Color(0xFF64748B),
                                                unfocusedBorderColor = Color(0xFF465064),
                                                focusedContainerColor = Color(0xFF252C3A),
                                                unfocusedContainerColor = Color(0xFF252C3A),
                                                focusedTextColor = Color.White,
                                                unfocusedTextColor = Color.White
                                            )
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text("мин.", color = Color(0xFFAAB3C2), fontSize = 14.sp)
                                    }
                                }
                                Button(
                                    onClick = {
                                        if (updateDownloadReady && updateManager.pendingUpdate() != null) {
                                            val pending = updateManager.pendingUpdate()
                                            logger.info("MC_UPDATE_INSTALL_BUTTON_CLICK build=" + pending?.latestVersionCode)
                                            val message = updateManager.installPending(this@MainActivity)
                                            if (message == null) {
                                                updateNotice = null
                                                updateStatus = "Обновление передано системному установщику Android."
                                            } else {
                                                updateStatus = message
                                            }
                                        } else {
                                            updateDownloadReady = false
                                            checkForMcUpdate(source = "manual")
                                        }
                                    },
                                    enabled = !updateCheckInProgress,
                                    modifier = Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp)),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (updateCheckInProgress) Color(0xFF394252) else Color(0xFF2878E8),
                                        contentColor = Color.White,
                                        disabledContainerColor = if (updateCheckInProgress) Color(0xFF394252) else Color(0xFF2878E8),
                                        disabledContentColor = Color.White
                                    ),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                                ) {
                                    Box(
                                        Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (updateCheckInProgress && updateDownloadHasTotal) {
                                            Box(
                                                Modifier
                                                    .fillMaxHeight()
                                                    .fillMaxWidth(updateDownloadProgress.coerceIn(0f, 1f))
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .background(Color(0xFF5A9BFA))
                                                    .align(Alignment.CenterStart)
                                            )
                                        }
                                        val buttonText = when {
                                            updateDownloadReady -> "Установить обновление"
                                            updateCheckInProgress && updateDownloadHasTotal ->
                                                "Загрузка обновления — ${mcUpdateProgressPercent((updateDownloadProgress * 10000).toLong(), 10000)}%"
                                            updateCheckInProgress && updateDownloadStarted -> "Загружаем обновление…"
                                            updateCheckInProgress -> "Проверяем обновления…"
                                            else -> "Проверить обновления"
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.Center
                                        ) {
                                            if (!updateCheckInProgress && !updateDownloadReady) {
                                                Icon(
                                                    Icons.Filled.Refresh,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Spacer(Modifier.width(8.dp))
                                            }
                                            Text(buttonText, color = Color.White)
                                        }
                                    }
                                }
                                if (updateStatus.isNotBlank()) {
                                    Text(updateStatus, fontSize = 12.sp, color = Color(0xFFAAB3C2))
                                }
                                HorizontalDivider(color = Color(0xFF343B49))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("Версия MC", fontSize = 12.sp, color = Color(0xFFAAB3C2))
                                    Text(BuildConfig.VERSION_NAME, fontSize = 12.sp, color = Color.White)
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("Номер сборки", fontSize = 12.sp, color = Color(0xFFAAB3C2))
                                    Text(BuildConfig.VERSION_CODE.toString(), fontSize = 12.sp, color = Color.White)
                                }
                            }
                        }
                        if (errorText.isNotBlank()) Text(errorText, color = MaterialTheme.colorScheme.error)
                        if (status.isNotBlank()) Text(status)
                    }
                    selected != null -> {
                        val email = selected!!
                        val chat = chats.firstOrNull { it.email.equals(email, true) } ?: McChat(email)
                        val navigationBarPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                        val nonNavigationBottomPadding = (padding.calculateBottomPadding() - navigationBarPadding).coerceAtLeast(0.dp)
                        Conversation(
                            chat,
                            Modifier.padding(
                                start = padding.calculateStartPadding(layoutDirection),
                                top = padding.calculateTopPadding(),
                                end = padding.calculateEndPadding(layoutDirection),
                                bottom = nonNavigationBottomPadding
                            ),
                            isSyncing = syncInProgress && showMailCheckIndicator,
                            chatMetadataAlphaPercent = chatMetadataAlphaPercent,
                            chatMetadataFontSizeSp = chatMetadataFontSizeSp,
                            chatCardAlphaPercent = chatCardAlphaPercent,
                            chatMessageFontSizeSp = chatMessageFontSizeSp,
                            onRefresh = { syncNow(source = "жест обновления переписки") },
                            onNetworkReport = { networkDiagnostics.report() },
                            onStartP2P = { startP2PTest(it) },
                            onOpenAcousticMonitor = {
                                acousticMonitorVisible = true
                                acousticSignalWaveform = emptyList()
                                acousticSpectrumHistory = emptyList()
                                acousticSignalLevelDb = -90f
                                setAcousticMonitorSampling(acousticMonitorSamplingEnabled(true, audioSettings.enabled), "composer_open")
                            },
                            audioAdapterEnabled = audioSettings.enabled,
                            onMessagesVisible = { visibleMessageIds ->
                                if (appForeground && selected?.equals(email, true) == true) {
                                    val newlyRead = repo.markMessagesRead(email, visibleMessageIds)
                                    if (newlyRead.isNotEmpty()) {
                                        chats = repo.chats()
                                        lifecycleScope.launch {
                                            val app = application as? McApplication ?: return@launch
                                            val runtime = app.ensureUtRuntimeStarted(profileContext) ?: return@launch
                                            val peerNodeId = identity.trustedPeerPublicKey(email)
                                                ?.let(McUtNodeIdentity::fromPublicKey) ?: return@launch
                                            sendPendingStatusReceiptsViaP2P(runtime, email, peerNodeId)
                                        }
                                    }
                                }
                            },
                            onSend = { body, editing ->
                                val outgoing = if (editing == null) {
                                    McMessage(
                                        chatId = email.lowercase(), sender = accountEmail, recipient = email,
                                        text = body, incoming = false, state = DeliveryState.SENDING,
                                        sequence = repo.nextSequence(email.lowercase(), accountEmail)
                                    )
                                } else editing.copy(
                                    text = body, timestamp = System.currentTimeMillis() / 1000L,
                                    version = editing.version + 1L, deleted = false,
                                    sequence = repo.sequenceForMutation(email.lowercase(), accountEmail, editing.protocolMessageId, editing.sequence),
                                    state = DeliveryState.SENDING,
                                    statusUpdatedAtMs = 0L
                                )
                                val updatedChats = chats.map { currentChat ->
                                    if (currentChat.email.equals(email, true)) {
                                        val messages = if (editing == null) currentChat.messages + outgoing
                                        else currentChat.messages.map { if (it.protocolMessageId == editing.protocolMessageId) it.copy(
                                            text = outgoing.text, timestamp = outgoing.timestamp, version = outgoing.version,
                                            deleted = false, sequence = outgoing.sequence,
                                            state = if (it.incoming) DeliveryState.DELIVERED else DeliveryState.SENDING,
                                            statusUpdatedAtMs = if (it.incoming) it.statusUpdatedAtMs else 0L
                                        ) else it }
                                        currentChat.copy(messages = repo.orderedMessages(messages))
                                    } else currentChat
                                }
                                chats = if (updatedChats.any { it.email.equals(email, true) }) updatedChats
                                    else updatedChats + McChat(email, messages = listOf(outgoing))
                                repo.save(chats)
                                sendMessage(email, outgoing, if (editing == null) "text" else "edit") { error ->
                                    val latestChats = repo.chats()
                                    val persistedFailure = latestChats
                                        .firstOrNull { it.email.equals(email, true) }
                                        ?.messages?.firstOrNull { it.id == outgoing.id && it.version == outgoing.version }
                                        ?.takeIf { it.state == DeliveryState.FAILED && it.errorCode == "RECIPIENT_NOT_FOUND" }
                                    chats = latestChats.map { currentChat ->
                                        if (currentChat.email.equals(email, true)) currentChat.copy(
                                            messages = currentChat.messages.map { item ->
                                                if (item.id == outgoing.id && item.version == outgoing.version) {
                                                    if (McUtDeliveryStatePolicy.shouldPreserveSubmitCallback(
                                                            item.state, item.transport, item.statusUpdatedAtMs, error == null
                                                        )
                                                    ) item
                                                    else persistedFailure ?: item.copy(
                                                        state = if (error == null) DeliveryState.SENT else DeliveryState.FAILED,
                                                        transport = if (error == null && item.transport != "ut") "gmail" else item.transport,
                                                        statusUpdatedAtMs = System.currentTimeMillis()
                                                    )
                                                } else item
                                            }
                                        ) else currentChat
                                    }
                                    repo.save(chats)
                                    chats = repo.chats()
                                    val actualTransport = chats.firstOrNull { it.email.equals(email, true) }
                                        ?.messages?.firstOrNull { it.protocolMessageId == outgoing.protocolMessageId && it.version == outgoing.version }?.transport
                                    status = error ?: when (actualTransport) { "ut" -> "Передано в UT; ожидается подтверждение транспорта"; "p2p" -> "Отправлено через P2P"; else -> "Принято Gmail; ожидается подтверждение доставки" }
                                    authChanged++
                                }
                            },
                            onDeleteMessage = { target ->
                                val deleted = target.copy(
                                    text = "", version = target.version + 1L, deleted = true,
                                    sequence = repo.sequenceForMutation(email.lowercase(), accountEmail, target.protocolMessageId, target.sequence),
                                    state = DeliveryState.SENDING,
                                    statusUpdatedAtMs = 0L
                                )
                                chats = chats.map { currentChat ->
                                    if (currentChat.email.equals(email, true)) currentChat.copy(
                                        messages = repo.orderedMessages(currentChat.messages.map { item ->
                                            if (item.protocolMessageId == target.protocolMessageId) item.copy(
                                                text = "", version = deleted.version, deleted = true,
                                                sequence = deleted.sequence,
                                                state = if (item.incoming) DeliveryState.DELIVERED else DeliveryState.SENDING,
                                                statusUpdatedAtMs = if (item.incoming) item.statusUpdatedAtMs else 0L
                                            ) else item
                                        })
                                    ) else currentChat
                                }
                                repo.save(chats)
                                sendMessage(email, deleted, "delete") { error ->
                                    val latestChats = repo.chats()
                                    val persistedFailure = latestChats
                                        .firstOrNull { it.email.equals(email, true) }
                                        ?.messages?.firstOrNull { it.id == deleted.id && it.version == deleted.version }
                                        ?.takeIf { it.state == DeliveryState.FAILED && it.errorCode == "RECIPIENT_NOT_FOUND" }
                                    chats = latestChats.map { currentChat ->
                                        if (currentChat.email.equals(email, true)) currentChat.copy(
                                            messages = currentChat.messages.map { item ->
                                                if (item.id == deleted.id && item.version == deleted.version) {
                                                    if (McUtDeliveryStatePolicy.shouldPreserveSubmitCallback(
                                                            item.state, item.transport, item.statusUpdatedAtMs, error == null
                                                        )
                                                    ) item
                                                    else persistedFailure ?: item.copy(
                                                        state = if (error == null) DeliveryState.SENT else DeliveryState.FAILED,
                                                        transport = if (error == null && item.transport != "ut") "gmail" else item.transport,
                                                        statusUpdatedAtMs = System.currentTimeMillis()
                                                    )
                                                } else item
                                            }
                                        ) else currentChat
                                    }
                                    repo.save(chats)
                                    chats = repo.chats()
                                    status = error ?: "Сообщение удалено"
                                    authChanged++
                                }
                            }
                        )
                    }
                    else -> Column(Modifier.padding(padding).fillMaxSize().padding(12.dp)) {
                        if (token == null) {
                            Text("Добро пожаловать в MC", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                            Text("Подключите Gmail, чтобы начать обмен сообщениями.")
                            Spacer(Modifier.height(12.dp))
                            Button(onClick = { settings = true }) { Text("Подключить Gmail") }
                        } else {
                            val chatListState = rememberLazyListState()
                            val visibleChats = chats
                                .filterNot { chat -> pendingDeleteDeadlines.keys.any { pending -> pending.equals(chat.email, true) } }
                                .sortedByDescending { chat -> chat.messages.maxOfOrNull(McMessage::timestamp) ?: 0L }
                            // Scroll only when the unread incoming-message set changes. Outgoing
                            // edits/status updates must not pull the user's chat list to the top.
                            val unreadIncomingKey = visibleChats.mapNotNull { chat ->
                                val unreadCount = repo.unreadCount(chat)
                                if (unreadCount <= 0) null
                                else {
                                    val latestIncoming = chat.messages
                                        .filter { it.incoming && !it.deleted }
                                        .maxByOrNull(McMessage::timestamp)
                                    Triple(chat.email, latestIncoming?.id.orEmpty(), unreadCount)
                                }
                            }
                            LaunchedEffect(unreadIncomingKey) {
                                if (unreadIncomingKey.isNotEmpty() && visibleChats.isNotEmpty()) {
                                    chatListState.animateScrollToItem(0)
                                    logger.info("Автопрокрутка списка чатов: появились/изменились непрочитанные входящие сообщения; чатов: ${unreadIncomingKey.size}")
                                }
                            }
                            val density = LocalDensity.current
                            Box(
                                Modifier.fillMaxSize().pointerInput(chatListState, syncInProgress, token) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(
                                            requireUnconsumed = false,
                                            pass = PointerEventPass.Initial
                                        )
                                        val startedAtTop = chatListState.firstVisibleItemIndex == 0 &&
                                            chatListState.firstVisibleItemScrollOffset == 0
                                        var totalY = 0f
                                        var totalX = 0f
                                        var pointerDown = true
                                        while (pointerDown) {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                            totalX += change.position.x - change.previousPosition.x
                                            totalY += change.position.y - change.previousPosition.y
                                            pointerDown = change.pressed
                                        }
                                        val refreshThreshold = with(density) { 72.dp.toPx() }
                                        val stillAtTop = chatListState.firstVisibleItemIndex == 0 &&
                                            chatListState.firstVisibleItemScrollOffset == 0
                                        if (
                                            startedAtTop && stillAtTop &&
                                            totalY >= refreshThreshold &&
                                            totalY > kotlin.math.abs(totalX) * 1.25f &&
                                            !syncInProgress && token != null
                                        ) {
                                            syncNow(source = "жест обновления списка чатов")
                                        }
                                    }
                                }
                            ) {
                                LazyColumn(state = chatListState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)) {
                                items(visibleChats, key = { it.email }) { chat ->
                                    val dragOffset = remember(chat.email) { mutableFloatStateOf(0f) }
                                    Card(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                                            .graphicsLayer {
                                                translationX = dragOffset.floatValue
                                                val threshold = size.width * 0.30f
                                                alpha = if (threshold > 0f) 1f - (kotlin.math.abs(dragOffset.floatValue) / threshold).coerceIn(0f, 1f) else 1f
                                            }
                                            .pointerInput(chat.email) {
                                                detectHorizontalDragGestures(
                                                    onHorizontalDrag = { change, amount -> dragOffset.floatValue = (dragOffset.floatValue + amount).coerceAtMost(0f); change.consume() },
                                                    onDragEnd = {
                                                        val threshold = size.width * 0.30f
                                                        if (threshold > 0f && dragOffset.floatValue <= -threshold) {
                                                            val deadline = System.currentTimeMillis() + 5000L
                                                            repo.scheduleChatDeletion(chat.email, deadline)
                                                            pendingDeleteDeadlines[chat.email] = deadline
                                                            logger.info("Диалог скрыт на 5 секунд; доступна отмена: ${chat.email}")
                                                        }
                                                        dragOffset.floatValue = 0f
                                                    },
                                                    onDragCancel = { dragOffset.floatValue = 0f }
                                                )
                                            }
                                            .clickable { selected = chat.email; repo.setLastChat(chat.email) },
                                        shape = RoundedCornerShape(0.dp),
                                        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
                                    ) {
                                        val listTitleLineHeight = (chatMessageFontSizeSp * 1.125f).sp
                                        val listPreviewFontSize = (chatMessageFontSizeSp - 2).coerceAtLeast(1)
                                        val listPreviewLineHeight = (listPreviewFontSize * 1.125f).sp
                                        val listTextAreaHeight = with(LocalDensity.current) {
                                            listTitleLineHeight.toDp() + listPreviewLineHeight.toDp() * 2
                                        }
                                        Row(
                                            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            HeaderAvatar(
                                                chat.avatarUrl,
                                                chat.senderName?.takeIf { it.isNotBlank() } ?: chat.title,
                                                size = listTextAreaHeight,
                                                endPadding = 0.dp
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Column(
                                                Modifier.weight(1f).heightIn(min = listTextAreaHeight).padding(end = 8.dp),
                                                verticalArrangement = Arrangement.Top
                                            ) {
                                                Text(
                                                    chat.title,
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontSize = chatMessageFontSizeSp.sp,
                                                    lineHeight = listTitleLineHeight,
                                                    color = Color(0xFFF1F5F9),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    chat.messages.lastOrNull()?.text ?: "",
                                                    modifier = Modifier.fillMaxWidth(),
                                                    color = Color(0xFF9EADBC).copy(alpha = 0.85f),
                                                    fontWeight = FontWeight.Normal,
                                                    fontSize = listPreviewFontSize.sp,
                                                    lineHeight = listPreviewLineHeight,
                                                    minLines = 2,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Column(
                                                modifier = Modifier.widthIn(min = 40.dp).height(listTextAreaHeight),
                                                horizontalAlignment = Alignment.End
                                            ) {
                                                Text(
                                                    chat.messages.lastOrNull()?.let { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(it.timestamp * 1000L)) } ?: "",
                                                    color = Color(0xFF8FA1B3),
                                                    fontSize = 11.sp,
                                                    maxLines = 1
                                                )
                                                Spacer(Modifier.weight(1f))
                                                val unreadCount = repo.unreadCount(chat)
                                                if (unreadCount > 0) {
                                                    Text(
                                                        if (unreadCount > 99) "99+" else unreadCount.toString(),
                                                        color = Color(0xFF55D68B),
                                                        fontSize = chatMessageFontSizeSp.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                }
                                if (syncInProgress && showMailCheckIndicator) {
                                    Surface(
                                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                                        color = Navy.copy(alpha = 0.85f),
                                        shape = RoundedCornerShape(20.dp),
                                        shadowElevation = 4.dp
                                    ) {
                                        Row(
                                            Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                            Spacer(Modifier.width(8.dp))
                                            Text("Проверяем почту...", fontSize = 12.sp, color = Color.White)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            profileToRename?.let { profile ->
                AlertDialog(
                    onDismissRequest = { profileToRename = null },
                    title = { Text("Переименовать профиль") },
                    text = {
                        OutlinedTextField(
                            value = profileNameInput,
                            onValueChange = { value -> if (value.length <= 64) profileNameInput = value },
                            label = { Text("Название профиля") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    },
                    confirmButton = {
                        TextButton(
                            enabled = profileNameInput.trim().isNotEmpty(),
                            onClick = {
                                try {
                                    profileManager.rename(profile.id, profileNameInput)
                                    profileRecords = profileManager.profiles()
                                    profileToRename = null
                                    profileManagementStatus = "Название профиля обновлено."
                                    logger.info("MC_PROFILE_RENAMED profileId=${profile.id.value}")
                                } catch (error: Exception) {
                                    profileManagementStatus = error.message ?: "Не удалось переименовать профиль"
                                    logger.error("MC_PROFILE_RENAME_FAILED profileId=${profile.id.value} reason=${profileManagementStatus.take(160)}")
                                }
                            }
                        ) { Text("Сохранить") }
                    },
                    dismissButton = {
                        TextButton(onClick = { profileToRename = null }) { Text("Отмена") }
                    }
                )
            }
            profileToDelete?.let { profile ->
                AlertDialog(
                    onDismissRequest = { profileToDelete = null },
                    title = { Text("Удалить профиль «${profile.displayName}»?") },
                    text = {
                        Text(
                            "Действие необратимо. Будут удалены переписки и локальные настройки этого профиля, OAuth-данные Google, ключи и доверенные контакты, P2P-состояние и файлы UT. Задания и уведомления профиля будут отменены. Основной профиль прежней установки защищён и не удаляется."
                        )
                    },
                    confirmButton = {
                        TextButton(
                            enabled = deletingProfileId == null,
                            onClick = {
                                val target = profile
                                profileToDelete = null
                                deletingProfileId = target.id
                                lifecycleScope.launch {
                                    try {
                                        val failures = withContext(Dispatchers.IO) {
                                            profileManager.delete(target.id)
                                        }
                                        profileRecords = profileManager.profiles()
                                        profileManagementStatus = if (failures.isEmpty()) {
                                            "Профиль удалён, его хранилища очищены."
                                        } else {
                                            "Профиль удалён из списка, но очистка части данных не удалась. Проверьте журнал диагностики."
                                        }
                                        logger.info("MC_PROFILE_DELETE_COMPLETED profileId=${target.id.value} cleanupFailures=${failures.size}")
                                    } catch (error: Exception) {
                                        profileManagementStatus = error.message ?: "Не удалось удалить профиль"
                                        logger.error("MC_PROFILE_DELETE_FAILED profileId=${target.id.value} reason=${profileManagementStatus.take(160)}")
                                    } finally {
                                        deletingProfileId = null
                                        profileRecords = profileManager.profiles()
                                    }
                                }
                            }
                        ) { Text("Удалить навсегда") }
                    },
                    dismissButton = {
                        TextButton(onClick = { profileToDelete = null }) { Text("Отмена") }
                    }
                )
            }
            if (showCreateProfile) {
                AlertDialog(
                    onDismissRequest = {
                        showCreateProfile = false
                        profileCreationError = ""
                    },
                    title = { Text("Новый профиль") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Будет создано отдельное хранилище для переписок, ключей и сетевых данных. Текущий профиль останется активным.")
                            OutlinedTextField(
                                value = newProfileName,
                                onValueChange = { value ->
                                    if (value.length <= 64) {
                                        newProfileName = value
                                        profileCreationError = ""
                                    }
                                },
                                label = { Text("Название профиля") },
                                singleLine = true,
                                isError = profileCreationError.isNotBlank(),
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (profileCreationError.isNotBlank()) {
                                Text(
                                    profileCreationError,
                                    color = MaterialTheme.colorScheme.error,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(
                            enabled = newProfileName.trim().isNotEmpty(),
                            onClick = {
                                val name = newProfileName.trim()
                                try {
                                    val created = profileManager.createProfile(name)
                                    profileRecords = profileManager.profiles()
                                    logger.info(
                                        "MC_PROFILE_CREATED profileId=${created.profileId.value} " +
                                            "legacyOwner=${created.usesLegacyIdentityStorage} active=${created.profileId == profileContext.profileId}"
                                    )
                                    showCreateProfile = false
                                    newProfileName = ""
                                    profileCreationError = ""
                                } catch (error: Exception) {
                                    profileCreationError = error.message ?: "Не удалось создать профиль"
                                    logger.error("MC_PROFILE_CREATE_FAILED reason=${profileCreationError.take(160)}")
                                }
                            }
                        ) { Text("Создать") }
                    },
                    dismissButton = {
                        TextButton(onClick = {
                            showCreateProfile = false
                            profileCreationError = ""
                        }) { Text("Отмена") }
                    }
                )
            }
            if (showNew) {
                var email by remember { mutableStateOf("") }
                var displayName by remember { mutableStateOf("") }
                AlertDialog(
                    onDismissRequest = { showNew = false },
                    shape = RoundedCornerShape(28.dp),
                    tonalElevation = 6.dp,
                    title = { Text("Новый чат") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedTextField(
                                value = displayName,
                                onValueChange = { displayName = it },
                                label = { Text("Имя") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = email,
                                onValueChange = { email = it },
                                label = { Text("Gmail собеседника") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    },
                    confirmButton = { TextButton(onClick = {
                    if (email.contains("@")) {
                        val normalized = email.trim().lowercase()
                        val manualName = displayName.trim()
                        repo.restoreChat(normalized)
                        val updated = if (chats.none { it.email.equals(normalized, true) }) {
                            chats + McChat(normalized, title = manualName.ifBlank { normalized }, nameManuallySet = manualName.isNotBlank())
                        } else chats.map { existing ->
                            if (existing.email.equals(normalized, true)) existing.copy(
                                title = manualName.ifBlank { existing.senderName ?: normalized },
                                nameManuallySet = manualName.isNotBlank()
                            ) else existing
                        }
                        chats = updated
                        repo.save(updated)
                        selected = normalized
                        repo.setLastChat(normalized)
                        showNew = false
                    }
                }) { Text("Добавить") } },
                    dismissButton = { TextButton(onClick = { showNew = false }) { Text("Отмена") } }
                )
            }
        if (editContactProfile && selectedChat != null) {
            AlertDialog(
                onDismissRequest = { editContactProfile = false },
                title = { Text("Профиль собеседника") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(selectedChat.email, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedTextField(value = contactName, onValueChange = { contactName = it },
                            label = { Text("Имя") }, singleLine = true)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val name = contactName.trim()
                        val updated = chats.map { chat ->                            if (chat.email.equals(selectedChat.email, true)) {
                                if (name.isBlank()) chat.copy(title = chat.senderName ?: chat.email, nameManuallySet = false)
                                else chat.copy(title = name, nameManuallySet = true)
                            } else chat
                        }
                        chats = updated
                        repo.save(updated)
                        editContactProfile = false
                    }) { Text("Сохранить") }
                },
                dismissButton = { TextButton(onClick = { editContactProfile = false }) { Text("Отмена") } }
            )
        }
        pendingPeerTrust?.let { pending ->
            val isRotation = pending.previousPublicKey != null
            AlertDialog(
                onDismissRequest = { pendingPeerTrust = null },
                title = { Text(if (isRotation) "Ключ собеседника изменился" else "Подтвердить ключ собеседника") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(pending.peerEmail, fontWeight = FontWeight.SemiBold)
                        if (isRotation) {
                            Text("Текущий fingerprint:")
                            Text(McPeerTrustPolicy.fingerprint(pending.previousPublicKey!!), fontWeight = FontWeight.Bold)
                        }
                        Text("Полученный fingerprint:")
                        Text(McPeerTrustPolicy.fingerprint(pending.publicKey), fontWeight = FontWeight.Bold)
                        Text(
                            if (isRotation)
                                "Смена ключа может означать переустановку приложения или подмену личности. Сверьте новый fingerprint с собеседником по независимому каналу. Не подтверждайте его только на основании письма."
                            else
                                "Первое подключение P2P требует проверки личности. Сверьте fingerprint с собеседником по независимому каналу. Подпись письма сама по себе не доказывает, что ключ принадлежит этому адресу."
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val saved = identity.pinPeerPublicKey(
                            pending.peerEmail, pending.publicKey, pending.previousPublicKey
                        )
                        pendingPeerTrust = null
                        if (saved) {
                            logger.info("P2P_PEER_KEY_PINNED peer=${pending.peerEmail} fingerprint=${McPeerTrustPolicy.fingerprint(pending.publicKey)} rotation=$isRotation")
                            startP2PTest(pending.peerEmail)
                        } else {
                            p2pStatus = "Не удалось закрепить ключ. Ключ мог измениться повторно; повторите проверку."
                        }
                    }) { Text(if (isRotation) "Подтвердить замену" else "Доверять ключу") }
                },
                dismissButton = {
                    TextButton(onClick = { pendingPeerTrust = null }) { Text("Отмена") }
                }
            )
        }
        pendingAcousticTrustResetPeer.takeIf { it.isNotBlank() }?.let { peerEmail ->
            val pinnedKey = identity.trustedPeerPublicKey(peerEmail)
            AlertDialog(
                onDismissRequest = { pendingAcousticTrustResetPeer = "" },
                title = { Text("Сбросить доверие к собеседнику?") },
                text = {
                    Text(
                        "Будут удалены сохранённые Ed25519- и X25519-ключи для $peerEmail. " +
                            "Текущий fingerprint: ${pinnedKey?.let(McPeerTrustPolicy::fingerprint) ?: "не найден"}. " +
                            "Следующее акустическое подключение примет новый ключ только как новое TOFU-знакомство. " +
                            "Делайте это лишь если вы лично подтвердили переустановку/сброс устройства собеседника. " +
                            "Удаление ключа ослабляет защиту от подмены до повторного закрепления."
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = pinnedKey != null,
                        onClick = {
                            val expected = pinnedKey
                            val cleared = expected != null && identity.forgetPeerKeys(peerEmail, expected)
                            pendingAcousticTrustResetPeer = ""
                            logger.info("ACOUSTIC_PEER_TRUST_RESET peer=$peerEmail cleared=$cleared")
                            if (cleared) {
                                acousticUiStage = "idle"
                                acousticUiStatus = "Старый ключ удалён по явной команде. Запустите новое акустическое знакомство."
                                acousticUiPeerNodeId = ""
                                lifecycleScope.launch {
                                    (application as? McApplication)?.ensureUtRuntimeStarted(profileContext)
                                        ?.adapter(DmtOfdmAudioAdapter.ADAPTER_ID)
                                        ?.let { (it as? DmtOfdmAudioAdapter)?.markConnectionLost("peer_trust_reset") }
                                }
                            }
                        }
                    ) { Text("Удалить ключи") }
                },
                dismissButton = {
                    TextButton(onClick = { pendingAcousticTrustResetPeer = "" }) { Text("Отмена") }
                }
            )
        }
        updateNotice?.let { available ->
            AlertDialog(
                onDismissRequest = { updateNotice = null },
                title = { Text("Доступно обновление MC") },
                text = {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("Установлена версия ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}). Новая версия: ${available.latestVersionName} (build ${available.latestVersionCode}).")
                        Text("Что изменилось:", fontWeight = FontWeight.Bold)
                        available.history.forEach { entry ->
                            HorizontalDivider()
                            Text("${entry.versionName} — build ${entry.versionCode}", fontWeight = FontWeight.SemiBold)
                            if (entry.added.isNotEmpty()) {
                                Text("Добавлено", fontWeight = FontWeight.Medium, color = Blue)
                                entry.added.forEach { item -> Text("• $item", fontSize = 13.sp) }
                            }
                            if (entry.fixed.isNotEmpty()) {
                                Text("Исправлено", fontWeight = FontWeight.Medium, color = Blue)
                                entry.fixed.forEach { item -> Text("• $item", fontSize = 13.sp) }
                            }
                            if (entry.changed.isNotEmpty()) {
                                Text("Изменено", fontWeight = FontWeight.Medium, color = Blue)
                                entry.changed.forEach { item -> Text("• $item", fontSize = 13.sp) }
                            }
                            if (entry.added.isEmpty() && entry.fixed.isEmpty() && entry.changed.isEmpty()) {
                                Text("Описание изменений для этой сборки отсутствует.", fontSize = 13.sp)
                            }
                        }
                        Text("APK проверен по SHA-256 и подписи установленного приложения. Для продолжения потребуется подтверждение Android.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        logger.info("MC_UPDATE_INSTALL_CONFIRM version=" + updateNotice?.latestVersionName + " build=" + updateNotice?.latestVersionCode)
                        val message = updateManager.installPending(this@MainActivity)
                        if (message == null) updateNotice = null else updateStatus = message
                    }) { Text("Установить") }
                },
                dismissButton = { TextButton(onClick = {
                    logger.info("MC_UPDATE_INSTALL_DEFERRED build=" + updateNotice?.latestVersionCode)
                    updateNotice = null
                }) { Text("Позже") } }
            )
        }
    }


    }

    @Composable
    private fun NetworkDiagnosticsScreen(
        snapshot: McNetworkSnapshot,
        modifier: Modifier = Modifier,
        peerEmail: String,
        p2pStatus: String,
        p2pResults: String,
        remoteReport: String,
        onPeerEmailChange: (String) -> Unit,
        onStartP2P: (String) -> Unit,
        onStopP2P: () -> Unit
    ) {
        var deviceDetails by remember { mutableStateOf(false) }
        var connectionDetails by remember { mutableStateOf(false) }
        var ipDetails by remember { mutableStateOf(false) }
        var probeDetails by remember { mutableStateOf(false) }
        var reportDetails by remember { mutableStateOf(false) }
        val statusLower = p2pStatus.lowercase(Locale.ROOT)
        val waiting = activeP2PTest != null
        val reportReceived = remoteReport.isNotBlank()
        val probesDone = p2pResults.isNotBlank()
        val connected = statusLower.contains("прямое соединение подтверждено") && !statusLower.contains("не подтверждено")
        val failed = !waiting && (statusLower.contains("не удалось") || statusLower.contains("истекло") || statusLower.contains("не подтверждено"))
        val accent = when { connected -> Color(0xFF35C98A); failed -> Color(0xFFFF7272); waiting -> Color(0xFFFFC45C); else -> Color(0xFF65A9F5) }
        val updated = if (snapshot.updatedAt > 0) java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(snapshot.updatedAt)) else "—"

        Column(
            modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Live network overview
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF17283B)),
                shape = RoundedCornerShape(22.dp)
            ) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("СЕТЬ MC", color = Color(0xFF9FB5CA), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                            Text(snapshot.networkType.ifBlank { "Сеть определяется" }, color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                            Text("Обновлено: $updated", color = Color(0xFFB7C7D6), fontSize = 12.sp)
                        }
                        if (snapshot.checking) CircularProgressIndicator(Modifier.size(24.dp), color = Color(0xFF65A9F5), strokeWidth = 2.dp)
                        else Surface(color = Color(0xFF24445F), shape = CircleShape) {
                            Text("LIVE", Modifier.padding(horizontal = 11.dp, vertical = 6.dp), color = Color(0xFFB9DCFF), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        NetworkMetric("ИНТЕРНЕТ", snapshot.internet, Modifier.weight(1f))
                        NetworkMetric("VPN", snapshot.vpn, Modifier.weight(1f))
                    }
                    Text("Параметры обновляются автоматически — экран перезапускать не нужно.", color = Color(0xFFB7C7D6), fontSize = 12.sp)
                }
            }

            Text("P2P СОЕДИНЕНИЕ", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing = 1.2.sp)
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(20.dp)
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                when { connected -> "Прямой путь найден"; failed -> "Проверка завершена"; waiting -> "Проверяем устройства"; reportReceived -> "Отчёт второго телефона получен"; else -> "Готово к проверке" },
                                fontSize = 19.sp, fontWeight = FontWeight.Bold
                            )
                            Text(
                                when { connected -> "Есть подтверждённый ответ по прямому каналу"; failed -> "Посмотрите причину ниже и попробуйте ещё раз"; waiting -> "Ожидаем обмен отчётами и проверяем кандидаты"; reportReceived -> "Можно посмотреть параметры второго устройства"; else -> "Нужен адрес MC второго телефона" },
                                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp
                            )
                        }
                        Surface(color = accent.copy(alpha = 0.15f), shape = CircleShape) {
                            Text(when { connected -> "OK"; failed -> "!"; waiting -> "…"; reportReceived -> "2/2"; else -> "—" },
                                Modifier.padding(horizontal = 13.dp, vertical = 8.dp), color = accent, fontWeight = FontWeight.Bold)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NetworkMetric("ЭТОТ ТЕЛЕФОН", snapshot.deviceModel.ifBlank { "Устройство" }, Modifier.weight(1f))
                        NetworkMetric("ВТОРОЙ ТЕЛЕФОН", if (reportReceived) "Отчёт получен" else "Ожидает ответа", Modifier.weight(1f))
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        NetworkStage("1", "Запрос отправлен", waiting || reportReceived || probesDone || connected || failed)
                        NetworkStage("2", "Ответный отчёт получен", reportReceived)
                        NetworkStage("3", "Прямые TCP / UDP-пробы", probesDone)
                        NetworkStage("4", "Прямая связь подтверждена", connected)
                    }
                    OutlinedTextField(
                        value = peerEmail,
                        onValueChange = onPeerEmailChange,
                        label = { Text("Gmail второго телефона") },
                        placeholder = { Text("name@gmail.com") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    )
                    Button(
                        onClick = { onStartP2P(peerEmail) },
                        enabled = token != null && peerEmail.contains("@") && !waiting,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        shape = RoundedCornerShape(15.dp)
                    ) {
                        if (waiting) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text("Выполняется проверка…")
                        } else Text(if (probesDone || reportReceived || failed || connected) "Повторить проверку P2P" else "Проверить P2P")
                    }
                    OutlinedButton(
                        onClick = onStopP2P,
                        enabled = waiting || connected,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Стоп · разорвать P2P-соединение") }
                    Text(p2pStatus, color = if (failed) Color(0xFFFF7272) else MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    if (p2pResults.isNotBlank()) {
                        HorizontalDivider()
                        Text("РЕЗУЛЬТАТЫ ПРОБ", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing = 1.sp)
                        p2pResults.lines().forEach { line ->
                            if (line.isNotBlank()) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                    val ok = line.contains("success=true", true) || line.contains("успеш", true) || line.contains("доступ", true)
                                    Text(if (ok) "●" else "○", color = if (ok) Color(0xFF35C98A) else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 9.dp, top = 1.dp))
                                    Text(line, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            Text("СЕТЬ ЭТОГО ТЕЛЕФОНА", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing = 1.2.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                NetworkMetric("ЛОКАЛЬНЫЙ IPv4", snapshot.localIpv4, Modifier.weight(1f))
                NetworkMetric("ПУБЛИЧНЫЙ IPv4", snapshot.publicIpv4, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                NetworkMetric("ЛОКАЛЬНЫЙ IPv6", snapshot.localIpv6, Modifier.weight(1f))
                NetworkMetric("ПУБЛИЧНЫЙ IPv6", snapshot.publicIpv6, Modifier.weight(1f))
            }

            NetworkExpandable("IP и интерфейсы", ipDetails, { ipDetails = it }) {
                NetworkRow("Локальный IPv4", snapshot.localIpv4)
                NetworkRow("Локальный IPv6", snapshot.localIpv6)
                NetworkRow("Публичный IPv4", snapshot.publicIpv4)
                NetworkRow("Публичный IPv6", snapshot.publicIpv6)
                NetworkRow("Интерфейс", snapshot.interfaceName)
                NetworkRow("MTU", snapshot.mtu)
                NetworkRow("Маршруты / шлюз", snapshot.routes)
            }
            NetworkExpandable("Проверки сети и NAT", probeDetails, { probeDetails = it }) {
                NetworkRow("TCP/443", snapshot.tcp443)
                NetworkRow("UDP", snapshot.udp)
                NetworkRow("STUN endpoint", snapshot.stunEndpoint)
                NetworkRow("Результаты STUN-серверов", snapshot.stunDetails)
                NetworkRow("RTT до STUN", snapshot.rttMs)
                NetworkRow("NAT / CGNAT", snapshot.nat)
                NetworkRow("P2P-кандидаты", snapshot.p2pCandidates)
                NetworkRow("Ограничения", snapshot.restrictions)
            }
            NetworkExpandable("Подключение и маршрутизация", connectionDetails, { connectionDetails = it }) {
                NetworkRow("Тип сети", snapshot.networkType)
                NetworkRow("Интернет", snapshot.internet)
                NetworkRow("Уровень сигнала", snapshot.signalStrength)
                NetworkRow("Скорость вниз (оценка Android)", snapshot.downstreamBandwidth)
                NetworkRow("Скорость вверх (оценка Android)", snapshot.upstreamBandwidth)
                NetworkRow("Тарифицируемая сеть", snapshot.metered)
                NetworkRow("VPN", snapshot.vpn)
                NetworkRow("Прокси", snapshot.proxy)
                NetworkRow("DNS-серверы", snapshot.dnsServers)
            }
            NetworkExpandable("Устройство и версия MC", deviceDetails, { deviceDetails = it }) {
                NetworkRow("Модель", snapshot.deviceModel)
                NetworkRow("Android", snapshot.androidVersion)
                NetworkRow("Версия MC", snapshot.appVersion)
                NetworkRow("Время снимка", updated)
            }
            if (remoteReport.isNotBlank()) {
                NetworkExpandable("Полный отчёт второго телефона", reportDetails, { reportDetails = it }) {
                    Text(remoteReport, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(
                "Важно: STUN подтверждает исходящий UDP и внешний endpoint, но сам по себе не доказывает доступность входящего соединения. P2P считается успешным только после реального ответа второго телефона. Фоновый автоответ может задерживаться ограничениями Android.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    @Composable
    private fun NetworkMetric(label: String, value: String, modifier: Modifier = Modifier) {
        Surface(modifier, color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f), shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(label, fontSize = 9.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing = 0.5.sp)
                Text(value.ifBlank { "Не определено" }, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    @Composable
    private fun NetworkStage(number: String, title: String, done: Boolean) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(color = if (done) Color(0xFF35C98A).copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant, shape = CircleShape) {
                Text(if (done) "✓" else number, Modifier.padding(horizontal = 9.dp, vertical = 5.dp), color = if (done) Color(0xFF35C98A) else MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            Text(title, Modifier.padding(start = 10.dp).weight(1f), fontSize = 13.sp, color = if (done) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if (done) "Готово" else "Ожидание", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    @Composable
    private fun NetworkExpandable(title: String, expanded: Boolean, onExpandedChange: (Boolean) -> Unit, content: @Composable ColumnScope.() -> Unit) {
        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(Modifier.fillMaxWidth().clickable { onExpandedChange(!expanded) }, verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text(if (expanded) "Свернуть  −" else "Подробнее  +", color = Blue, fontSize = 12.sp)
                }
                if (expanded) content()
            }
        }
    }

    @Composable
    private fun NetworkGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(title, fontWeight = FontWeight.Bold)
                content()
            }
        }
    }

    @Composable
    private fun NetworkRow(label: String, value: String) {
        Column(Modifier.fillMaxWidth()) {
            Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, fontSize = 14.sp)
        }
    }

    @Composable
    private fun AcousticMonitorCard(
        sessionId: String,
        stage: String,
        status: String,
        peer: String,
        profile: String,
        startedAt: Long,
        events: List<String>,
        waveform: List<Float>,
        spectrumHistory: List<List<Float>>,
        signalLevelDb: Float,
        graph: AcousticMonitorGraphUiState,
        localModemState: String,
        peerModemState: String,
        audioEnabled: Boolean,
        onAudioEnabledChange: (Boolean) -> Unit,
        fullscreen: Boolean = false,
        onExitFullscreen: () -> Unit = {},
        onStart: () -> Unit,
        onCancel: () -> Unit,
        onResetPeerTrust: () -> Unit,
        onDismiss: () -> Unit,
        modifier: Modifier = Modifier
    ) {
        var collapsed by remember(sessionId) { mutableStateOf(false) }
        var expanded by remember(sessionId) { mutableStateOf(false) }
        if (expanded && !fullscreen) {
            Dialog(onDismissRequest = { expanded = false; collapsed = true }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                AcousticMonitorCard(
                    sessionId = sessionId, stage = stage,
                    status = status, peer = peer, profile = profile, startedAt = startedAt,
                    events = events, waveform = waveform, spectrumHistory = spectrumHistory,
                    signalLevelDb = signalLevelDb, graph = graph,
                    localModemState = localModemState, peerModemState = peerModemState,
                    audioEnabled = audioEnabled, onAudioEnabledChange = onAudioEnabledChange,
                    fullscreen = true, onExitFullscreen = { expanded = false; collapsed = true },
                    onStart = onStart,
                    onCancel = onCancel,
                    onResetPeerTrust = onResetPeerTrust,
                    onDismiss = onDismiss, modifier = Modifier.fillMaxSize()
                )
            }
        }
        val active = stage !in setOf("idle", "failed", "cancelled", "completed")
        val complete = stage == "completed"
        val failed = stage in setOf("failed", "cancelled")
        val accent = if (complete) Color(0xFF35C98A) else if (failed) Color(0xFFFF7272) else Color(0xFF65A9F5)
        val now by produceState(System.currentTimeMillis(), sessionId, stage) {
            while (stage !in setOf("failed", "cancelled", "completed")) {
                value = System.currentTimeMillis()
                delay(1_000L)
            }
        }
        val seconds = ((now - startedAt).coerceAtLeast(0L) / 1000L)
        val timer = "%02d:%02d:%02d".format(Locale.US, seconds / 3600, (seconds / 60) % 60, seconds % 60)
        val label = when (stage) {
            "starting_listener" -> "Запускаем акустический приёмник"
            "listening" -> "Акустический приёмник активен · ожидаем сигнал"
            "completed" -> "Акустический P2P-чат подключён"
            "cancelled" -> "Тест остановлен"
            "failed" -> "Ошибка акустического обмена"
            else -> "Ожидание акустического канала"
        }
        if (collapsed) {
            Surface(
                modifier = modifier.fillMaxWidth().clickable { expanded = true },
                color = Color(0xFF285F78),
                shape = RoundedCornerShape(7.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 30.dp).padding(horizontal = 11.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.AudioFile, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(7.dp))
                    Text("АКУСТИКА: ${acousticMonitorStatusLabel(stage, status)}", color = Color.White, fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f))
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Раскрыть акустический монитор",
                        tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
        } else {
            Card(
                modifier = if (fullscreen) modifier.fillMaxSize() else modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF132B3C))
            ) {
                Column(
                    Modifier.fillMaxWidth().then(if (fullscreen) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(horizontal = 0.dp, vertical = if (fullscreen) 12.dp else 4.dp),
                    verticalArrangement = Arrangement.spacedBy(if (fullscreen) 8.dp else 4.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0xFF1D3148))
                            .clickable { if (fullscreen) onExitFullscreen() else collapsed = true }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(10.dp).background(accent, CircleShape))
                        Spacer(Modifier.width(10.dp))
                        val channelConnected = localModemState == "Акустический канал установлен"
                        if (channelConnected) Box(Modifier.size(7.dp).background(Color(0xFF35C98A), CircleShape))
                        Text(
                            if (localModemState.isNotBlank()) localModemState else acousticMonitorStatusLabel(stage, status),
                            color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Icon(if (fullscreen) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                            contentDescription = "Свернуть монитор", tint = Color.White)
                    }
                    if (active) LinearProgressIndicator(Modifier.fillMaxWidth(), color = accent, trackColor = Color(0xFF294253))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text("СЕССИЯ", color = Color(0xFF8FA7B9), fontSize = 8.sp, fontWeight = FontWeight.Bold)
                            Text(timer, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("СОБЕСЕДНИК", color = Color(0xFF8FA7B9), fontSize = 8.sp, fontWeight = FontWeight.Bold)
                            Text(peer.ifBlank { "Не определён" }, color = Color.White, fontSize = 10.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Text(status.ifBlank { "Ожидаем звуковые события…" }, color = Color(0xFFD4E0E9), fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Column(Modifier.weight(1f).background(Color(0xFF203D50), RoundedCornerShape(7.dp)).padding(5.dp)) {
                            Text("ЭТОТ ТЕЛЕФОН", color = Color(0xFF8FA7B9), fontSize = 8.sp, fontWeight = FontWeight.Bold)
                            Text(localModemState, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Column(Modifier.weight(1f).background(Color(0xFF203D50), RoundedCornerShape(7.dp)).padding(5.dp)) {
                            Text("СОБЕСЕДНИК · ПОСЛЕДНЕЕ НАБЛЮДЕНИЕ", color = Color(0xFF8FA7B9), fontSize = 8.sp, fontWeight = FontWeight.Bold)
                            Text(peerModemState, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Text(
                        when (graph.mode) {
                            "waveform" -> "Осциллограмма · последние отсчёты"
                            "frequency" -> "Частотный спектр · 1,5–7,3 кГц"
                            else -> "Движущаяся спектрограмма · 1,5–7,3 кГц"
                        },
                        color = Color(0xFF91A9BA), fontSize = 8.sp
                    )
                    Canvas(
                        Modifier.fillMaxWidth().height(if (fullscreen) 276.dp else 106.dp)
                            .clip(RoundedCornerShape(7.dp)).background(Color(0xFF071827))
                            .clickable { graph.onModeChange(nextAcousticGraphMode(graph.mode)) }.padding(5.dp)
                    ) {
                        val grid = Color(0xFF294253)
                        for (line in 1..3) {
                            val y = size.height * line / 4f
                            drawLine(grid, androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), 1.dp.toPx())
                        }
                        if (graph.mode == "waveform") {
                            if (waveform.size > 1) {
                                val mid = size.height / 2f
                                val step = size.width / (waveform.size - 1).toFloat()
                                for (i in 0 until waveform.lastIndex) {
                                    val y1 = mid - (waveform[i] * 3f).coerceIn(-1f, 1f) * mid * 0.9f
                                    val y2 = mid - (waveform[i + 1] * 3f).coerceIn(-1f, 1f) * mid * 0.9f
                                    drawLine(Color(0xFF20D6E8), androidx.compose.ui.geometry.Offset(i * step, y1),
                                        androidx.compose.ui.geometry.Offset((i + 1) * step, y2), 2.dp.toPx())
                                }
                            }
                        } else if (graph.mode == "frequency" && spectrumHistory.isNotEmpty()) {
                            val bins = spectrumHistory.last()
                            if (bins.size > 1) {
                                val stepX = size.width / (bins.size - 1).toFloat()
                                val points = bins.mapIndexed { index, value ->
                                    androidx.compose.ui.geometry.Offset(index * stepX,
                                        size.height * (1f - AcousticSpectrumScale.intensity(value)).coerceIn(0.02f, 0.98f))
                                }
                                val path = androidx.compose.ui.graphics.Path().apply {
                                    moveTo(points.first().x, size.height)
                                    points.forEach { lineTo(it.x, it.y) }
                                    lineTo(points.last().x, size.height)
                                    close()
                                }
                                drawPath(path, brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                                    listOf(Color(0xFFFFD166).copy(alpha = 0.88f), Color(0xFF25D6A2).copy(alpha = 0.62f), Color(0xFF1687E8).copy(alpha = 0.12f))
                                ))
                                for (i in 0 until points.lastIndex) {
                                    val intensity = AcousticSpectrumScale.intensity(bins[i])
                                    drawLine(androidx.compose.ui.graphics.lerp(Color(0xFF1687E8), Color(0xFFFFD166), intensity),
                                        points[i], points[i + 1], 2.2.dp.toPx())
                                }
                            }
                        } else if (spectrumHistory.isNotEmpty()) {
                            val rows = spectrumHistory.takeLast(48)
                            val cellWidth = size.width / rows.size.coerceAtLeast(1)
                            rows.forEachIndexed { x, bins ->
                                bins.forEachIndexed { y, value ->
                                    val intensity = AcousticSpectrumScale.intensity(value)
                                    val color = when {
                                        intensity > 0.65f -> Color(0xFFFFD54F)
                                        intensity > 0.30f -> Color(0xFF25D6A2)
                                        intensity > 0.10f -> Color(0xFF1687E8)
                                        else -> Color(0xFF0B2945)
                                    }
                                    val cellHeight = size.height / bins.size.coerceAtLeast(1)
                                    drawRect(color.copy(alpha = 0.25f + intensity * 0.75f),
                                        topLeft = androidx.compose.ui.geometry.Offset(x * cellWidth, size.height - (y + 1) * cellHeight),
                                        size = androidx.compose.ui.geometry.Size(cellWidth + 1f, cellHeight + 1f))
                                }
                            }
                        } else {
                            drawLine(Color(0xFF537086), androidx.compose.ui.geometry.Offset(0f, size.height / 2f),
                                androidx.compose.ui.geometry.Offset(size.width, size.height / 2f), 1.dp.toPx())
                        }
                    }
                    if (graph.mode == "frequency") {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(acousticSpectrumFrequencyLabel(0.0), color = Color(0xFF91A9BA), fontSize = 8.sp)
                            Text(acousticSpectrumFrequencyLabel(15.5), color = Color(0xFF91A9BA), fontSize = 8.sp)
                            Text(acousticSpectrumFrequencyLabel(31.0), color = Color(0xFF91A9BA), fontSize = 8.sp)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Button(
                            onClick = { onAudioEnabledChange(!audioEnabled) },
                            modifier = Modifier.height(28.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (audioEnabled) Color(0xFFB94747) else Color(0xFF23865D)
                            )
                        ) { Text(if (audioEnabled) "Стоп" else "Старт", fontWeight = FontWeight.Bold, fontSize = 10.sp) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Микрофон ${"%.1f".format(Locale.US, signalLevelDb)} дБFS",
                            color = Color(0xFFB9CDDE), fontSize = 9.sp)
                        Text(profile, color = Color(0xFF91A9BA), fontSize = 8.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text("Сеанс ${sessionId.take(8)} · только акустический адаптер; резервный транспорт не используется.",
                        color = Color(0xFF91A9BA), fontSize = 8.sp)
                    val visibleEvents = remember(events) { acousticVisibleLogEvents(events) }
                    if (visibleEvents.isNotEmpty()) {
                        val logState = rememberLazyListState()
                        val isUserDragging by logState.interactionSource.collectIsDraggedAsState()
                        var followTail by remember(sessionId) { mutableStateOf(true) }
                        val atEnd by remember(logState, visibleEvents.size) {
                            derivedStateOf {
                                acousticLogIsAtEnd(
                                    logState.layoutInfo.visibleItemsInfo.lastOrNull()?.index,
                                    visibleEvents.size
                                )
                            }
                        }
                        LaunchedEffect(isUserDragging, atEnd) {
                            followTail = acousticLogFollowAfterInteraction(followTail, isUserDragging, atEnd)
                        }
                        LaunchedEffect(visibleEvents.lastOrNull(), visibleEvents.size, followTail) {
                            if (followTail && visibleEvents.isNotEmpty()) {
                                logState.animateScrollToItem(visibleEvents.lastIndex)
                            }
                        }
                        LazyColumn(
                            state = logState,
                            modifier = Modifier.fillMaxWidth()
                                .heightIn(min = 48.dp, max = if (fullscreen) 260.dp else 112.dp)
                                .background(Color(0xFF071827), RoundedCornerShape(7.dp)).padding(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            items(visibleEvents) { line ->
                                Text(line, color = Color(0xFFD4E0E9), fontSize = if (fullscreen) 11.sp else 8.sp,
                                    lineHeight = if (fullscreen) 15.sp else 10.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun P2PMonitorCard(
        sessionId: String, stage: String, status: String, startedAt: Long,
        transport: String, rttMs: Long?, packetsSent: Int, packetsReceived: Int,
        lostPackets: Int, bytesSent: Long, bytesReceived: Long,
        sendBytesPerSecond: Long, receiveBytesPerSecond: Long, events: List<String>,
        modifier: Modifier = Modifier
    ) {
        var collapsed by remember(sessionId) { mutableStateOf(true) }
        val eventListState = rememberLazyListState()
        LaunchedEffect(sessionId, events.size, collapsed) {
            if (!collapsed && events.isNotEmpty()) eventListState.scrollToItem(events.lastIndex)
        }
        val active = stage in setOf("preparing", "waiting_peer", "request_received", "responding", "probing", "handshaking", "stability")
        val connected = stage == "connected"
        val failed = stage in setOf("failed", "disconnected")
        val accent = if (connected) Color(0xFF35C98A) else if (failed) Color(0xFFFF7272) else Color(0xFF65A9F5)
        val stripColor = if (connected) Color(0xFF168447) else if (failed) Color(0xFF9B3030) else Color(0xFF285F9B)
        val now by produceState(System.currentTimeMillis(), sessionId, stage) {
            while (stage !in setOf("failed", "disconnected")) { value = System.currentTimeMillis(); delay(1_000L) }
        }
        val seconds = ((now - startedAt).coerceAtLeast(0L) / 1000L)
        val timer = "%02d:%02d:%02d".format(Locale.US, seconds / 3600, (seconds / 60) % 60, seconds % 60)
        val label = when (stage) {
            "preparing" -> "Подготовка устройств"
            "waiting_peer" -> "Ожидаем абонента"
            "request_received" -> "Входящий запрос"
            "responding" -> "Отправляем ответ"
            "probing" -> "Проверяем прямые маршруты"
            "handshaking" -> "Проверяем Ed25519 handshake"
            "stability" -> "Проверка устойчивости"
            "connected" -> "Прямое соединение установлено"
            "disconnecting" -> "Завершаем сессию"
            "disconnected" -> "Соединение разорвано"
            "failed" -> "Соединение не установлено"
            else -> "P2P"
        }
        if (collapsed) {
            Surface(
                modifier = modifier.fillMaxWidth().clickable { collapsed = false },
                color = stripColor,
                shape = RoundedCornerShape(7.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 29.dp).padding(horizontal = 11.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.SettingsEthernet, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(7.dp))
                    Text(
                        when {
                            connected -> "P2P: прямое соединение установлено"
                            failed -> "P2P: ${label.lowercase(Locale.ROOT)}"
                            else -> "P2P: ${label.lowercase(Locale.ROOT)}"
                        },
                        color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                    )
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Раскрыть монитор P2P", tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
        } else {
            Card(
                modifier = modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF132B3C))
            ) {
                Column(Modifier.fillMaxWidth().padding(11.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(color = accent.copy(alpha = 0.16f), shape = CircleShape, modifier = Modifier.size(32.dp)) {
                            Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.SettingsEthernet, null, tint = accent) }
                        }
                        Spacer(Modifier.width(9.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("P2P · ПРЯМОЕ СОЕДИНЕНИЕ", color = Color(0xFFB9CDDE), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                            Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Surface(color = accent.copy(alpha = 0.16f), shape = RoundedCornerShape(20.dp)) {
                            Text(if (connected) "УСТАНОВЛЕНО" else if (failed) "ОШИБКА" else "В ПРОЦЕССЕ",
                                Modifier.padding(horizontal = 8.dp, vertical = 4.dp), color = accent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                        }
                        IconButton(onClick = { collapsed = true }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Свернуть монитор P2P", tint = Color(0xFFD4E0E9))
                        }
                    }
                    if (active) LinearProgressIndicator(Modifier.fillMaxWidth(), color = accent, trackColor = Color(0xFF294253))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("ВРЕМЯ СЕССИИ", color = Color(0xFF8FA7B9), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            Text(timer, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("ТРАНСПОРТ", color = Color(0xFF8FA7B9), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            Text(transport.ifBlank { "Определяется" }, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Text(status.ifBlank { "Ожидаем сетевые события…" }, color = Color(0xFFD4E0E9), fontSize = 12.sp, lineHeight = 16.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        P2PMetric("RTT", if (rttMs == null) "—" else rttMs.toString() + " мс")
                        P2PMetric("ПАКЕТЫ ↑", packetsSent.toString())
                        P2PMetric("ПАКЕТЫ ↓", packetsReceived.toString())
                        P2PMetric("ПОТЕРИ", lostPackets.toString())
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        P2PMetric("СКОРОСТЬ ↑", formatP2PRate(sendBytesPerSecond))
                        P2PMetric("СКОРОСТЬ ↓", formatP2PRate(receiveBytesPerSecond))
                        P2PMetric("ТРАФИК ↑", formatP2PBytes(bytesSent))
                        P2PMetric("ТРАФИК ↓", formatP2PBytes(bytesReceived))
                    }
                    Text("Скорость и объём — диагностические UDP-пакеты, не пользовательские сообщения.", color = Color(0xFF91A9BA), fontSize = 9.sp)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "ХОД СОЕДИНЕНИЯ", color = Color(0xFF9FB8C7), fontSize = 9.sp,
                            fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Text("${events.size} событий", color = Color(0xFF8299AA), fontSize = 9.sp)
                    }
                    if (events.isEmpty()) {
                        Surface(color = Color(0xFF102331), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "Сетевые события появятся здесь автоматически",
                                modifier = Modifier.padding(12.dp), color = Color(0xFF9FB8C7), fontSize = 11.sp
                            )
                        }
                    } else {
                        LazyColumn(
                            state = eventListState,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp, max = 156.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF0D202D))
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            items(events.takeLast(120)) { event ->
                                val time = event.substringBefore("  ").take(12)
                                val details = event.substringAfter("  ", event)
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Box(
                                        Modifier.padding(top = 4.dp).size(6.dp)
                                            .clip(CircleShape).background(accent)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Text(time, color = Color(0xFF7FA5BA), fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
                                        Text(details, color = Color(0xFFD4E1E9), fontSize = 10.sp, lineHeight = 14.sp)
                                    }
                                }
                            }
                        }
                    }
                    Text("ID " + sessionId.take(8), color = Color(0xFF8299AA), fontSize = 9.sp)
                }
            }
        }
    }

    private fun formatP2PBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f МБ", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f КБ", bytes / 1024.0)
        else -> "$bytes Б"
    }

    private fun formatP2PRate(bytesPerSecond: Long): String = when {
        bytesPerSecond >= 1024L * 1024L -> String.format(Locale.US, "%.1f МБ/с", bytesPerSecond / (1024.0 * 1024.0))
        bytesPerSecond >= 1024L -> String.format(Locale.US, "%.1f КБ/с", bytesPerSecond / 1024.0)
        else -> "$bytesPerSecond Б/с"
    }

    @Composable
    private fun RowScope.P2PMetric(label: String, value: String) {
        Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1D394B)).padding(7.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = Color(0xFF91A9BA), fontSize = 8.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(value, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }

    @Composable private fun Conversation(
        chat: McChat,
        modifier: Modifier,
        isSyncing: Boolean,
        chatMetadataAlphaPercent: Int,
        chatMetadataFontSizeSp: Int,
        chatCardAlphaPercent: Int,
        chatMessageFontSizeSp: Int,
        onRefresh: () -> Unit,
        onNetworkReport: () -> String,
        onStartP2P: (String) -> Unit,
        onOpenAcousticMonitor: () -> Unit,
        audioAdapterEnabled: Boolean,
        onSend: (String, McMessage?) -> Unit,
        onMessagesVisible: (Set<String>) -> Unit,
        onDeleteMessage: (McMessage) -> Unit
    ) {
        var draft by remember(chat.email) { mutableStateOf(TextFieldValue("")) }
        var editingMessage by remember(chat.email) { mutableStateOf<McMessage?>(null) }
        var actionMessage by remember(chat.email) { mutableStateOf<McMessage?>(null) }
        var actionMenuPosition by remember(chat.email) { mutableStateOf(IntOffset.Zero) }
        val listState = rememberLazyListState()
        val clipboardManager = LocalClipboardManager.current
        val keyboardController = LocalSoftwareKeyboardController.current
        val messageInputFocusRequester = remember { FocusRequester() }
        LaunchedEffect(editingMessage) {
            if (editingMessage != null) {
                messageInputFocusRequester.requestFocus()
                keyboardController?.show()
            }
        }
        val density = LocalDensity.current
        val imeInsets = WindowInsets.ime
        val isImeVisible = imeInsets.getBottom(density) > 0
        val composerBottomPadding = if (isImeVisible) 0.dp else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val keyboardComposerGap = if (isImeVisible) 17.dp else 0.dp
        val chatListBottomPadding = 64.dp + composerBottomPadding + keyboardComposerGap +
            (if (editingMessage != null) 40.dp else 0.dp)
        val baseViewConfiguration = LocalViewConfiguration.current
        val longPressViewConfiguration = remember(baseViewConfiguration) {
            object : ViewConfiguration by baseViewConfiguration {
                override val longPressTimeoutMillis: Long = 600L
            }
        }
        var scrollAfterSend by remember(chat.email) { mutableStateOf(false) }
        val orderedMessages = remember(chat.messages) {
            chat.messages.sortedWith(compareBy<McMessage> { it.orderTimestamp }.thenBy { it.sequence }.thenBy { it.id })
        }
        LaunchedEffect(chat.email, orderedMessages) {
            snapshotFlow {
                listState.layoutInfo.visibleItemsInfo.mapNotNull { item ->
                    orderedMessages.getOrNull(item.index)
                }.filter { message ->
                    message.incoming && !message.deleted && !message.isProcessingError
                }.map { it.id }.toSet()
            }.collect { visibleIds ->
                if (visibleIds.isNotEmpty()) onMessagesVisible(visibleIds)
            }
        }
        var knownIncomingMessageIds by remember(chat.email) {
            mutableStateOf(chat.messages.filter { it.incoming }.map { it.id }.toSet())
        }
        LaunchedEffect(chat.email) { if (orderedMessages.isNotEmpty()) listState.scrollToItem(orderedMessages.lastIndex) }
        LaunchedEffect(chat.email, orderedMessages.size) {
            snapshotFlow { imeInsets.getBottom(density) }.collect {
                val lastIndex = orderedMessages.lastIndex
                if (lastIndex >= 0) listState.scrollToItem(lastIndex)
            }
        }
        LaunchedEffect(chat.email, orderedMessages.map { it.id to it.incoming }) {
            val currentIncomingIds = orderedMessages.filter { it.incoming }.map { it.id }.toSet()
            val newlyReceived = orderedMessages.withIndex().filter { (_, message) ->
                message.incoming && !message.deleted && message.id !in knownIncomingMessageIds
            }
            knownIncomingMessageIds = currentIncomingIds
            if (newlyReceived.isNotEmpty()) {
                val targetIndex = newlyReceived.last().index
                withFrameNanos { }
                withFrameNanos { }
                if (targetIndex in orderedMessages.indices) {
                    listState.animateScrollToItem(targetIndex)
                }
            }
        }
        LaunchedEffect(chat.messages.size) {
            if (scrollAfterSend && orderedMessages.isNotEmpty()) {
                listState.animateScrollToItem(orderedMessages.lastIndex)
                scrollAfterSend = false
            }
        }
        Box(modifier.fillMaxSize().imePadding().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 0.dp)) {
            Box(
                Modifier.fillMaxSize().pointerInput(listState, onRefresh) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val startedAtNewestEnd = !listState.canScrollForward
                        var upwardDistance = 0f
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val deltaY = change.previousPosition.y - change.position.y
                            if (deltaY > 0f) upwardDistance += deltaY
                            else if (deltaY < 0f) upwardDistance = 0f
                        }
                        if (startedAtNewestEnd && upwardDistance >= with(density) { 72.dp.toPx() }) {
                            onRefresh()
                        }
                    }
                }
            ) {
            CompositionLocalProvider(LocalViewConfiguration provides longPressViewConfiguration) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = chatListBottomPadding)
            ) {
                items(orderedMessages, key = { it.id }) { message ->
                    var messageCoordinates by remember(message.id) { mutableStateOf<LayoutCoordinates?>(null) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.incoming) Arrangement.Start else Arrangement.End) {
                        val messageCardColor = if (message.isProcessingError) Color(0xFF3B3024) else if (message.deleted) Color(0xFF293440) else if (message.incoming) Color(0xFF24384A) else Color(0xFF145B49)
                        Surface(
                            modifier = Modifier
                                .widthIn(max = 320.dp)
                                .onGloballyPositioned { messageCoordinates = it }
                                .pointerInput(message.id, message.deleted, message.incoming) {
                                    detectTapGestures(onLongPress = { localPoint ->
                                        val canOpen = !message.deleted && !message.isProcessingError && (message.incoming ||
                                            message.state in setOf(DeliveryState.SENT, DeliveryState.SENT_TO_GMAIL, DeliveryState.PEER_UT_RECEIVED, DeliveryState.DELIVERED, DeliveryState.READ))
                                        if (canOpen) {
                                            actionMenuPosition = messageCoordinates?.localToWindow(localPoint)?.round() ?: IntOffset.Zero
                                            actionMessage = message
                                        }
                                    })
                                }
                                .graphicsLayer(alpha = if (message.deleted) 0.75f else 1f),
                            color = messageCardColor.copy(alpha = chatCardAlphaPercent / 100f),
                            shape = RoundedCornerShape(
                                topStart = 18.dp, topEnd = 18.dp,
                                bottomStart = if (message.incoming) 5.dp else 18.dp,
                                bottomEnd = if (message.incoming) 18.dp else 5.dp
                            )
                        ) {
                            if (message.isProcessingError) {
                                Column(Modifier.widthIn(max = 320.dp).padding(horizontal = 13.dp, vertical = 10.dp)) {
                                    Text("⚠ Не удалось обработать сообщение", color = Color(0xFFFFC56B), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                    Spacer(Modifier.height(5.dp))
                                    Text(message.errorReason.ifBlank { message.text }, color = Color.White, fontSize = 13.sp, lineHeight = 18.sp)
                                    Spacer(Modifier.height(5.dp))
                                    Text("Код: ${message.errorCode}", color = Color(0xFFD8C5A8), fontSize = 11.sp)
                                    Text("Gmail ID: ${message.gmailId}", color = Color(0xFFD8C5A8), fontSize = 10.sp)
                                    TextButton(
                                        onClick = { clipboardManager.setText(AnnotatedString(message.supportDiagnosticText())) },
                                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp)
                                    ) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Скопировать для техподдержки", fontSize = 12.sp)
                                    }
                                }
                            } else if (message.deleted) {
                                Text(
                                    "delete messages",
                                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                    fontSize = 12.sp
                                )
                            } else {
                                Column(
                                    Modifier.widthIn(max = 320.dp)
                                        .width(IntrinsicSize.Max)
                                        .padding(start = 13.dp, end = 13.dp, top = 6.dp, bottom = 3.dp)
                                ) {
                                    if (message.recoveredFromSpam) Text("Сообщение попало в спам и было автоматически добавлено как не спам", fontSize = 10.sp, color = Color(0xFFFFC56B))
                                    Text(
                                        if (!message.incoming && message.state == DeliveryState.FAILED &&
                                            message.errorCode == "RECIPIENT_NOT_FOUND" && message.errorReason.isNotBlank()
                                        ) message.errorReason else message.text,
                                        modifier = if (message.incoming) Modifier else Modifier.align(Alignment.End),
                                        fontSize = chatMessageFontSizeSp.sp,
                                        lineHeight = (chatMessageFontSizeSp * 1.125f).sp,
                                        textAlign = if (message.incoming) TextAlign.Start else TextAlign.End
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        val messageDate = Date(message.timestamp * 1000L)
                                        val dateTimeColor = Color.LightGray.copy(alpha = chatMetadataAlphaPercent / 100f)
                                        if (message.version > 1L) {
                                            Text("изменено   ", fontSize = chatMetadataFontSizeSp.sp, color = dateTimeColor, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)
                                        }
                                        if (message.transport == "p2p" || message.transport == "gmail" || message.transport == "audio") {
                                            Text(
                                                message.transport.uppercase(Locale.ROOT) + "  ",
                                                fontSize = chatMetadataFontSizeSp.sp,
                                                color = dateTimeColor
                                            )
                                        }
                                        Text(
                                            ChatAppearanceSettingsPolicy.formatTimestamp(
                                                message.timestamp * 1000L,
                                                System.currentTimeMillis(),
                                                java.util.TimeZone.getDefault(),
                                                Locale.getDefault()
                                            ),
                                            fontSize = chatMetadataFontSizeSp.sp,
                                            color = dateTimeColor
                                        )
                                        if (!message.incoming) {
                                            Spacer(Modifier.width(4.dp))
                                            val statusIconModifier = Modifier.size(14.dp)
                                            when (message.state) {
                                                DeliveryState.QUEUED, DeliveryState.SENDING -> Icon(
                                                    Icons.Filled.Schedule, contentDescription = "Отправляется",
                                                    modifier = statusIconModifier, tint = Color(0xFF9AA7B2)
                                                )
                                                DeliveryState.SENT, DeliveryState.SENT_TO_GMAIL, DeliveryState.PEER_UT_RECEIVED -> Icon(
                                                    Icons.Filled.Check, contentDescription = "Отправлено",
                                                    modifier = statusIconModifier, tint = Color(0xFF9AA7B2)
                                                )
                                                DeliveryState.DELIVERED -> Icon(
                                                    Icons.Filled.DoneAll, contentDescription = "Доставлено",
                                                    modifier = statusIconModifier, tint = Color(0xFF9AA7B2)
                                                )
                                                DeliveryState.READ -> Icon(
                                                    Icons.Filled.DoneAll, contentDescription = "Прочитано",
                                                    modifier = statusIconModifier, tint = Color(0xFF55D68B)
                                                )
                                                DeliveryState.FAILED -> Icon(
                                                    Icons.Filled.ErrorOutline, contentDescription = "Ошибка отправки",
                                                    modifier = statusIconModifier, tint = Color(0xFFFF6262)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(7.dp))
                }
            }
            }
            if (isSyncing) {
                Surface(
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                    color = Navy.copy(alpha = 0.85f),
                    shape = RoundedCornerShape(20.dp),
                    shadowElevation = 4.dp
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Проверяем почту...", fontSize = 12.sp, color = Color.White)
                    }
                }
            }
            }
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = composerBottomPadding + keyboardComposerGap)
            ) {
            if (editingMessage != null) {
                Row(Modifier.fillMaxWidth().padding(bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Редактирование сообщения", modifier = Modifier.weight(1f), color = Blue, fontSize = 12.sp)
                    TextButton(onClick = { editingMessage = null; draft = TextFieldValue("") }) { Text("Отмена") }
                }
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Color(0xFF1A2A39),
                shape = RoundedCornerShape(26.dp)
            ) {
                Row(Modifier.padding(start = 5.dp, end = 5.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier.weight(1f).focusRequester(messageInputFocusRequester),
                        textStyle = LocalTextStyle.current.copy(
                            color = Color.White,
                            fontSize = 16.sp,
                            lineHeight = 20.sp
                        ),
                        cursorBrush = SolidColor(Blue),
                        maxLines = 4,
                        decorationBox = { innerTextField ->
                            Box(
                                Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 4.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (draft.text.isEmpty()) {
                                    Text(
                                        "Сообщение...",
                                        color = Color(0xFF9EADBC),
                                        fontSize = 16.sp,
                                        lineHeight = 20.sp
                                    )
                                }
                                innerTextField()
                            }
                        }
                    )
                    IconButton(onClick = {
                        if (draft.text.isNotBlank()) {
                            scrollAfterSend = true
                            onSend(draft.text.trim(), editingMessage)
                            draft = TextFieldValue("")
                            editingMessage = null
                        }
                    }, enabled = draft.text.isNotBlank()) {
                        Icon(Icons.Default.Send, "Отправить", tint = if (draft.text.isNotBlank()) Blue else Color.Gray)
                    }
                }
            }
            }
        }
        actionMessage?.let { selectedMessage ->
            Popup(
                popupPositionProvider = object : PopupPositionProvider {
                    override fun calculatePosition(
                        anchorBounds: androidx.compose.ui.unit.IntRect,
                        windowSize: IntSize,
                        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                        popupContentSize: IntSize
                    ): IntOffset {
                        val margin = with(density) { 8.dp.roundToPx() }
                        val x = (actionMenuPosition.x - popupContentSize.width)
                            .coerceIn(margin, (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin))
                        val y = actionMenuPosition.y
                            .coerceIn(margin, (windowSize.height - popupContentSize.height - margin).coerceAtLeast(margin))
                        return IntOffset(x, y)
                    }
                },
                onDismissRequest = { actionMessage = null }
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp
                ) {
                    Column(Modifier.widthIn(max = 220.dp).padding(horizontal = 8.dp, vertical = 6.dp)) {
                        DropdownMenuItem(
                            text = { Text("Копировать") },
                            leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                            onClick = {
                                clipboardManager.setText(AnnotatedString(selectedMessage.text))
                                actionMessage = null
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                        )
                        if (!selectedMessage.incoming) {
                            DropdownMenuItem(
                                text = { Text("Редактировать") },
                                leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },                                onClick = {
                                    draft = TextFieldValue(selectedMessage.text, selection = TextRange(selectedMessage.text.length))
                                    editingMessage = selectedMessage
                                    actionMessage = null
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                            )
                            DropdownMenuItem(
                                text = { Text("Удалить") },
                                leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                                onClick = {
                                    onDeleteMessage(selectedMessage)
                                    actionMessage = null
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    private fun restartAutoSyncLoop() {
        autoSyncJob?.cancel()
        if (!::repo.isInitialized || !appForeground) return
        if (!UtAdapterSelectionStore(applicationContext, profileContext).load().gmailEnabled) {
            logger.info("GMAIL_FOREGROUND_POLL_DISABLED reason=ADAPTER_DISABLED")
            return
        }
        autoSyncJob = lifecycleScope.launch {
            var lastCheckStartedAt = 0L
            while (isActive && appForeground) {
                val now = System.currentTimeMillis()
                val quotaWaitMs = GmailAdapter.globalQuotaCooldownRemainingMs(now)
                if (quotaWaitMs > 0L) {
                    if (repo.fastPollIntervalSeconds(now) != null) {
                        logger.warn("FAST_POLL_PAUSED reason=GMAIL_QUOTA_COOLDOWN remainingSeconds=${(quotaWaitMs + 999L) / 1000L}")
                    }
                    delay(quotaWaitMs)
                    continue
                }
                val fastInterval = repo.fastPollIntervalSeconds(now)
                if (fastInterval == null && repo.finishFastPollingIfExpired(now)) logger.info("FAST_POLL_FINISHED source=FOREGROUND")
                val intervalSeconds = if (quotaWaitMs > 0L) {
                    ((quotaWaitMs + 999L) / 1000L).coerceAtLeast(1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                } else fastInterval ?: repo.openIntervalSeconds().coerceAtLeast(60)
                if (fastInterval != null && repo.recordFastPollInterval(fastInterval)) {
                    logger.info("FAST_POLL_INTERVAL_CHANGED intervalSeconds=${fastInterval} source=FOREGROUND")
                }
                val intervalMillis = intervalSeconds * 1000L
                val elapsedSinceLastCheck = if (lastCheckStartedAt == 0L) 0L else
                    (System.nanoTime() / 1_000_000L - lastCheckStartedAt).coerceAtLeast(0L)
                delay((intervalMillis - elapsedSinceLastCheck).coerceAtLeast(0L))
                val dueFastInterval = repo.fastPollIntervalSeconds()
                if (dueFastInterval == null && repo.finishFastPollingIfExpired()) logger.info("FAST_POLL_FINISHED source=FOREGROUND")
                else if (dueFastInterval != null && repo.recordFastPollInterval(dueFastInterval)) {
                    logger.info("FAST_POLL_INTERVAL_CHANGED intervalSeconds=${dueFastInterval} source=FOREGROUND")
                }
                val remainingQuotaWaitMs = GmailAdapter.globalQuotaCooldownRemainingMs()
                if (remainingQuotaWaitMs > 0L) {
                    logger.warn("GMAIL_QUOTA_FOREGROUND_CHECK_SKIPPED remainingSeconds=${(remainingQuotaWaitMs + 999L) / 1000L}")
                    continue
                }
                if (token != null && appForeground) {
                    while (isActive && syncInProgress) delay(100)
                    if (isActive && appForeground && !syncInProgress) {
                        lastCheckStartedAt = System.nanoTime() / 1_000_000L
                        syncNow(source = if (dueFastInterval != null) "ускоренная после отправки" else "автоматическая")
                        while (isActive && syncInProgress) delay(100)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        audioPermissionGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        appForeground = true
        if (::networkDiagnostics.isInitialized) networkDiagnostics.start()
        if (::repo.isInitialized) {
            restoreP2PUiState(repo.lastChat())
            repo.setAppForeground(true)
            McSyncScheduler.cancelBackground(this, profileContext)
            chats = repo.chats()
        }
        restartAutoSyncLoop()
    }

    override fun onPause() {
        appForeground = false
        if (::networkDiagnostics.isInitialized) networkDiagnostics.stop()
        if (::repo.isInitialized) {
            repo.setAppForeground(false)
            autoSyncJob?.cancel()
            // The background worker performs only a metadata probe, never a full sync.
            McSyncScheduler.scheduleNext(this, profileContext, replace = true)
        }
        super.onPause()
    }

    private fun playDiagnosticClick() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 18)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 55)
            Handler(Looper.getMainLooper()).postDelayed({ tone.release() }, 150)
        }
    }

    private fun playIncomingSound() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 65)
            tone.startTone(ToneGenerator.TONE_PROP_ACK, 180)
            Handler(Looper.getMainLooper()).postDelayed({ tone.release() }, 250)
        }
    }

    /**
     * Profile changes are committed by ProfileManager before recreating the activity.
     * Recreation discards every Compose remember state and rebuilds all profile-bound
     * dependencies from the newly persisted active ProfileContext.
     */
    private fun activateProfileAndRecreate(profileId: ProfileId) {
        if (!::profileManager.isInitialized || !::profileContext.isInitialized) return
        if (profileContext.profileId == profileId) return
        val fromProfileId = profileContext.profileId
        logger.info("MC_PROFILE_SWITCH_REQUESTED from=${fromProfileId.value} to=${profileId.value}")
        profileManager.activate(profileId)
        val persistedProfileId = profileManager.activeProfile()?.profileId
        if (persistedProfileId != profileId) {
            logger.error("MC_PROFILE_SWITCH_FAILED stage=commit requestedProfileId=${profileId.value} persistedProfileId=${persistedProfileId?.value}")
            return
        }
        logger.info("MC_PROFILE_SWITCH_COMMITTED from=${fromProfileId.value} to=${profileId.value} persistedProfileId=${persistedProfileId.value}")
        autoSyncJob?.cancel()
        utInboxJob?.cancel()
        utEventsJob?.cancel()
        utDiagnosticsJob?.cancel()
        utSignalJob?.cancel()
        // Prevent recreate() from reusing a stale notification Intent.
        setIntent(Intent(this, MainActivity::class.java))
        logger.info("MC_PROFILE_SWITCH_ACTIVITY_RECREATE from=${fromProfileId.value} to=${profileId.value}")
        recreate()
    }

    override fun onDestroy() {
        autoSyncJob?.cancel()
        utInboxJob?.cancel()
        utEventsJob?.cancel()
        utDiagnosticsJob?.cancel()
        if (::networkDiagnostics.isInitialized) networkDiagnostics.close()
        if (::auth.isInitialized) auth.close()
        super.onDestroy()
    }
}
