package com.example.domain.repositories

import com.example.data.local.ChatDao
import com.example.data.local.ChatMessage
import com.example.data.local.IncomingMessage
import com.example.data.local.LocalAIManager
import com.example.data.local.SecurePreferencesManager
import com.example.data.network.GroqApi
import com.example.data.network.NetworkModule
import com.example.data.network.WebSearchEngine
import com.example.domain.models.AgentSettings
import com.example.domain.models.GroqChatRequest
import com.example.domain.models.GroqChatResponse
import com.example.domain.models.GroqErrorEnvelope
import com.example.domain.models.GroqMessage
import com.example.domain.models.GroqTool
import com.example.domain.models.GroqToolCall
import com.example.domain.models.GroqToolFunction
import com.example.domain.models.InferenceRoute
import com.example.domain.models.ReasoningResult
import com.example.services.ActionExecutor
import com.example.services.ScreenReader
import com.example.services.VoiceFeedbackManager
import com.example.utils.TelemetryBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import retrofit2.Response

class AIReasoningEngine(
    private val chatDao: ChatDao,
    private val preferencesManager: SecurePreferencesManager,
    private val localAIManager: LocalAIManager? = null,
    private val localResponseEngine: LocalResponseEngine = LocalResponseEngine(),
    private val networkModule: NetworkModule,
    private val webSearchEngine: WebSearchEngine,
    private val actionExecutor: ActionExecutor,
    private val screenReader: ScreenReader = ScreenReader(),
    private val voiceFeedbackManager: VoiceFeedbackManager? = null,
    private val rateLimitCooldownMs: Long = RATE_LIMIT_COOLDOWN_MS,
    private val skillManager: SkillManager? = null
) {
    private val json: Json = networkModule.json

    @Volatile
    private var lastSentScreenMd5: String? = null

    val allMessages: Flow<List<ChatMessage>> = chatDao.observeAllMessages()

    suspend fun clearMemory() = withContext(Dispatchers.IO) {
        chatDao.clearAllMessages()
        lastSentScreenMd5 = null
        TelemetryBus.logInfo("MEMORY", "Room database memory purged")
    }

    fun getLastSentScreenMd5(): String? = lastSentScreenMd5

    fun hasScreenHashChangedForDispatch(snapshot: String): Boolean {
        val clean = snapshot.trim()
        if (clean.isEmpty()) return false
        val md5 = screenReader.computeMd5(clean)
        return lastSentScreenMd5 == null || md5 != lastSentScreenMd5
    }

    fun classifyIntent(
        userInput: String,
        isAutonomousContinuation: Boolean = false
    ): InferenceRoute {
        if (isAutonomousContinuation) return InferenceRoute.CLOUD_GROQ
        return if (localResponseEngine.getLocalResponse(userInput) != null) {
            InferenceRoute.LOCAL_SLM
        } else {
            InferenceRoute.CLOUD_GROQ
        }
    }

    suspend fun generateIncomingMessageReply(
        incoming: IncomingMessage,
        appDisplayName: String
    ): ReasoningResult = withContext(Dispatchers.IO) {
        val cleanMsg = incoming.message.trim()
        if (cleanMsg.isEmpty()) {
            return@withContext ReasoningResult.Failure("Incoming message text is empty.")
        }

        // Step 1: Fast rule-based check via LocalResponseEngine
        val instantLocalReply = localResponseEngine.getLocalResponse(cleanMsg)
        if (instantLocalReply != null) {
            TelemetryBus.logAi(
                "ROUTER",
                "Incoming message from ${incoming.sender} matched LocalResponseEngine -> instant reply (0 API calls)"
            )
            chatDao.insertMessage(
                ChatMessage(role = "user", content = "[${incoming.sender} @ $appDisplayName]: $cleanMsg")
            )
            chatDao.insertMessage(
                ChatMessage(role = "assistant", content = instantLocalReply)
            )
            return@withContext ReasoningResult.Success(
                reply = instantLocalReply,
                actionsExecuted = emptyList(),
                route = InferenceRoute.LOCAL_SLM
            )
        }

        // Step 2: Complex message -> escalate to Groq API
        val settings = preferencesManager.getSettings()
        if (settings.groqApiKey.isBlank()) {
            val err = "Groq API Key missing; cannot draft complex Digital Twin reply for ${incoming.sender}."
            TelemetryBus.logWarn("TWIN", err)
            return@withContext ReasoningResult.Failure(err)
        }

        TelemetryBus.logAi(
            "ROUTER",
            "Incoming message from ${incoming.sender} requires complex reasoning -> Routing to CLOUD_GROQ"
        )

        return@withContext try {
            val digitalTwinPrompt = """
                You are Ayoub's Digital Twin replying to an incoming chat message on $appDisplayName.
                Sender: ${incoming.sender}
                Message: "$cleanMsg"
                Respond naturally, concisely, and helpfully in the same language as the sender.
                Output ONLY the reply text that should be sent back to ${incoming.sender}.
            """.trimIndent()

            val request = GroqChatRequest(
                model = settings.modelName.ifBlank { AgentSettings.DEFAULT_MODEL_NAME },
                messages = listOf(
                    GroqMessage(
                        role = "system",
                        content = "You are Ayoub's personal AI assistant acting as his Digital Twin for messaging."
                    ),
                    GroqMessage(role = "user", content = digitalTwinPrompt)
                ),
                temperature = 0.35,
                maxTokens = 320
            )

            val response = executeGroqWithRateLimitRetry(
                api = networkModule.getGroqApi(),
                authorization = "Bearer ${settings.groqApiKey}",
                request = request,
                onStatusUpdate = {}
            )

            if (!response.isSuccessful) {
                val rawErr = response.errorBody()?.string().orEmpty()
                val detail = parseGroqErrorMessage(rawErr, response.message())
                val err = "Groq HTTP ${response.code()}: $detail"
                TelemetryBus.logError("TWIN", err)
                return@withContext ReasoningResult.Failure(err)
            }

            val replyText = response.body()?.choices?.firstOrNull()?.message?.content.orEmpty().trim()
            if (replyText.isEmpty()) {
                return@withContext ReasoningResult.Failure("Groq returned empty Digital Twin reply.")
            }

            chatDao.insertMessage(
                ChatMessage(role = "user", content = "[${incoming.sender} @ $appDisplayName]: $cleanMsg")
            )
            chatDao.insertMessage(
                ChatMessage(role = "assistant", content = replyText)
            )
            TelemetryBus.logAi("TWIN", "Cloud reply drafted for ${incoming.sender}: ${replyText.take(160)}")

            ReasoningResult.Success(
                reply = replyText,
                actionsExecuted = emptyList(),
                route = InferenceRoute.CLOUD_GROQ
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val err = "Digital Twin reply failure: ${e.message ?: e::class.java.simpleName}"
            TelemetryBus.logError("TWIN", err)
            ReasoningResult.Failure(err)
        }
    }

    suspend fun runReasoningLoop(
        userInput: String,
        includeScreenContext: Boolean = true,
        skipIfScreenUnchanged: Boolean = false,
        isAutonomousContinuation: Boolean = false,
        systemStatusSummary: String = "",
        onStatusUpdate: (String) -> Unit = {}
    ): ReasoningResult = withContext(Dispatchers.IO) {
        val cleanInput = userInput.trim()
        if (cleanInput.isEmpty()) {
            return@withContext ReasoningResult.Failure("Empty directive provided.")
        }

        // Step 1: Rule-Based Local Fast Response Engine (zero heavy LLM, zero cloud latency)
        if (!isAutonomousContinuation) {
            val localFastReply = localResponseEngine.getLocalResponse(cleanInput)
            if (localFastReply != null) {
                onStatusUpdate("Local instant response…")
                TelemetryBus.logAi(
                    "ROUTER",
                    "LocalResponseEngine matched simple intent -> instant reply (0 Groq API calls)"
                )
                chatDao.insertMessage(ChatMessage(role = "user", content = cleanInput))
                chatDao.insertMessage(ChatMessage(role = "assistant", content = localFastReply))
                return@withContext ReasoningResult.Success(
                    reply = localFastReply,
                    actionsExecuted = emptyList(),
                    route = InferenceRoute.LOCAL_SLM
                )
            }
        }

        // Step 2: Complex reasoning -> Groq Cloud API
        val settings = preferencesManager.getSettings()
        if (settings.groqApiKey.isBlank()) {
            val err = "Groq API Key is missing. Configure it in Settings."
            TelemetryBus.logError("AI", err)
            return@withContext ReasoningResult.Failure(err)
        }

        TelemetryBus.logAi("ROUTER", "Complex reasoning required -> Routing to CLOUD_GROQ")

        try {
            var rawSnapshot = if (includeScreenContext) {
                screenReader.refreshSnapshot().take(1500)
            } else {
                ""
            }

            if (skipIfScreenUnchanged && includeScreenContext && rawSnapshot.isNotBlank()) {
                val prevMd5 = lastSentScreenMd5
                var currentMd5 = screenReader.computeMd5(rawSnapshot)
                if (prevMd5 != null && currentMd5 == prevMd5) {
                    TelemetryBus.logInfo(
                        "SYS",
                        "Screen MD5 unchanged ($currentMd5); waiting ${UNCHANGED_SCREEN_WAIT_MS}ms before re-checking..."
                    )
                    onStatusUpdate("Screen unchanged — waiting 500ms…")
                    delay(UNCHANGED_SCREEN_WAIT_MS)
                    rawSnapshot = screenReader.refreshSnapshot().take(1500)
                    currentMd5 = screenReader.computeMd5(rawSnapshot)
                    if (currentMd5 == prevMd5) {
                        TelemetryBus.logInfo(
                            "SYS",
                            "Screen MD5 still unchanged ($currentMd5); skipping Groq API call to preserve quota."
                        )
                        return@withContext ReasoningResult.Success(
                            reply = "[SCREEN_UNCHANGED] Waiting for screen change before dispatching next AI request.",
                            actionsExecuted = emptyList(),
                            route = InferenceRoute.CLOUD_GROQ
                        )
                    }
                }
            }

            onStatusUpdate("Loading neural memory…")
            val history = chatDao.getLastMessages(limit = 20)

            val currentMd5 = if (rawSnapshot.isNotBlank()) {
                screenReader.computeMd5(rawSnapshot)
            } else {
                ""
            }
            val hashChanged = rawSnapshot.isNotBlank() &&
                (lastSentScreenMd5 == null || currentMd5 != lastSentScreenMd5)

            val augmentedUserPrompt = when {
                rawSnapshot.isBlank() -> cleanInput
                hashChanged -> {
                    lastSentScreenMd5 = currentMd5
                    "$cleanInput\n\n[CURRENT DEVICE SCREEN SNAPSHOT]\n$rawSnapshot"
                }
                else -> {
                    TelemetryBus.logInfo(
                        "SYS",
                        "Screen MD5 identical ($currentMd5); screen update omitted from Groq request."
                    )
                    cleanInput
                }
            }

            chatDao.insertMessage(
                ChatMessage(
                    role = "user",
                    content = cleanInput
                )
            )
            TelemetryBus.logInfo("AI", "User directive queued (${history.size} memory nodes loaded)")

            val conversation = mutableListOf<GroqMessage>()
            val effectiveSystemPrompt = buildEffectiveSystemPrompt(settings.systemPrompt)
            conversation.add(
                GroqMessage(
                    role = "system",
                    content = effectiveSystemPrompt
                )
            )

            for (msg in history) {
                when (msg.role) {
                    "user", "assistant" -> {
                        if (msg.content.isNotBlank()) {
                            conversation.add(GroqMessage(role = msg.role, content = msg.content))
                        }
                    }
                    "tool" -> {
                        if (msg.content.isNotBlank()) {
                            conversation.add(
                                GroqMessage(
                                    role = "assistant",
                                    content = "[Previous Tool Result (${msg.toolName ?: "tool"})]: ${msg.content}"
                                )
                            )
                        }
                    }
                }
            }

            conversation.add(GroqMessage(role = "user", content = augmentedUserPrompt))

            val tools = buildToolDefinitions()
            val executedActions = mutableListOf<String>()
            var finalAssistantText = ""
            var activeModel = settings.modelName.ifBlank { AgentSettings.DEFAULT_MODEL_NAME }
            var lastActionChangedScreen = false

            for (iteration in 1..MAX_TOOL_ITERATIONS) {
                onStatusUpdate("Reasoning (cycle $iteration)…")
                TelemetryBus.logAi("GROQ", "Dispatching inference cycle $iteration ($activeModel)")

                val request = GroqChatRequest(
                    model = activeModel,
                    messages = conversation.toList(),
                    temperature = 0.25,
                    maxTokens = 1024,
                    tools = tools,
                    toolChoice = "auto"
                )

                val api = networkModule.getGroqApi()
                var response = executeGroqWithRateLimitRetry(
                    api = api,
                    authorization = "Bearer ${settings.groqApiKey}",
                    request = request,
                    onStatusUpdate = onStatusUpdate
                )

                if (!response.isSuccessful) {
                    val rawError = response.errorBody()?.string().orEmpty()
                    val errorDetail = parseGroqErrorMessage(rawError, response.message())

                    if (response.code() == 400 && activeModel != FALLBACK_TOOL_MODEL &&
                        errorDetail.contains("tool", ignoreCase = true)
                    ) {
                        TelemetryBus.logWarn(
                            "GROQ",
                            "HTTP 400 with $activeModel ($errorDetail). Retrying with fallback $FALLBACK_TOOL_MODEL…"
                        )
                        activeModel = FALLBACK_TOOL_MODEL
                        val fallbackRequest = request.copy(model = activeModel)
                        response = executeGroqWithRateLimitRetry(
                            api = api,
                            authorization = "Bearer ${settings.groqApiKey}",
                            request = fallbackRequest,
                            onStatusUpdate = onStatusUpdate
                        )
                    } else {
                        val fullError = "Groq HTTP ${response.code()}: $errorDetail"
                        TelemetryBus.logError("GROQ", fullError)
                        return@withContext ReasoningResult.Failure(fullError)
                    }
                }

                if (!response.isSuccessful) {
                    val rawError = response.errorBody()?.string().orEmpty()
                    val errorDetail = parseGroqErrorMessage(rawError, response.message())
                    val fullError = "Groq HTTP ${response.code()}: $errorDetail"
                    TelemetryBus.logError("GROQ", fullError)
                    return@withContext ReasoningResult.Failure(fullError)
                }

                val body = response.body()
                val assistantMessage = body?.choices?.firstOrNull()?.message
                if (assistantMessage == null) {
                    val err = "Groq returned empty choice list."
                    TelemetryBus.logError("GROQ", err)
                    return@withContext ReasoningResult.Failure(err)
                }

                val toolCalls = assistantMessage.toolCalls.orEmpty()
                if (toolCalls.isNotEmpty()) {
                    val normalizedToolCalls = toolCalls.map { call ->
                        call.copy(type = call.type.ifBlank { "function" })
                    }
                    conversation.add(
                        GroqMessage(
                            role = "assistant",
                            content = assistantMessage.content,
                            toolCalls = normalizedToolCalls
                        )
                    )

                    for (toolCall in normalizedToolCalls) {
                        onStatusUpdate("Executing tool: ${toolCall.function.name}…")
                        val isReadScreen = toolCall.function.name == "device_action" &&
                            toolCall.function.arguments.contains("\"read_screen\"", ignoreCase = true) &&
                            !toolCall.function.arguments.contains("\"actions\"", ignoreCase = true)

                        val toolResult = if (lastActionChangedScreen && isReadScreen) {
                            TelemetryBus.logInfo("TOOL", "Skipped redundant read_screen; returning MD5-checked screen")
                            val settled = screenReader.refreshSnapshot().take(1500)
                            val md5 = screenReader.computeMd5(settled)
                            if (md5 == lastSentScreenMd5) {
                                "[SCREEN UNCHANGED — identical MD5 hash ($md5)]"
                            } else {
                                lastSentScreenMd5 = md5
                                "Settled screen:\n$settled"
                            }
                        } else {
                            val rawResult = executeToolCall(toolCall)
                            if (isReadScreen) {
                                val md5 = screenReader.computeMd5(rawResult.take(1500))
                                if (md5 == lastSentScreenMd5) {
                                    TelemetryBus.logInfo("SYS", "read_screen MD5 unchanged ($md5); suppressing duplicate payload")
                                    "[SCREEN UNCHANGED — identical MD5 hash]"
                                } else {
                                    lastSentScreenMd5 = md5
                                    rawResult
                                }
                            } else {
                                if (rawResult.contains("[UPDATED SCREEN SNAPSHOT")) {
                                    val live = screenReader.latestScreenText.value.take(1500)
                                    if (live.isNotBlank()) {
                                        lastSentScreenMd5 = screenReader.computeMd5(live)
                                    }
                                }
                                rawResult
                            }
                        }

                        lastActionChangedScreen = toolResult.contains("[UPDATED SCREEN SNAPSHOT")
                        executedActions.add("${toolCall.function.name}: ${toolResult.take(120)}")

                        chatDao.insertMessage(
                            ChatMessage(
                                role = "tool",
                                content = toolResult,
                                toolCallId = toolCall.id,
                                toolName = toolCall.function.name
                            )
                        )

                        conversation.add(
                            GroqMessage(
                                role = "tool",
                                content = toolResult,
                                toolCallId = toolCall.id,
                                name = toolCall.function.name
                            )
                        )
                    }
                    continue
                }

                finalAssistantText = assistantMessage.content.orEmpty().trim()
                if (finalAssistantText.isEmpty()) {
                    finalAssistantText = "Completed reasoning cycle with no text output."
                }
                break
            }

            if (finalAssistantText.isBlank()) {
                finalAssistantText = "Max tool reasoning cycles ($MAX_TOOL_ITERATIONS) reached."
            }

            val inlineResults = actionExecutor.extractAndExecuteInlineActions(finalAssistantText)
            if (inlineResults.isNotEmpty()) {
                executedActions.addAll(inlineResults)
                val live = screenReader.latestScreenText.value.take(1500)
                if (live.isNotBlank()) {
                    lastSentScreenMd5 = screenReader.computeMd5(live)
                }
                TelemetryBus.logAction("ACTION", "Executed ${inlineResults.size} inline action batch/block(s)")
            }

            chatDao.insertMessage(
                ChatMessage(
                    role = "assistant",
                    content = finalAssistantText
                )
            )
            TelemetryBus.logAi("HIVE", finalAssistantText.take(240))

            ReasoningResult.Success(
                reply = finalAssistantText,
                actionsExecuted = executedActions,
                route = InferenceRoute.CLOUD_GROQ
            )
        } catch (e: CancellationException) {
            val warnMsg = "Reasoning loop cancelled: ${e.message ?: "stopped"}"
            TelemetryBus.logWarn("AI", warnMsg)
            ReasoningResult.Failure(warnMsg)
        } catch (e: Exception) {
            val err = "Reasoning failure: ${e.message ?: e::class.java.simpleName}"
            TelemetryBus.logError("AI", err)
            ReasoningResult.Failure(err)
        }
    }

    private suspend fun executeGroqWithRateLimitRetry(
        api: GroqApi,
        authorization: String,
        request: GroqChatRequest,
        onStatusUpdate: (String) -> Unit
    ): Response<GroqChatResponse> {
        var attempt = 0
        while (true) {
            val response = api.createChatCompletion(
                authorization = authorization,
                request = request
            )
            if (response.code() != 429 || attempt >= MAX_RATE_LIMIT_RETRIES) {
                return response
            }
            val backoffMultiplier = 1L shl attempt
            val waitMs = rateLimitCooldownMs * backoffMultiplier
            attempt++
            val waitSec = (waitMs / 1000L).coerceAtLeast(1L)
            TelemetryBus.logWarn(
                "SYS",
                "Rate limit hit. Cooling down for $waitSec seconds... (backoff attempt $attempt/$MAX_RATE_LIMIT_RETRIES)"
            )
            voiceFeedbackManager?.speakStatus("Rate limit reached. Cooling down for $waitSec seconds.")
            onStatusUpdate("Rate limit hit — cooling down ${waitSec}s…")
            delay(waitMs)
        }
    }

    private fun parseGroqErrorMessage(rawError: String, fallbackStatusMsg: String): String {
        if (rawError.isBlank()) return fallbackStatusMsg
        return try {
            val envelope = json.decodeFromString<GroqErrorEnvelope>(rawError)
            val detail = envelope.error
            if (detail != null && !detail.message.isNullOrBlank()) {
                val paramNote = detail.param?.let { " [param: $it]" } ?: ""
                val codeNote = detail.code?.let { " ($it)" } ?: ""
                "${detail.message}$paramNote$codeNote"
            } else {
                rawError
            }
        } catch (_: Exception) {
            rawError
        }
    }

    private fun buildEffectiveSystemPrompt(basePrompt: String): String {
        if (skillManager == null || basePrompt.contains("read_pdf") && basePrompt.contains("advanced_search")) {
            return basePrompt
        }
        return """
            $basePrompt

            [MULTI-AGENT SKILLS AVAILABLE]
            Choose the most direct JSON tool for the objective:
            - `read_pdf`: Extract text from a local PDF path or content URI and summarize it.
            - `manage_calendar`: Read, create, or update Google Calendar events (`operation`: read/create/update).
            - `system_control`: Control device `wifi`, `bluetooth`, `brightness`, or `volume` directly via Shizuku.
            - `advanced_search`: Search the web and scrape the top 3 URLs with Jsoup for deep context.
            - `send_direct_message`: Send instant headless replies on WhatsApp, Telegram, or Messenger via protocol bridge.
        """.trimIndent()
    }

    private suspend fun executeToolCall(toolCall: GroqToolCall): String {
        val fnName = toolCall.function.name
        val rawArgs = toolCall.function.arguments

        return try {
            when {
                fnName == "search_web" -> {
                    val argsObj = json.parseToJsonElement(rawArgs).jsonObject
                    val query = argsObj["query"]?.jsonPrimitive?.content.orEmpty()
                    TelemetryBus.logAction("TOOL", "search_web(query=\"$query\")")
                    if (query.isNotBlank()) {
                        voiceFeedbackManager?.speakStatus("Searching web for $query.")
                    }
                    webSearchEngine.search(query)
                }

                fnName == "device_action" -> {
                    TelemetryBus.logAction("TOOL", "device_action($rawArgs)")
                    actionExecutor.executeJson(rawArgs)
                }

                skillManager != null && skillManager.isSkillName(fnName) -> {
                    TelemetryBus.logAction("SKILL", "Dispatching multi-agent skill $fnName")
                    skillManager.executeSkill(fnName, rawArgs)
                }

                else -> {
                    TelemetryBus.logWarn("TOOL", "Unknown tool requested: $fnName")
                    "Unsupported tool: $fnName"
                }
            }
        } catch (e: Exception) {
            val err = "Tool $fnName error: ${e.message ?: e::class.java.simpleName}"
            TelemetryBus.logError("TOOL", err)
            err
        }
    }

    fun buildToolDefinitions(): List<GroqTool> {
        val searchSchema: JsonObject = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("query") {
                    put("type", "string")
                    put("description", "The search query string.")
                }
            }
            put("required", buildJsonArray { add(JsonPrimitive("query")) })
        }

        val singleActionProperties: JsonObject = buildJsonObject {
            putJsonObject("action") {
                put("type", "string")
                put(
                    "description",
                    "Action type: shizuku_tap, tap, shizuku_swipe, wait, shizuku_shell, launch_app, type_text, click_text, press_back, press_home, read_screen"
                )
            }
            putJsonObject("x") { put("type", "integer") }
            putJsonObject("y") { put("type", "integer") }
            putJsonObject("x1") { put("type", "integer") }
            putJsonObject("y1") { put("type", "integer") }
            putJsonObject("x2") { put("type", "integer") }
            putJsonObject("y2") { put("type", "integer") }
            putJsonObject("ms") { put("type", "integer") }
            putJsonObject("duration_ms") { put("type", "integer") }
            putJsonObject("text") { put("type", "string") }
            putJsonObject("command") { put("type", "string") }
            putJsonObject("package") { put("type", "string") }
            putJsonObject("opens_new_screen") { put("type", "boolean") }
        }

        val actionSchema: JsonObject = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("actions") {
                    put("type", "array")
                    put(
                        "description",
                        "Chained batch array of sequential actions executed without waiting for another AI turn (e.g., tap followed by wait)."
                    )
                    putJsonObject("items") {
                        put("type", "object")
                        put("properties", singleActionProperties)
                        put("required", buildJsonArray { add(JsonPrimitive("action")) })
                    }
                }
                singleActionProperties.forEach { (key, value) ->
                    put(key, value)
                }
            }
        }

        val baseTools = listOf(
            GroqTool(
                type = "function",
                function = GroqToolFunction(
                    name = "search_web",
                    description = "Search the web for real-time information.",
                    parameters = searchSchema
                )
            ),
            GroqTool(
                type = "function",
                function = GroqToolFunction(
                    name = "device_action",
                    description = "Execute a single action or a chained `actions` array of sequential device control actions via Shizuku ADB or AccessibilityService.",
                    parameters = actionSchema
                )
            )
        )
        return baseTools + skillManager?.buildSkillTools().orEmpty()
    }

    companion object {
        private const val MAX_TOOL_ITERATIONS = 6
        private const val FALLBACK_TOOL_MODEL = "openai/gpt-oss-20b"
        const val RATE_LIMIT_COOLDOWN_MS = 15_000L
        private const val MAX_RATE_LIMIT_RETRIES = 3
        private const val UNCHANGED_SCREEN_WAIT_MS = 500L
    }
}
