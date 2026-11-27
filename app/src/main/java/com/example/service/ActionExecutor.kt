package com.example.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class DeviceActionPayload(
    val action: String,
    val x: Int? = null,
    val y: Int? = null,
    val x1: Int? = null,
    val y1: Int? = null,
    val x2: Int? = null,
    val y2: Int? = null,
    @SerialName("duration_ms")
    val durationMs: Int? = null,
    val text: String? = null,
    val command: String? = null,
    @SerialName("package")
    val packageName: String? = null,
    @SerialName("package_name")
    val altPackageName: String? = null
)

class ActionExecutor(
    private val shizukuManager: ShizukuManager,
    private val voiceFeedbackManager: VoiceFeedbackManager? = null
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    // Dedicated agent execution scope independent of ViewModel/UI lifecycle
    private val actionScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    suspend fun executeJson(jsonPayload: String): String {
        val payload = try {
            json.decodeFromString<DeviceActionPayload>(jsonPayload.trim())
        } catch (e: Exception) {
            val err = "Invalid action JSON: ${e.message}"
            TelemetryBus.logError("ACTION", err)
            return err
        }
        return executePayload(payload)
    }

    suspend fun executePayload(payload: DeviceActionPayload): String {
        val actionName = payload.action.lowercase()
        TelemetryBus.logAction("ACTION", "Queuing device_action '$actionName' on detached agent scope")

        val deferred = actionScope.async {
            withTimeout(ACTION_TIMEOUT_MS) {
                executeInternal(payload, actionName)
            }
        }

        return try {
            deferred.await()
        } catch (e: TimeoutCancellationException) {
            val msg = "Device action '$actionName' timed out after ${ACTION_TIMEOUT_MS}ms."
            TelemetryBus.logWarn("ACTION", msg)
            msg
        } catch (e: CancellationException) {
            val msg = "Action waiter cancelled for '$actionName' (detached execution continues): ${e.message ?: "cancelled"}"
            TelemetryBus.logWarn("ACTION", msg)
            msg
        } catch (e: Exception) {
            val err = "Action execution failed: ${e.message ?: e::class.java.simpleName}"
            TelemetryBus.logError("ACTION", err)
            err
        }
    }

    private suspend fun executeInternal(payload: DeviceActionPayload, actionName: String): String {
        return when (actionName) {
            "shizuku_tap", "tap" -> {
                val x = payload.x ?: return "Missing x coordinate for shizuku_tap"
                val y = payload.y ?: return "Missing y coordinate for shizuku_tap"
                val cmd = "input tap $x $y"
                TelemetryBus.logAction("ACTION", "Executing command: $cmd")
                val res = shizukuManager.executeCommand(cmd)
                if (res.success) {
                    TelemetryBus.logInfo("ACTION", "Tap sent; waiting ${POST_INPUT_DELAY_MS}ms for UI settle")
                    delay(POST_INPUT_DELAY_MS)
                    "Tapped ($x, $y) via Shizuku and waited ${POST_INPUT_DELAY_MS}ms for UI settle."
                } else {
                    "Tap failed (${res.exitCode}): ${res.output}"
                }
            }

            "shizuku_swipe", "swipe" -> {
                val x1 = payload.x1 ?: return "Missing x1 for shizuku_swipe"
                val y1 = payload.y1 ?: return "Missing y1 for shizuku_swipe"
                val x2 = payload.x2 ?: return "Missing x2 for shizuku_swipe"
                val y2 = payload.y2 ?: return "Missing y2 for shizuku_swipe"
                val dur = (payload.durationMs ?: 300).coerceIn(50, 3000)
                val cmd = "input swipe $x1 $y1 $x2 $y2 $dur"
                TelemetryBus.logAction("ACTION", "Executing command: $cmd")
                val res = shizukuManager.executeCommand(cmd)
                if (res.success) {
                    TelemetryBus.logInfo("ACTION", "Swipe sent; waiting ${POST_SWIPE_DELAY_MS}ms for scroll animation to finish")
                    voiceFeedbackManager?.speakStatus("Swiped screen.")
                    delay(POST_SWIPE_DELAY_MS)
                    val freshSnapshot = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                    "Swiped ($x1,$y1)->($x2,$y2) in ${dur}ms and waited ${POST_SWIPE_DELAY_MS}ms for scroll animation to finish.\n[UPDATED SCREEN SNAPSHOT]\n$freshSnapshot"
                } else {
                    voiceFeedbackManager?.speakStatus("Swipe action failed.")
                    "Swipe failed (${res.exitCode}): ${res.output}"
                }
            }

            "shizuku_shell", "shell" -> {
                val cmd = payload.command?.trim().orEmpty()
                if (cmd.isEmpty()) return "Missing command for shizuku_shell"
                TelemetryBus.logAction("ACTION", "Executing command: $cmd")
                val res = shizukuManager.executeCommand(cmd)
                if (res.success) {
                    val lowerCmd = cmd.lowercase()
                    when {
                        lowerCmd.contains("am start") || lowerCmd.contains("monkey ") -> {
                            TelemetryBus.logInfo("ACTION", "Shell launch detected; waiting ${POST_LAUNCH_DELAY_MS}ms for new app UI")
                            voiceFeedbackManager?.speakStatus("Launching application.")
                            delay(POST_LAUNCH_DELAY_MS)
                            val screen = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                            "Shell exit=${res.exitCode}: ${res.output.ifEmpty { "(ok)" }}\n[UPDATED SCREEN SNAPSHOT AFTER ${POST_LAUNCH_DELAY_MS}ms]\n$screen"
                        }
                        lowerCmd.contains("input swipe") -> {
                            TelemetryBus.logInfo("ACTION", "Shell swipe detected; waiting ${POST_SWIPE_DELAY_MS}ms for scroll animation to finish")
                            voiceFeedbackManager?.speakStatus("Swiped screen.")
                            delay(POST_SWIPE_DELAY_MS)
                            val screen = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                            "Shell exit=${res.exitCode}: ${res.output.ifEmpty { "(ok)" }}\n[UPDATED SCREEN SNAPSHOT AFTER ${POST_SWIPE_DELAY_MS}ms]\n$screen"
                        }
                        lowerCmd.contains("input tap") ||
                            lowerCmd.contains("input keyevent") -> {
                            TelemetryBus.logInfo("ACTION", "Shell input detected; waiting ${POST_INPUT_DELAY_MS}ms for UI settle")
                            delay(POST_INPUT_DELAY_MS)
                            "Shell exit=${res.exitCode}: ${res.output.ifEmpty { "(no output)" }}"
                        }
                        else -> {
                            voiceFeedbackManager?.speakStatus("Shell command completed.")
                            "Shell exit=${res.exitCode}: ${res.output.ifEmpty { "(no output)" }}"
                        }
                    }
                } else {
                    voiceFeedbackManager?.speakStatus("Shell command failed.")
                    "Shell exit=${res.exitCode}: ${res.output.ifEmpty { "(no output)" }}"
                }
            }

            "launch_app" -> {
                val pkg = (payload.packageName ?: payload.altPackageName)?.trim().orEmpty()
                if (pkg.isEmpty()) return "Missing package for launch_app"
                val safePkg = pkg.replace(Regex("[^A-Za-z0-9._]"), "")
                val cmd = "monkey -p $safePkg -c android.intent.category.LAUNCHER 1"
                TelemetryBus.logAction("ACTION", "Executing command: $cmd")
                val res = shizukuManager.executeCommand(cmd)
                if (res.success) {
                    val spokenApp = formatPackageNameForSpeech(safePkg)
                    TelemetryBus.logInfo("ACTION", "Launched $safePkg; waiting ${POST_LAUNCH_DELAY_MS}ms for new screen to load")
                    voiceFeedbackManager?.speakStatus("Launching $spokenApp.")
                    delay(POST_LAUNCH_DELAY_MS)
                    val freshSnapshot = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                    "Launched $safePkg via Shizuku and waited ${POST_LAUNCH_DELAY_MS}ms for the new screen to load. Do NOT press HOME or re-launch $safePkg.\n[UPDATED SCREEN SNAPSHOT]\n$freshSnapshot"
                } else {
                    voiceFeedbackManager?.speakStatus("Failed to launch ${formatPackageNameForSpeech(safePkg)}.")
                    "Launch failed (${res.exitCode}): ${res.output}"
                }
            }

            "type_text" -> {
                val text = payload.text ?: return "Missing text for type_text"
                TelemetryBus.logAction("ACTION", "Executing type_text (${text.length} chars)")
                val injected = EntityAccessibilityService.injectText(text)
                if (injected) {
                    voiceFeedbackManager?.speakStatus("Text entered.")
                    delay(500L)
                    "Injected text into focused input field."
                } else {
                    val escaped = text.replace("\"", "\\\"").replace(" ", "%s")
                    val cmd = "input text \"$escaped\""
                    TelemetryBus.logAction("ACTION", "Executing command: $cmd")
                    val fallback = shizukuManager.executeCommand(cmd)
                    if (fallback.success) {
                        voiceFeedbackManager?.speakStatus("Text entered.")
                        delay(POST_INPUT_DELAY_MS)
                        "Injected text via Shizuku input fallback."
                    } else {
                        "Failed to inject text via Accessibility or Shizuku: ${fallback.output}"
                    }
                }
            }

            "click_text" -> {
                val text = payload.text?.trim().orEmpty()
                if (text.isEmpty()) return "Missing text for click_text"
                TelemetryBus.logAction("ACTION", "Executing click_text: \"$text\"")
                val ok = EntityAccessibilityService.clickByText(text)
                if (ok) {
                    voiceFeedbackManager?.speakStatus("Selected $text.")
                    delay(POST_INPUT_DELAY_MS)
                    "Clicked node \"$text\" via Accessibility and waited ${POST_INPUT_DELAY_MS}ms for UI settle."
                } else {
                    "No clickable UI node matching \"$text\" found."
                }
            }

            "press_back" -> {
                TelemetryBus.logAction("ACTION", "Executing press_back")
                if (EntityAccessibilityService.performBack()) {
                    voiceFeedbackManager?.speakStatus("Navigating back.")
                    delay(POST_INPUT_DELAY_MS)
                    "Executed BACK via Accessibility and waited ${POST_INPUT_DELAY_MS}ms."
                } else {
                    val cmd = "input keyevent 4"
                    TelemetryBus.logAction("ACTION", "Executing command: $cmd")
                    val res = shizukuManager.executeCommand(cmd)
                    if (res.success) {
                        voiceFeedbackManager?.speakStatus("Navigating back.")
                        delay(POST_INPUT_DELAY_MS)
                        "Executed BACK via Shizuku and waited ${POST_INPUT_DELAY_MS}ms."
                    } else {
                        "BACK failed: ${res.output}"
                    }
                }
            }

            "press_home" -> {
                TelemetryBus.logAction("ACTION", "Executing press_home")
                if (EntityAccessibilityService.performHome()) {
                    voiceFeedbackManager?.speakStatus("Returning home.")
                    delay(POST_INPUT_DELAY_MS)
                    "Executed HOME via Accessibility and waited ${POST_INPUT_DELAY_MS}ms."
                } else {
                    val cmd = "input keyevent 3"
                    TelemetryBus.logAction("ACTION", "Executing command: $cmd")
                    val res = shizukuManager.executeCommand(cmd)
                    if (res.success) {
                        voiceFeedbackManager?.speakStatus("Returning home.")
                        delay(POST_INPUT_DELAY_MS)
                        "Executed HOME via Shizuku and waited ${POST_INPUT_DELAY_MS}ms."
                    } else {
                        "HOME failed: ${res.output}"
                    }
                }
            }

            "read_screen" -> {
                TelemetryBus.logAction("ACTION", "Executing read_screen")
                EntityAccessibilityService.refreshScreenSnapshot()
            }

            else -> "Unsupported action: ${payload.action}"
        }
    }

    suspend fun extractAndExecuteInlineActions(aiResponseText: String): List<String> {
        val results = mutableListOf<String>()
        val candidates = findJsonObjectsContainingAction(aiResponseText)
        for (rawJson in candidates) {
            results.add(executeJson(rawJson))
        }
        return results
    }

    private fun findJsonObjectsContainingAction(text: String): List<String> {
        val objects = mutableListOf<String>()
        var depth = 0
        var startIndex = -1
        var inString = false
        var escaped = false

        for (i in text.indices) {
            val ch = text[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\' && inString) {
                escaped = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (inString) continue

            if (ch == '{') {
                if (depth == 0) startIndex = i
                depth++
            } else if (ch == '}' && depth > 0) {
                depth--
                if (depth == 0 && startIndex != -1) {
                    val candidate = text.substring(startIndex, i + 1)
                    if (candidate.contains("\"action\"")) {
                        objects.add(candidate)
                    }
                    startIndex = -1
                }
            }
        }
        return objects
    }

    companion object {
        private const val ACTION_TIMEOUT_MS = 15_000L
        private const val POST_LAUNCH_DELAY_MS = 2_500L
        private const val POST_SWIPE_DELAY_MS = 2_000L
        private const val POST_INPUT_DELAY_MS = 1_000L

        private fun formatPackageNameForSpeech(packageName: String): String {
            val parts = packageName.split('.').filter {
                it.isNotBlank() && it !in setOf("com", "org", "net", "android", "google", "app")
            }
            return parts.lastOrNull()?.replace('_', ' ') ?: packageName
        }
    }
}
