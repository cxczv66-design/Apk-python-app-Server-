package com.example.domain.repository

import com.example.data.local.AgentSettings
import com.example.data.local.ChatDao
import com.example.data.local.ChatMessage
import com.example.data.local.SecurePreferencesManager
import com.example.data.remote.GroqApi
import com.example.data.remote.GroqChatRequest
import com.example.data.remote.GroqChatResponse
import com.example.data.remote.GroqErrorEnvelope
import com.example.data.remote.GroqMessage
import com.example.data.remote.GroqTool
import com.example.data.remote.GroqToolCall
import com.example.data.remote.GroqToolFunction
import com.example.data.remote.NetworkModule
import com.example.data.remote.WebSearchEngine
import com.example.service.ActionExecutor
import com.example.service.EntityAccessibilityService
import com.example.service.TelemetryBus
import com.example.service.VoiceFeedbackManager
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

sealed class ReasoningResult {
    data class Success(val reply: String, val actionsExecuted: List<String>) : ReasoningResult()
    data class Failure(val errorMessage: String) : ReasoningResult()
}

class AIAgentRepository(
    private val chatDao: ChatDao,
    private val preferencesManager: SecurePreferencesManager,
    private val networkModule: NetworkModule,
    private val webSearchEngine: WebSearchEngine,
    private val actionExecutor: ActionExecutor,
    private val voiceFeedbackManager: VoiceFeedbackManager? = null,
    private val rateLimitCooldownMs: Long = RATE_LIMIT_COOLDOWN_MS
) {
    private val json: Json = networkModule.json

    @Volatile
    private var lastSentScreenSnapshot: String? = null

    val allMessages: Flow<List<ChatMessage>> = chatDao.observeAllMessages()

    suspend fun clearMemory() = withContext(Dispatchers.IO) {
        chatDao.clearAllMessages()
        TelemetryBus.logInfo("MEMORY", "Room database memory purged")
    }

    suspend fun runReasoningLoop(
        userInput: String,
        includeScreenContext: Boolean = true,
        onStatusUpdate: (String) -> Unit = {}
    ): ReasoningResult = withContext(Dispatchers.IO) {
        val settings = preferencesManager.getSettings()
        if (settings.groqApiKey.isBlank()) {
            val err = "Groq API Key is missing. Configure it in Settings."
            TelemetryBus.logError("AI", err)
            return@withContext ReasoningResult.Failure(err)
        }

        val cleanInput = userInput.trim()
        if (cleanInput.isEmpty()) {
            return@withContext ReasoningResult.Failure("Empty directive provided.")
        }

        try {
            onStatusUpdate("Loading neural memory…")
            val history = chatDao.getLastMessages(limit = 20)

            val rawSnapshot = if (includeScreenContext) {
                EntityAccessibilityService.latestScreenText.value.take(1500)
            } else {
                ""
            }

            val previousSnapshot = lastSentScreenSnapshot
            val hasSignificantChange = rawSnapshot.isNotBlank() && (
                previousSnapshot == null ||
                    EntityAccessibilityService.hasSignificantScreenChange(previousSnapshot, rawSnapshot)
                )

            val augmentedUserPrompt = when {
                rawSnapshot.isBlank() -> cleanInput
                hasSignificantChange -> {
                    lastSentScreenSnapshot = rawSnapshot
                    "$cleanInput\n\n[CURRENT DEVICE SCREEN SNAPSHOT]\n$rawSnapshot"
                }
                else -> {
                    TelemetryBus.logInfo(
                        "SYS",
                        "Screen change <= 5%; skipping duplicate screen snapshot to conserve API quota."
                    )
                    "$cleanInput\n\n[SCREEN UNCHANGED — <=5% difference from last turn; omitted]"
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
            conversation.add(
                GroqMessage(
                    role = "system",
                    content = settings.systemPrompt
                )
            )

            // Rehydrate last 20 messages safely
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
            var lastActionWasLaunchOrSwipe = false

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

                // If HTTP 400 occurs, parse error.message and optionally retry once with robust fallback model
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
                    // Preserve toolCalls with explicit type = "function"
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
                        val isLaunchOrSwipe = toolCall.function.name == "device_action" && (
                            toolCall.function.arguments.contains("\"launch_app\"", ignoreCase = true) ||
                                toolCall.function.arguments.contains("\"shizuku_swipe\"", ignoreCase = true) ||
                                toolCall.function.arguments.contains("\"swipe\"", ignoreCase = true)
                            )

                        val toolResult = if (lastActionWasLaunchOrSwipe &&
                            toolCall.function.name == "device_action" &&
                            toolCall.function.arguments.contains("\"read_screen\"", ignoreCase = true)
                        ) {
                            TelemetryBus.logInfo("TOOL", "Skipped redundant read_screen immediately after launch/swipe")
                            val settled = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                            val prev = lastSentScreenSnapshot
                            if (prev != null && !EntityAccessibilityService.hasSignificantScreenChange(prev, settled)) {
                                "Screen settled with <=5% change since last snapshot."
                            } else {
                                lastSentScreenSnapshot = settled
                                "Action already waited for the new screen to settle. Current UI:\n$settled"
                            }
                        } else {
                            val rawResult = executeToolCall(toolCall)
                            if (toolCall.function.name == "device_action" &&
                                toolCall.function.arguments.contains("\"read_screen\"", ignoreCase = true)
                            ) {
                                val prev = lastSentScreenSnapshot
                                if (prev != null && !EntityAccessibilityService.hasSignificantScreenChange(prev, rawResult)) {
                                    TelemetryBus.logInfo("SYS", "read_screen delta <= 5%; suppressing duplicate screen payload")
                                    "[SCREEN UNCHANGED — <=5% difference from previous snapshot]"
                                } else {
                                    lastSentScreenSnapshot = rawResult.take(1500)
                                    rawResult
                                }
                            } else {
                                rawResult
                            }
                        }

                        lastActionWasLaunchOrSwipe = isLaunchOrSwipe &&
                            !toolResult.startsWith("Launch failed", ignoreCase = true) &&
                            !toolResult.startsWith("Swipe failed", ignoreCase = true)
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

            // Also execute any inline JSON device action blocks emitted directly in text
            val inlineResults = actionExecutor.extractAndExecuteInlineActions(finalAssistantText)
            if (inlineResults.isNotEmpty()) {
                executedActions.addAll(inlineResults)
                TelemetryBus.logAction("ACTION", "Executed ${inlineResults.size} inline action(s)")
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
                actionsExecuted = executedActions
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
            attempt++
            TelemetryBus.logWarn("SYS", "Rate limit hit. Cooling down for 15 seconds...")
            voiceFeedbackManager?.speakStatus("Rate limit reached. Cooling down for 15 seconds.")
            onStatusUpdate("Rate limit hit — cooling down 15s…")
            delay(rateLimitCooldownMs)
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

    private suspend fun executeToolCall(toolCall: GroqToolCall): String {
        val fnName = toolCall.function.name
        val rawArgs = toolCall.function.arguments

        return try {
            when (fnName) {
                "search_web" -> {
                    val argsObj = json.parseToJsonElement(rawArgs).jsonObject
                    val query = argsObj["query"]?.jsonPrimitive?.content.orEmpty()
                    TelemetryBus.logAction("TOOL", "search_web(query=\"$query\")")
                    if (query.isNotBlank()) {
                        voiceFeedbackManager?.speakStatus("Searching web for $query.")
                    }
                    webSearchEngine.search(query)
                }

                "device_action" -> {
                    TelemetryBus.logAction("TOOL", "device_action($rawArgs)")
                    actionExecutor.executeJson(rawArgs)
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

        val actionSchema: JsonObject = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("action") {
                    put("type", "string")
                    put(
                        "description",
                        "Action type: shizuku_tap, shizuku_swipe, shizuku_shell, launch_app, type_text, click_text, press_back, press_home, read_screen"
                    )
                }
                putJsonObject("x") { put("type", "integer") }
                putJsonObject("y") { put("type", "integer") }
                putJsonObject("x1") { put("type", "integer") }
                putJsonObject("y1") { put("type", "integer") }
                putJsonObject("x2") { put("type", "integer") }
                putJsonObject("y2") { put("type", "integer") }
                putJsonObject("duration_ms") { put("type", "integer") }
                putJsonObject("text") { put("type", "string") }
                putJsonObject("command") { put("type", "string") }
                putJsonObject("package") { put("type", "string") }
            }
            put("required", buildJsonArray { add(JsonPrimitive("action")) })
        }

        return listOf(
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
                    description = "Execute a physical device control action via Shizuku ADB or Android AccessibilityService.",
                    parameters = actionSchema
                )
            )
        )
    }

    companion object {
        private const val MAX_TOOL_ITERATIONS = 6
        private const val FALLBACK_TOOL_MODEL = "openai/gpt-oss-20b"
        const val RATE_LIMIT_COOLDOWN_MS = 15_000L
        private const val MAX_RATE_LIMIT_RETRIES = 3
    }
}
