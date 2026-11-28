package com.example.presentation.viewmodels

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AppDatabase
import com.example.data.local.ChatMessage
import com.example.data.local.IncomingMessage
import com.example.domain.models.AgentSettings
import com.example.domain.models.InferenceRoute
import com.example.domain.models.LocalSlmStatus
import com.example.domain.models.PendingReplyDraft
import com.example.domain.models.ReasoningResult
import com.example.domain.models.ShizukuState
import com.example.domain.models.TelemetryLogEntry
import com.example.services.DigitalTwinCoordinator
import com.example.services.EntityNotificationListener
import com.example.services.HiveForegroundService
import com.example.utils.TelemetryBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class MainUiState(
    val isConnected: Boolean = false,
    val isApiConfigured: Boolean = false,
    val shizukuState: ShizukuState = ShizukuState(),
    val isAccessibilityEnabled: Boolean = false,
    val isOverlayGranted: Boolean = false,
    val isEntityRunning: Boolean = false,
    val currentStatus: String = "STANDBY",
    val objectiveInput: String = "",
    val logs: List<TelemetryLogEntry> = emptyList(),
    val messages: List<ChatMessage> = emptyList(),
    val settings: AgentSettings = AgentSettings(),
    val latestScreenText: String = "",
    val statusBannerMessage: String? = null,
    val localSlmStatus: LocalSlmStatus = LocalSlmStatus.UNINITIALIZED,
    val lastInferenceRoute: InferenceRoute = InferenceRoute.CLOUD_GROQ,
    val isNotificationListenerEnabled: Boolean = false,
    val incomingMessages: List<IncomingMessage> = emptyList(),
    val pendingDrafts: List<PendingReplyDraft> = emptyList(),
    val lastReplyError: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val coordinator = DigitalTwinCoordinator.getInstance(appContext)
    private val preferencesManager = coordinator.preferencesManager
    private val database = AppDatabase.getInstance(appContext)
    private val networkModule = coordinator.networkModule
    val localAIManager = coordinator.localAIManager
    val screenReader = coordinator.screenReader
    val voiceFeedbackManager = coordinator.voiceFeedbackManager
    val shizukuManager = coordinator.shizukuManager
    private val reasoningEngine = coordinator.reasoningEngine

    private val _isEntityRunning = MutableStateFlow(false)
    private val _currentStatus = MutableStateFlow("STANDBY")
    private val _objectiveInput = MutableStateFlow("")
    private val _isAccessibilityEnabled = MutableStateFlow(false)
    private val _isOverlayGranted = MutableStateFlow(false)
    private val _isNotificationListenerEnabled = MutableStateFlow(false)
    private val _statusBannerMessage = MutableStateFlow<String?>(null)
    private val _lastInferenceRoute = MutableStateFlow(InferenceRoute.CLOUD_GROQ)
    private val _lastReplyError = MutableStateFlow<String?>(null)

    private val incomingMessageDao = database.incomingMessageDao()

    private val agentLoopScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var entityLoopJob: Job? = null

    private val baseHardwareFlow = combine(
        preferencesManager.settingsFlow,
        shizukuManager.state,
        _isAccessibilityEnabled,
        _isOverlayGranted,
        _isEntityRunning
    ) { settings, shizuku, accessEnabled, overlayGranted, entityRunning ->
        BaseHardwareSnapshot(
            settings = settings,
            shizuku = shizuku,
            accessEnabled = accessEnabled,
            overlayGranted = overlayGranted,
            entityRunning = entityRunning
        )
    }

    private val runtimeTelemetryFlow = combine(
        _currentStatus,
        _objectiveInput,
        TelemetryBus.logs,
        reasoningEngine.allMessages,
        screenReader.latestScreenText
    ) { status, objective, logs, messages, screenText ->
        RuntimeTelemetrySnapshot(
            status = status,
            objective = objective,
            logs = logs,
            messages = messages,
            screenText = screenText
        )
    }

    private val hybridStatusFlow = combine(
        _statusBannerMessage,
        localAIManager.status,
        _lastInferenceRoute,
        _isNotificationListenerEnabled,
        incomingMessageDao.observeAllMessages()
    ) { banner, localSlmStatus, lastRoute, notificationListenerEnabled, incomingMsgs ->
        HybridStatusSnapshot(
            banner = banner,
            localSlmStatus = localSlmStatus,
            lastRoute = lastRoute,
            notificationListenerEnabled = notificationListenerEnabled,
            incomingMessages = incomingMsgs
        )
    }

    private val draftUiFlow = combine(
        coordinator.pendingDrafts,
        _lastReplyError
    ) { drafts, replyError ->
        drafts to replyError
    }

    val uiState: StateFlow<MainUiState> = combine(
        baseHardwareFlow,
        runtimeTelemetryFlow,
        hybridStatusFlow,
        draftUiFlow
    ) { hw, rt, hybrid, (drafts, replyError) ->
        val apiReady = hw.settings.groqApiKey.isNotBlank()
        MainUiState(
            isConnected = apiReady && (hw.shizuku.isReady || hw.accessEnabled),
            isApiConfigured = apiReady,
            shizukuState = hw.shizuku,
            isAccessibilityEnabled = hw.accessEnabled,
            isOverlayGranted = hw.overlayGranted,
            isEntityRunning = hw.entityRunning,
            currentStatus = rt.status,
            objectiveInput = rt.objective,
            logs = rt.logs,
            messages = rt.messages,
            settings = hw.settings,
            latestScreenText = rt.screenText,
            statusBannerMessage = hybrid.banner,
            localSlmStatus = hybrid.localSlmStatus,
            lastInferenceRoute = hybrid.lastRoute,
            isNotificationListenerEnabled = hybrid.notificationListenerEnabled,
            incomingMessages = hybrid.incomingMessages,
            pendingDrafts = drafts,
            lastReplyError = replyError
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = MainUiState(settings = preferencesManager.getSettings())
    )

    init {
        TelemetryBus.logInfo("CORE", "The Hive Mind Digital Twin neural kernel initialized")
        voiceFeedbackManager.initialize()
        shizukuManager.initialize()
        refreshSystemPermissions()
        observeAccessibilityStream()
        observeNotificationStream()
        agentLoopScope.launch {
            localAIManager.initialize()
        }
    }

    private fun observeAccessibilityStream() {
        viewModelScope.launch {
            screenReader.isConnected.collect { connected ->
                if (connected) {
                    _isAccessibilityEnabled.value = true
                } else {
                    refreshSystemPermissions()
                }
            }
        }
        viewModelScope.launch {
            screenReader.screenTextFlow.collect { snapshot ->
                val lineCount = snapshot.lines().size
                TelemetryBus.logDebug("SCREEN", "Captured UI tree ($lineCount lines)")
            }
        }
    }

    private fun observeNotificationStream() {
        viewModelScope.launch {
            EntityNotificationListener.isConnected.collect { connected ->
                if (connected) {
                    _isNotificationListenerEnabled.value = true
                } else {
                    refreshSystemPermissions()
                }
            }
        }
        viewModelScope.launch {
            EntityNotificationListener.incomingMessageFlow.collect { incoming ->
                TelemetryBus.logDebug(
                    "EAR",
                    "Real-time stream synced incoming message id=${incoming.id} (${incoming.appPackage})"
                )
            }
        }
    }

    fun refreshSystemPermissions() {
        val accessEnabled = screenReader.isAccessibilityEnabledInSettings(appContext) ||
            screenReader.isConnected.value
        val overlayGranted = Settings.canDrawOverlays(appContext)
        val notificationEnabled = EntityNotificationListener.isNotificationListenerEnabled(appContext) ||
            EntityNotificationListener.isConnected.value
        _isAccessibilityEnabled.value = accessEnabled
        _isOverlayGranted.value = overlayGranted
        _isNotificationListenerEnabled.value = notificationEnabled
        shizukuManager.refreshStatusAndBind()
    }

    fun updateObjectiveInput(value: String) {
        _objectiveInput.value = value
    }

    fun dismissBanner() {
        _statusBannerMessage.value = null
    }

    fun startOrStopEntity() {
        if (_isEntityRunning.value) {
            stopEntity()
        } else {
            startEntity()
        }
    }

    private fun buildSystemStatusSummary(): String {
        val snap = uiState.value
        return "Shizuku=${snap.shizukuState.statusDetail}, Accessibility=${snap.isAccessibilityEnabled}, Overlay=${snap.isOverlayGranted}, SafeMode=${snap.settings.safeModeEnabled}"
    }

    fun startEntity() {
        val objective = _objectiveInput.value.trim().ifEmpty {
            "Inspect the current Android device screen, report active state, and await or assist with the active task."
        }
        val settings = preferencesManager.getSettings()
        val initialRoute = reasoningEngine.classifyIntent(objective)

        if (initialRoute == InferenceRoute.CLOUD_GROQ && settings.groqApiKey.isBlank()) {
            val msg = "Configure Groq API Key in Settings before activating Entity."
            _statusBannerMessage.value = msg
            TelemetryBus.logWarn("CORE", msg)
            return
        }

        if (_isEntityRunning.value) return

        _isEntityRunning.value = true
        _currentStatus.value = "ENGAGING NEURAL LOOP"
        TelemetryBus.logAction("CORE", "START ENTITY :: Objective = \"$objective\" [route=$initialRoute]")
        voiceFeedbackManager.speakStatus("Hive Mind entity engaged.", flushQueue = true)

        try {
            HiveForegroundService.start(appContext, "Autonomous Loop: ${objective.take(40)}")
        } catch (e: Exception) {
            TelemetryBus.logWarn("FGS", "Foreground service start skipped: ${e.message}")
        }

        entityLoopJob?.cancel()
        entityLoopJob = agentLoopScope.launch {
            var cycle = 1
            var lastDispatchedScreenMd5: String? = null
            var staticPollCount = 0
            try {
                while (isActive && _isEntityRunning.value) {
                    val isContinuation = cycle > 1
                    val liveScreen = screenReader.refreshSnapshot()
                    val liveMd5 = screenReader.computeMd5(liveScreen)
                    val previousMd5 = lastDispatchedScreenMd5

                    if (isContinuation && previousMd5 != null && liveMd5 == previousMd5) {
                        staticPollCount++
                        TelemetryBus.logInfo(
                            "SYS",
                            "Screen MD5 unchanged ($liveMd5). Waiting ${SCREEN_RECHECK_DELAY_MS}ms ($staticPollCount/$MAX_UNCHANGED_SCREEN_POLLS)."
                        )
                        if (staticPollCount >= MAX_UNCHANGED_SCREEN_POLLS) {
                            TelemetryBus.logInfo("CORE", "Screen remained static; entering standby to conserve API quota")
                            break
                        }
                        _currentStatus.value = "SCREEN UNCHANGED — CHECKING (500ms)…"
                        delay(SCREEN_RECHECK_DELAY_MS)
                        continue
                    }

                    staticPollCount = 0
                    lastDispatchedScreenMd5 = liveMd5

                    val prompt = if (cycle == 1) {
                        objective
                    } else {
                        "Continue autonomous monitoring for objective: \"$objective\". Check the latest screen snapshot; emit chained action arrays with wait steps if needed, or respond with [STANDBY] if complete."
                    }

                    val result = reasoningEngine.runReasoningLoop(
                        userInput = prompt,
                        includeScreenContext = true,
                        skipIfScreenUnchanged = isContinuation,
                        isAutonomousContinuation = isContinuation,
                        systemStatusSummary = buildSystemStatusSummary(),
                        onStatusUpdate = { status -> _currentStatus.value = status }
                    )

                    when (result) {
                        is ReasoningResult.Success -> {
                            _lastInferenceRoute.value = result.route
                            lastDispatchedScreenMd5 = screenReader.computeMd5(
                                screenReader.latestScreenText.value
                            )
                            _currentStatus.value = "CYCLE $cycle COMPLETE"
                            val settled = result.route == InferenceRoute.LOCAL_SLM ||
                                result.reply.contains("[STANDBY]", ignoreCase = true) ||
                                (result.actionsExecuted.isEmpty() && !result.reply.startsWith("[SCREEN_UNCHANGED]"))
                            if (settled || result.actionsExecuted.isNotEmpty()) {
                                voiceFeedbackManager.speakStatus(result.reply)
                            }
                            if (settled) {
                                TelemetryBus.logInfo("CORE", "Objective settled after cycle $cycle (${result.route}); entering standby")
                                break
                            }
                        }

                        is ReasoningResult.Failure -> {
                            _currentStatus.value = "ERROR: ${result.errorMessage.take(48)}"
                            _statusBannerMessage.value = result.errorMessage
                            voiceFeedbackManager.speakStatus("Entity error encountered.", flushQueue = true)
                            break
                        }
                    }

                    cycle++
                    if (cycle > MAX_AUTONOMOUS_CYCLES) {
                        TelemetryBus.logWarn("CORE", "Autonomous cycle cap ($MAX_AUTONOMOUS_CYCLES) reached")
                        break
                    }
                    _currentStatus.value = "OBSERVING SCREEN…"
                    delay(SCREEN_RECHECK_DELAY_MS)
                }
            } catch (e: CancellationException) {
                TelemetryBus.logWarn("CORE", "Entity loop cancelled: ${e.message ?: "stopped"}")
            } finally {
                _isEntityRunning.value = false
                if (_currentStatus.value.startsWith("CYCLE") ||
                    _currentStatus.value.startsWith("OBSERVING SCREEN") ||
                    _currentStatus.value.startsWith("SCREEN UNCHANGED")
                ) {
                    _currentStatus.value = "STANDBY"
                }
                HiveForegroundService.stop(appContext)
            }
        }
    }

    fun stopEntity() {
        entityLoopJob?.cancel()
        entityLoopJob = null
        _isEntityRunning.value = false
        _currentStatus.value = "TERMINATED"
        HiveForegroundService.stop(appContext)
        voiceFeedbackManager.speakStatus("Entity terminated.", flushQueue = true)
        TelemetryBus.logWarn("CORE", "Entity terminated by operator")
    }

    fun sendDirective(prompt: String) {
        val clean = prompt.trim()
        if (clean.isEmpty()) return

        agentLoopScope.launch {
            _currentStatus.value = "PROCESSING DIRECTIVE…"
            val result = reasoningEngine.runReasoningLoop(
                userInput = clean,
                includeScreenContext = true,
                systemStatusSummary = buildSystemStatusSummary(),
                onStatusUpdate = { status -> _currentStatus.value = status }
            )
            when (result) {
                is ReasoningResult.Success -> {
                    _lastInferenceRoute.value = result.route
                    _currentStatus.value = if (result.route == InferenceRoute.LOCAL_SLM) {
                        "LOCAL FAST REPLY"
                    } else {
                        "DIRECTIVE COMPLETE"
                    }
                    voiceFeedbackManager.speakStatus(result.reply)
                }
                is ReasoningResult.Failure -> {
                    _currentStatus.value = "ERROR"
                    _statusBannerMessage.value = result.errorMessage
                    voiceFeedbackManager.speakStatus("Directive failed.", flushQueue = true)
                }
            }
        }
    }

    fun saveSettings(
        groqApiKey: String,
        proxyIp: String,
        proxyPort: String,
        systemPrompt: String,
        modelName: String
    ) {
        val portTrimmed = proxyPort.trim()
        if (proxyIp.trim().isNotEmpty() && (portTrimmed.toIntOrNull() !in 1..65535)) {
            _statusBannerMessage.value = "Invalid Proxy Port. Must be between 1 and 65535."
            TelemetryBus.logWarn("SETTINGS", "Rejected invalid proxy port: \"$portTrimmed\"")
            return
        }

        preferencesManager.saveSettings(
            groqApiKey = groqApiKey,
            proxyIp = proxyIp,
            proxyPort = portTrimmed,
            systemPrompt = systemPrompt,
            modelName = modelName
        )
        networkModule.getOkHttpClient()
        _statusBannerMessage.value = "Configuration encrypted & proxy pipeline updated."
        TelemetryBus.logInfo("SETTINGS", "Saved encrypted configuration (model=$modelName)")
    }

    fun setSafeModeEnabled(enabled: Boolean) {
        preferencesManager.setSafeModeEnabled(enabled)
        if (enabled) {
            TelemetryBus.logInfo("SAFE_MODE", "Safe Mode ENABLED — Digital Twin replies require approval")
        } else {
            TelemetryBus.logWarn("SAFE_MODE", "Safe Mode DISABLED — Digital Twin will auto-reply via Shizuku")
        }
    }

    fun approveDraft(draft: PendingReplyDraft) {
        agentLoopScope.launch {
            _lastReplyError.value = null
            _currentStatus.value = "SENDING APPROVED REPLY…"
            try {
                val (ok, detail) = coordinator.approveAndSendDraft(draft)
                if (ok) {
                    _lastReplyError.value = null
                    _statusBannerMessage.value = detail
                    _currentStatus.value = "REPLY DISPATCHED"
                } else {
                    val formattedError = if (detail.startsWith("[ERR]")) detail else "[ERR] $detail"
                    _lastReplyError.value = formattedError
                    _statusBannerMessage.value = formattedError
                    _currentStatus.value = "REPLY FAILED"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = "[ERR] Failed to inject text. Check Accessibility permissions."
                TelemetryBus.logError("TWIN", "$err (${e.message ?: e::class.java.simpleName})")
                _lastReplyError.value = err
                _statusBannerMessage.value = err
                _currentStatus.value = "REPLY FAILED"
            }
        }
    }

    fun dismissDraft(draft: PendingReplyDraft) {
        agentLoopScope.launch {
            _lastReplyError.value = null
            coordinator.dismissDraft(draft)
        }
    }

    fun dismissReplyError() {
        _lastReplyError.value = null
    }

    fun setProtocolBridgeEnabled(enabled: Boolean) {
        preferencesManager.setProtocolBridgeEnabled(enabled)
        TelemetryBus.logInfo(
            "PROTO",
            if (enabled) "Headless Protocol Bridge ENABLED" else "Headless Protocol Bridge DISABLED"
        )
    }

    fun saveProtocolBridgeConfig(
        bridgeUrl: String,
        whatsappToken: String,
        telegramToken: String,
        messengerToken: String,
        enabled: Boolean
    ) {
        preferencesManager.saveProtocolBridgeConfig(
            bridgeUrl = bridgeUrl,
            whatsappToken = whatsappToken,
            telegramToken = telegramToken,
            messengerToken = messengerToken,
            enabled = enabled
        )
        _statusBannerMessage.value = "Protocol bridge tokens encrypted & saved."
        TelemetryBus.logInfo("PROTO", "Encrypted protocol bridge config updated ($bridgeUrl)")
    }

    fun requestShizukuPermission() {
        shizukuManager.requestPermission()
    }

    fun openAccessibilitySettings() {
        try {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
        } catch (e: Exception) {
            TelemetryBus.logError("ACCESS", "Could not open Accessibility Settings: ${e.message}")
        }
    }

    fun openOverlaySettings() {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${appContext.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
        } catch (e: Exception) {
            TelemetryBus.logError("OVERLAY", "Could not open Overlay Settings: ${e.message}")
        }
    }

    fun openNotificationListenerSettings() {
        try {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
        } catch (e: Exception) {
            TelemetryBus.logError("EAR", "Could not open Notification Listener Settings: ${e.message}")
        }
    }

    fun clearMemory() {
        viewModelScope.launch {
            reasoningEngine.clearMemory()
            _statusBannerMessage.value = "Neural memory wiped."
        }
    }

    fun setTtsEnabled(enabled: Boolean) {
        preferencesManager.setTtsEnabled(enabled)
        if (!enabled) {
            voiceFeedbackManager.stop()
            TelemetryBus.logInfo("TTS", "Voice briefings muted by operator")
        } else {
            TelemetryBus.logInfo("TTS", "Voice briefings enabled")
            voiceFeedbackManager.speakStatus("Voice telemetry active.", flushQueue = true)
        }
    }

    fun testVoiceFeedback() {
        if (!preferencesManager.getSettings().ttsEnabled) {
            preferencesManager.setTtsEnabled(true)
        }
        voiceFeedbackManager.speakStatus(
            "The Hive Mind voice telemetry is online and ready.",
            flushQueue = true
        )
    }

    fun clearLogs() {
        TelemetryBus.clear()
        TelemetryBus.logInfo("CORE", "Telemetry buffer cleared")
    }

    override fun onCleared() {
        super.onCleared()
        entityLoopJob?.cancel()
        coordinator.protocolAutomation.close()
        shizukuManager.release()
        voiceFeedbackManager.shutdown()
        localAIManager.close()
    }

    private data class BaseHardwareSnapshot(
        val settings: AgentSettings,
        val shizuku: ShizukuState,
        val accessEnabled: Boolean,
        val overlayGranted: Boolean,
        val entityRunning: Boolean
    )

    private data class RuntimeTelemetrySnapshot(
        val status: String,
        val objective: String,
        val logs: List<TelemetryLogEntry>,
        val messages: List<ChatMessage>,
        val screenText: String
    )

    private data class HybridStatusSnapshot(
        val banner: String?,
        val localSlmStatus: LocalSlmStatus,
        val lastRoute: InferenceRoute,
        val notificationListenerEnabled: Boolean,
        val incomingMessages: List<IncomingMessage>
    )

    companion object {
        private const val MAX_AUTONOMOUS_CYCLES = 8
        private const val SCREEN_RECHECK_DELAY_MS = 500L
        private const val MAX_UNCHANGED_SCREEN_POLLS = 8
    }
}
