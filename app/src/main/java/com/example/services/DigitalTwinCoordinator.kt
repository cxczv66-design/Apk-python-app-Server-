package com.example.services

import android.content.Context
import com.example.data.local.AppDatabase
import com.example.data.local.IncomingMessage
import com.example.data.local.IncomingMessageDao
import com.example.data.local.LocalAIManager
import com.example.data.local.SecurePreferencesManager
import com.example.data.network.NetworkModule
import com.example.data.network.WebSearchEngine
import com.example.data.remote.ProtocolAutomation
import com.example.domain.models.PendingReplyDraft
import com.example.domain.models.ReasoningResult
import com.example.domain.repositories.AIReasoningEngine
import com.example.domain.repositories.LocalResponseEngine
import com.example.domain.repositories.SkillManager
import com.example.utils.TelemetryBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class DigitalTwinCoordinator(
    context: Context,
    val preferencesManager: SecurePreferencesManager = SecurePreferencesManager(context.applicationContext),
    private val database: AppDatabase = AppDatabase.getInstance(context.applicationContext),
    val networkModule: NetworkModule = NetworkModule(preferencesManager),
    val webSearchEngine: WebSearchEngine = WebSearchEngine(networkModule),
    val localResponseEngine: LocalResponseEngine = LocalResponseEngine(),
    val localAIManager: LocalAIManager = LocalAIManager(context.applicationContext, preferencesManager),
    val screenReader: ScreenReader = ScreenReader(),
    val voiceFeedbackManager: VoiceFeedbackManager = VoiceFeedbackManager(context.applicationContext, preferencesManager),
    val shizukuManager: ShizukuManager = ShizukuManager(context.applicationContext),
    val protocolAutomation: ProtocolAutomation = ProtocolAutomation(preferencesManager),
    val skillManager: SkillManager = SkillManager(
        context = context.applicationContext,
        shizukuManager = shizukuManager,
        webSearchEngine = webSearchEngine,
        protocolAutomation = protocolAutomation
    ),
    val actionExecutor: ActionExecutor = ActionExecutor(
        shizukuManager = shizukuManager,
        screenReader = screenReader,
        voiceFeedbackManager = voiceFeedbackManager,
        appContext = context.applicationContext
    ),
    val reasoningEngine: AIReasoningEngine = AIReasoningEngine(
        chatDao = database.chatDao(),
        preferencesManager = preferencesManager,
        localAIManager = localAIManager,
        localResponseEngine = localResponseEngine,
        networkModule = networkModule,
        webSearchEngine = webSearchEngine,
        actionExecutor = actionExecutor,
        screenReader = screenReader,
        voiceFeedbackManager = voiceFeedbackManager,
        skillManager = skillManager
    ),
    private val incomingMessageDao: IncomingMessageDao = database.incomingMessageDao()
) {
    private val _pendingDrafts = MutableStateFlow<List<PendingReplyDraft>>(emptyList())
    val pendingDrafts: StateFlow<List<PendingReplyDraft>> = _pendingDrafts.asStateFlow()

    suspend fun handleIncomingNotification(incoming: IncomingMessage): ReasoningResult {
        val appDisplayName = EntityNotificationListener.resolveAppDisplayName(incoming.appPackage)
        val result = reasoningEngine.generateIncomingMessageReply(
            incoming = incoming,
            appDisplayName = appDisplayName
        )

        when (result) {
            is ReasoningResult.Success -> {
                val safeMode = preferencesManager.getSettings().safeModeEnabled
                if (safeMode) {
                    val draft = PendingReplyDraft(
                        incomingMessageId = incoming.id,
                        sender = incoming.sender,
                        appPackage = incoming.appPackage,
                        appDisplayName = appDisplayName,
                        originalMessage = incoming.message,
                        draftedReply = result.reply,
                        route = result.route
                    )
                    _pendingDrafts.update { current ->
                        (current.filterNot { it.incomingMessageId == incoming.id } + draft).takeLast(10)
                    }
                    TelemetryBus.logInfo(
                        "SAFE_MODE",
                        "Draft queued (${result.route}) for ${incoming.sender} on $appDisplayName — awaiting approval"
                    )
                } else {
                    TelemetryBus.logAction(
                        "TWIN",
                        "Safe Mode OFF — dispatching ${result.route} reply to ${incoming.sender} on $appDisplayName"
                    )
                    val (sent, detail) = dispatchReplyHeadlessOrUi(
                        appPackage = incoming.appPackage,
                        sender = incoming.sender,
                        replyText = result.reply
                    )
                    if (sent) {
                        incomingMessageDao.markAsProcessed(incoming.id)
                    } else {
                        TelemetryBus.logWarn("TWIN", "Auto-reply dispatch failed: $detail")
                    }
                }
            }

            is ReasoningResult.Failure -> {
                TelemetryBus.logWarn("TWIN", "Could not process notification from ${incoming.sender}: ${result.errorMessage}")
            }
        }
        return result
    }

    suspend fun approveAndSendDraft(draft: PendingReplyDraft): Pair<Boolean, String> {
        val result = try {
            dispatchReplyHeadlessOrUi(
                appPackage = draft.appPackage,
                sender = draft.sender,
                replyText = draft.draftedReply
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val err = "Failed to inject text. Check Accessibility permissions."
            TelemetryBus.logError("TWIN", "[ERR] $err (${e.message ?: e::class.java.simpleName})")
            false to err
        }

        if (result.first) {
            _pendingDrafts.update { list -> list.filterNot { it.incomingMessageId == draft.incomingMessageId } }
            incomingMessageDao.markAsProcessed(draft.incomingMessageId)
        } else {
            TelemetryBus.logError("TWIN", "[ERR] ${result.second}")
        }
        return result
    }

    private suspend fun dispatchReplyHeadlessOrUi(
        appPackage: String,
        sender: String,
        replyText: String
    ): Pair<Boolean, String> {
        val settings = preferencesManager.refreshSettingsFromPrefs()
        if (settings.hasProtocolBridgeConfigured) {
            val sentHeadless = protocolAutomation.sendDirectMessage(
                platform = appPackage,
                recipientId = sender,
                message = replyText
            )
            if (sentHeadless) {
                voiceFeedbackManager.speakStatus("Replied to $sender.")
                return true to "Headless reply sent to $sender in ${protocolAutomation.lastDispatchLatencyMs}ms."
            }
            TelemetryBus.logWarn(
                "PROTO",
                "Protocol bridge unavailable (${protocolAutomation.lastProtocolError}); falling back to Accessibility/Shizuku UI dispatch"
            )
        }

        return actionExecutor.sendReplyViaShizuku(
            appPackage = appPackage,
            sender = sender,
            replyText = replyText
        )
    }

    suspend fun dismissDraft(draft: PendingReplyDraft) {
        _pendingDrafts.update { list -> list.filterNot { it.incomingMessageId == draft.incomingMessageId } }
        incomingMessageDao.markAsProcessed(draft.incomingMessageId)
        TelemetryBus.logInfo("SAFE_MODE", "Dismissed drafted reply for ${draft.sender}")
    }

    companion object {
        @Volatile
        private var INSTANCE: DigitalTwinCoordinator? = null

        fun getInstance(context: Context): DigitalTwinCoordinator {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: DigitalTwinCoordinator(context.applicationContext).also {
                    INSTANCE = it
                }
            }
        }
    }
}
