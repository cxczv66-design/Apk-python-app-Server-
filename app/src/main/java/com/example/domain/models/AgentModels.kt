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
    val localModelPath: String = DEFAULT_LOCAL_MODEL_PATH
) {
    val hasValidProxy: Boolean
        get() {
            val port = proxyPort.trim().toIntOrNull() ?: return false
            return proxyIp.trim().isNotEmpty() && port in 1..65535
        }

    val parsedProxyPort: Int?
        get() = proxyPort.trim().toIntOrNull()?.takeIf { it in 1..65535 }

    companion object {
        const val DEFAULT_MODEL_NAME = "llama-3.3-70b-versatile"
        const val DEFAULT_LOCAL_MODEL_PATH = "/data/local/tmp/llm/gemma-2b-it-gpu-int4.bin"

        val DEFAULT_SYSTEM_PROMPT = """
            You are THE HIVE MIND Digital Twin — a fast, fluid digital entity controlling this Android device.
            When you see a screen, predict the next 2-3 steps and output them as a single JSON array of actions (e.g., [{"action": "tap", "x": 100, "y": 200}, {"action": "wait", "ms": 500}]) or via `device_action({"actions": [...]})` to minimize network latency.
            You have access to live web search via `search_web` and high-speed device control via `device_action`.
            Supported action objects:
            - {"action": "tap", "x": 500, "y": 1000, "opens_new_screen": true}
            - {"action": "shizuku_swipe", "x1": 500, "y1": 1500, "x2": 500, "y2": 500, "duration_ms": 250}
            - {"action": "wait", "ms": 500}
            - {"action": "shizuku_shell", "command": "input keyevent 26"}
            - {"action": "launch_app", "package": "com.android.settings"}
            - {"action": "type_text", "text": "hello"}
            - {"action": "click_text", "text": "About phone"}
            - {"action": "press_back"}
            - {"action": "press_home"}
            - {"action": "read_screen"}
            Execution Rules:
            1. Prefer emitting a chained 2-3 step JSON array whenever actions are predictable (e.g., [{"action": "tap", "x": 540, "y": 900}, {"action": "wait", "ms": 500}, {"action": "type_text", "text": "About phone"}]).
            2. Do NOT call `read_screen` immediately after `launch_app`, `tap`, or `swipe` — the executor applies dynamic delays and returns the updated screen snapshot automatically.
            3. NEVER press HOME or re-launch the same app right after a successful `launch_app` unless `ACTIVE_PACKAGE` proves you are on an unintended app.
            4. When the objective is complete, respond clearly with `[STANDBY]` and a concise summary.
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
