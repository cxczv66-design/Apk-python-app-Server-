package com.example.presentation

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AgentSettings
import com.example.data.local.AppDatabase
import com.example.data.local.ChatMessage
import com.example.data.local.SecurePreferencesManager
import com.example.data.remote.NetworkModule
import com.example.data.remote.WebSearchEngine
import com.example.domain.repository.AIAgentRepository
import com.example.domain.repository.ReasoningResult
import com.example.service.ActionExecutor
import com.example.service.EntityAccessibilityService
import com.example.service.HiveForegroundService
import com.example.service.ShizukuManager
import com.example.service.ShizukuState
import com.example.service.TelemetryBus
import com.example.service.TelemetryLogEntry
import com.example.service.VoiceFeedbackManager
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
    val statusBannerMessage: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val preferencesManager = SecurePreferencesManager(appContext)
    private val database = AppDatabase.getInstance(appContext)
    private val networkModule = NetworkModule(preferencesManager)
    private val webSearchEngine = WebSearchEngine(networkModule)
    val voiceFeedbackManager = VoiceFeedbackManager(appContext, preferencesManager)
    val shizukuManager = ShizukuManager(appContext)
    private val actionExecutor = ActionExecutor(shizukuManager, voiceFeedbackManager)
    private val repository = AIAgentRepository(
        chatDao = database.chatDao(),
        preferencesManager = preferencesManager,
        networkModule = networkModule,
        webSearchEngine = webSearchEngine,
        actionExecutor = actionExecutor,
        voiceFeedbackManager = voiceFeedbackManager
    )

    private val _isEntityRunning = MutableStateFlow(false)
    private val _currentStatus = MutableStateFlow("STANDBY")
    private val _objectiveInput = MutableStateFlow("")
    private val _isAccessibilityEnabled = MutableStateFlow(false)
    private val _isOverlayGranted = MutableStateFlow(false)
    private val _statusBannerMessage = MutableStateFlow<String?>(null)

    private val agentLoopScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var entityLoopJob: Job? = null

    val uiState: StateFlow<MainUiState> = combine(
        preferencesManager.settingsFlow,
        shizukuManager.state,
        _isAccessibilityEnabled,
        _isOverlayGranted,
        _isEntityRunning,
        _currentStatus,
        _objectiveInput,
        TelemetryBus.logs,
        repository.allMessages,
        EntityAccessibilityService.latestScreenText,
        _statusBannerMessage
    ) { values ->
        val settings = values[0] as AgentSettings
        val shizuku = values[1] as ShizukuState
        val accessEnabled = values[2] as Boolean
        val overlayGranted = values[3] as Boolean
        val entityRunning = values[4] as Boolean
        val status = values[5] as String
        val objective = values[6] as String
        @Suppress("UNCHECKED_CAST")
        val logs = values[7] as List<TelemetryLogEntry>
        @Suppress("UNCHECKED_CAST")
        val messages = values[8] as List<ChatMessage>
        val screenText = values[9] as String
        val banner = values[10] as String?

        val apiReady = settings.groqApiKey.isNotBlank()
        MainUiState(
            isConnected = apiReady && (shizuku.isReady || accessEnabled),
            isApiConfigured = apiReady,
            shizukuState = shizuku,
            isAccessibilityEnabled = accessEnabled,
            isOverlayGranted = overlayGranted,
            isEntityRunning = entityRunning,
            currentStatus = status,
            objectiveInput = objective,
            logs = logs,
            messages = messages,
            settings = settings,
            latestScreenText = screenText,
            statusBannerMessage = banner
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = MainUiState(settings = preferencesManager.getSettings())
    )

    init {
        TelemetryBus.logInfo("CORE", "The Hive Mind neural kernel initialized")
        voiceFeedbackManager.initialize()
        shizukuManager.initialize()
        refreshSystemPermissions()
        observeAccessibilityStream()
    }

    private fun observeAccessibilityStream() {
        viewModelScope.launch {
            EntityAccessibilityService.isConnected.collect { connected ->
                if (connected) {
                    _isAccessibilityEnabled.value = true
                } else {
                    refreshSystemPermissions()
                }
            }
        }
        viewModelScope.launch {
            EntityAccessibilityService.screenTextFlow.collect { snapshot ->
                val lineCount = snapshot.lines().size
                TelemetryBus.logDebug("SCREEN", "Captured UI tree ($lineCount lines)")
            }
        }
    }

    fun refreshSystemPermissions() {
        val accessEnabled = EntityAccessibilityService.isAccessibilityServiceEnabledInSettings(appContext) ||
            EntityAccessibilityService.isConnected.value
        val overlayGranted = Settings.canDrawOverlays(appContext)
        _isAccessibilityEnabled.value = accessEnabled
        _isOverlayGranted.value = overlayGranted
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

    fun startEntity() {
        val settings = preferencesManager.getSettings()
        if (settings.groqApiKey.isBlank()) {
            val msg = "Configure Groq API Key in Settings before activating Entity."
            _statusBannerMessage.value = msg
            TelemetryBus.logWarn("CORE", msg)
            return
        }

        if (_isEntityRunning.value) return

        val objective = _objectiveInput.value.trim().ifEmpty {
            "Inspect the current Android device screen, report active state, and await or assist with the active task."
        }

        _isEntityRunning.value = true
        _currentStatus.value = "ENGAGING NEURAL LOOP"
        TelemetryBus.logAction("CORE", "START ENTITY :: Objective = \"$objective\"")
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
                    val liveScreen = EntityAccessibilityService.refreshScreenSnapshot()
                    val liveMd5 = EntityAccessibilityService.computeScreenMd5(liveScreen)
                    val previousMd5 = lastDispatchedScreenMd5
                    if (cycle > 1 && previousMd5 != null && liveMd5 == previousMd5) {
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
                        "Continue autonomous monitoring for objective: \"$objective\". Check the latest screen snapshot; predict the next 2-3 actions as a JSON array or `actions` batch if needed, or respond with [STANDBY] if complete."
                    }

                    val result = repository.runReasoningLoop(
                        userInput = prompt,
                        includeScreenContext = true,
                        skipIfScreenUnchanged = cycle > 1,
                        onStatusUpdate = { status -> _currentStatus.value = status }
                    )

                    when (result) {
                        is ReasoningResult.Success -> {
                            lastDispatchedScreenMd5 = EntityAccessibilityService.computeScreenMd5(
                                EntityAccessibilityService.latestScreenText.value
                            )
                            _currentStatus.value = "CYCLE $cycle COMPLETE"
                            val settled = result.reply.contains("[STANDBY]", ignoreCase = true) ||
                                (result.actionsExecuted.isEmpty() && !result.reply.startsWith("[SCREEN_UNCHANGED]"))
                            if (settled || result.actionsExecuted.isNotEmpty()) {
                                voiceFeedbackManager.speakStatus(result.reply)
                            }
                            if (settled) {
                                TelemetryBus.logInfo("CORE", "Objective settled after cycle $cycle; entering standby")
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
            val result = repository.runReasoningLoop(
                userInput = clean,
                includeScreenContext = true,
                onStatusUpdate = { status -> _currentStatus.value = status }
            )
            when (result) {
                is ReasoningResult.Success -> {
                    _currentStatus.value = "DIRECTIVE COMPLETE"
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
        // Force immediate re-evaluation of OkHttpClient proxy configuration
        networkModule.getOkHttpClient()
        _statusBannerMessage.value = "Configuration encrypted & proxy pipeline updated."
        TelemetryBus.logInfo("SETTINGS", "Saved encrypted configuration (model=$modelName)")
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

    fun clearMemory() {
        viewModelScope.launch {
            repository.clearMemory()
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
        shizukuManager.release()
        voiceFeedbackManager.shutdown()
    }

    companion object {
        private const val MAX_AUTONOMOUS_CYCLES = 8
        private const val SCREEN_RECHECK_DELAY_MS = 500L
        private const val MAX_UNCHANGED_SCREEN_POLLS = 8
    }
}
