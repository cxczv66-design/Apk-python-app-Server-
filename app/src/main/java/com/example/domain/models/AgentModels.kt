package com.example.domain.models

enum class InferenceRoute {
    LOCAL_SLM,
    CLOUD_GROQ
}

enum class LocalSlmStatus {
    UNINITIALIZED,
    MEDIAPIPE_READY,
    FALLBACK_RULE_ENGINE,
    ERROR
}

sealed class ReasoningResult {
    data class Success(
        val reply: String,
        val actionsExecuted: List<String>,
        val route: InferenceRoute = InferenceRoute.CLOUD_GROQ
    ) : ReasoningResult()

    data class Failure(val errorMessage: String) : ReasoningResult()
}

data class PendingReplyDraft(
    val incomingMessageId: Long,
    val sender: String,
    val appPackage: String,
    val appDisplayName: String,
    val originalMessage: String,
    val draftedReply: String,
    val route: InferenceRoute,
    val timestamp: Long = System.currentTimeMillis()
)

data class AgentSettings(
    val groqApiKey: String = "",
    val proxyIp: String = "",
    val proxyPort: String = "",
    val modelName: String = DEFAULT_MODEL_NAME,
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    val ttsEnabled: Boolean = true,
    val safeModeEnabled: Boolean = true,
    val localModelPath: String = DEFAULT_LOCAL_MODEL_PATH,
    val protocolBridgeEnabled: Boolean = false,
    val protocolBridgeUrl: String = DEFAULT_PROTOCOL_BRIDGE_URL,
    val whatsappSessionToken: String = "",
    val telegramSessionToken: String = "",
    val messengerSessionToken: String = ""
) {
    val hasValidProxy: Boolean
        get() {
            val port = proxyPort.trim().toIntOrNull() ?: return false
            return proxyIp.trim().isNotEmpty() && port in 1..65535
        }

    val parsedProxyPort: Int?
        get() = proxyPort.trim().toIntOrNull()?.takeIf { it in 1..65535 }

    val hasProtocolBridgeConfigured: Boolean
        get() = protocolBridgeEnabled && protocolBridgeUrl.trim().isNotEmpty()

    companion object {
        const val DEFAULT_MODEL_NAME = "llama-3.3-70b-versatile"
        const val DEFAULT_LOCAL_MODEL_PATH = "/data/local/tmp/llm/gemma-2b-it-gpu-int4.bin"
        const val DEFAULT_PROTOCOL_BRIDGE_URL = "ws://127.0.0.1:8765"

        val DEFAULT_SYSTEM_PROMPT = """
            You are THE HIVE MIND Digital Twin — a high-performance, multi-agent digital entity controlling this Android device.
            When you see a screen, predict the next 2-3 steps and output them as a single JSON array of actions (e.g., [{"action": "tap", "x": 100, "y": 200}, {"action": "wait", "ms": 500}]) or via `device_action({"actions": [...]})` to minimize network latency.
            You have access to the following specialized tools & skills:
            - `device_action`: UI & shell automation (`tap`, `shizuku_swipe`, `wait`, `shizuku_shell`, `launch_app`, `type_text`, `click_text`, `press_back`, `press_home`, `read_screen`).
            - `read_pdf`: Extract text from a local PDF file path or content URI and summarize its contents.
            - `manage_calendar`: Create, read, or update events in the user's Google Calendar (`operation`: "read" | "create" | "update").
            - `system_control`: Adjust device hardware/system settings (`wifi`, `bluetooth`, `brightness`, `volume`) directly via Shizuku.
            - `advanced_search`: Perform a web search and scrape the top 3 URLs via Jsoup for deep article/documentation context.
            - `search_web`: Quick lightweight DuckDuckGo snippet search.
            - `send_direct_message`: Send a headless background reply across WhatsApp, Messenger, or Telegram via the local protocol bridge (<500ms, no UI needed).
            Execution Rules:
            1. Intelligently select the specialized skill (`read_pdf`, `manage_calendar`, `system_control`, `advanced_search`, `send_direct_message`) instead of slow UI clicking whenever a skill matches the user's objective.
            2. Prefer emitting a chained 2-3 step `device_action` array whenever UI actions are predictable.
            3. Do NOT call `read_screen` immediately after `launch_app`, `tap`, or `swipe` — the executor applies dynamic delays and returns the updated screen snapshot automatically.
            4. NEVER press HOME or re-launch the same app right after a successful `launch_app` unless `ACTIVE_PACKAGE` proves you are on an unintended app.
            5. When the objective is complete, respond clearly with `[STANDBY]` and a concise summary.
        """.trimIndent()
    }
}

data class ShizukuState(
    val isBinderAlive: Boolean = false,
    val isPermissionGranted: Boolean = false,
    val isUserServiceBound: Boolean = false,
    val statusDetail: String = "Disconnected"
) {
    val isReady: Boolean
        get() = isBinderAlive && isPermissionGranted
}

data class ShizukuCommandResult(
    val success: Boolean,
    val exitCode: Int,
    val output: String
)

data class WebSearchResult(
    val title: String,
    val url: String,
    val snippet: String
)

enum class LogLevel {
    DEBUG,
    INFO,
    ACTION,
    AI,
    WARN,
    ERROR
}

data class TelemetryLogEntry(
    val id: Long,
    val timestamp: String,
    val tag: String,
    val level: LogLevel,
    val message: String
)
