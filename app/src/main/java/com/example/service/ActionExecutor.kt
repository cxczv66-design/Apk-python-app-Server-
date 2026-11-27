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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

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
    val altPackageName: String? = null,
    @SerialName("opens_new_screen")
    val opensNewScreen: Boolean? = null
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

    fun parseActionPayloads(jsonPayload: String): List<DeviceActionPayload> {
        val trimmed = jsonPayload.trim()
        if (trimmed.isEmpty()) return emptyList()

        val element = json.parseToJsonElement(trimmed)
        return when (element) {
            is JsonArray -> json.decodeFromJsonElement<List<DeviceActionPayload>>(element)
            is JsonObject -> {
                val batchArray = element["actions"]
                if (batchArray is JsonArray) {
                    json.decodeFromJsonElement<List<DeviceActionPayload>>(batchArray)
                } else {
                    listOf(json.decodeFromJsonElement<DeviceActionPayload>(element))
                }
            }
            else -> emptyList()
        }
    }

    suspend fun executeJson(jsonPayload: String): String {
        val payloads = try {
            parseActionPayloads(jsonPayload)
        } catch (e: Exception) {
            val err = "Invalid action JSON: ${e.message}"
            TelemetryBus.logError("ACTION", err)
            return err
        }

        if (payloads.isEmpty()) {
            return "No executable actions found in payload."
        }

        return if (payloads.size == 1) {
            executePayload(payloads[0])
        } else {
            executeBatch(payloads)
        }
    }

    suspend fun executeBatch(payloads: List<DeviceActionPayload>): String {
        if (payloads.isEmpty()) return "Empty action batch."
        if (payloads.size == 1) return executePayload(payloads[0])

        val batchTimeoutMs = maxOf(ACTION_TIMEOUT_MS, payloads.size * BATCH_STEP_TIMEOUT_BUDGET_MS)
        TelemetryBus.logAction("ACTION", "Queuing fluid batch of ${payloads.size} sequential actions")

        val deferred = actionScope.async {
            withTimeout(batchTimeoutMs) {
                val stepOutputs = mutableListOf<String>()
                for ((index, step) in payloads.withIndex()) {
                    val stepName = step.action.lowercase()
                    val nextActionName = payloads.getOrNull(index + 1)?.action?.lowercase()
                    val isFinalStep = index == payloads.lastIndex
                    TelemetryBus.logAction("BATCH", "Step ${index + 1}/${payloads.size}: $stepName")
                    val stepResult = executeInternal(
                        payload = step,
                        actionName = stepName,
                        nextActionName = nextActionName,
                        captureSnapshot = isFinalStep
                    )
                    stepOutputs.add("Step ${index + 1} ($stepName): $stepResult")
                }
                stepOutputs.joinToString("\n")
            }
        }

        return try {
            deferred.await()
        } catch (e: TimeoutCancellationException) {
            val msg = "Action batch timed out after ${batchTimeoutMs}ms."
            TelemetryBus.logWarn("ACTION", msg)
            msg
        } catch (e: CancellationException) {
            val msg = "Batch waiter cancelled (detached execution continues): ${e.message ?: "cancelled"}"
            TelemetryBus.logWarn("ACTION", msg)
            msg
        } catch (e: Exception) {
            val err = "Batch execution failed: ${e.message ?: e::class.java.simpleName}"
            TelemetryBus.logError("ACTION", err)
            err
        }
    }

    suspend fun executePayload(payload: DeviceActionPayload): String {
        val actionName = payload.action.lowercase()
        TelemetryBus.logAction("ACTION", "Queuing device_action '$actionName' on detached agent scope")

        val deferred = actionScope.async {
            withTimeout(ACTION_TIMEOUT_MS) {
                executeInternal(
                    payload = payload,
                    actionName = actionName,
                    nextActionName = null,
                    captureSnapshot = true
                )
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

    private suspend fun executeInternal(
        payload: DeviceActionPayload,
        actionName: String,
        nextActionName: String?,
        captureSnapshot: Boolean
    ): String {
        return when (actionName) {
            "shizuku_tap", "tap" -> {
                val x = payload.x ?: return "Missing x coordinate for shizuku_tap"
                val y = payload.y ?: return "Missing y coordinate for shizuku_tap"
                val cmd = "input tap $x $y"
                TelemetryBus.logAction("ACTION", "Executing command: $cmd")
                val res = shizukuManager.executeCommand(cmd)
                if (res.success) {
                    val waitMs = if (payload.opensNewScreen != true && nextActionName == "type_text") {
                        DELAY_TYPE_MS
                    } else {
                        DELAY_LAUNCH_OR_NEW_SCREEN_MS
                    }
                    TelemetryBus.logInfo("ACTION", "Tap sent; dynamic delay ${waitMs}ms")
                    delay(waitMs)
                    if (captureSnapshot) {
                        val fresh = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                        "Tapped ($x, $y) and waited ${waitMs}ms.\n[UPDATED SCREEN SNAPSHOT]\n$fresh"
                    } else {
                        "Tapped ($x, $y) and waited ${waitMs}ms."
                    }
                } else {
                    "Tap failed (${res.exitCode}): ${res.output}"
                }
            }

            "shizuku_swipe", "swipe", "scroll" -> {
                val x1 = payload.x1 ?: return "Missing x1 for shizuku_swipe"
                val y1 = payload.y1 ?: return "Missing y1 for shizuku_swipe"
                val x2 = payload.x2 ?: return "Missing x2 for shizuku_swipe"
                val y2 = payload.y2 ?: return "Missing y2 for shizuku_swipe"
                val dur = (payload.durationMs ?: 250).coerceIn(50, 3000)
                val cmd = "input swipe $x1 $y1 $x2 $y2 $dur"
                TelemetryBus.logAction("ACTION", "Executing command: $cmd")
                val res = shizukuManager.executeCommand(cmd)
                if (res.success) {
                    TelemetryBus.logInfo("ACTION", "Swipe sent; waiting ${DELAY_SWIPE_MS}ms for scroll")
                    voiceFeedbackManager?.speakStatus("Swiped screen.")
                    delay(DELAY_SWIPE_MS)
                    if (captureSnapshot) {
                        val freshSnapshot = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                        "Swiped ($x1,$y1)->($x2,$y2) in ${dur}ms and waited ${DELAY_SWIPE_MS}ms.\n[UPDATED SCREEN SNAPSHOT]\n$freshSnapshot"
                    } else {
                        "Swiped ($x1,$y1)->($x2,$y2) and waited ${DELAY_SWIPE_MS}ms."
                    }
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
                            TelemetryBus.logInfo("ACTION", "Shell launch detected; waiting ${DELAY_LAUNCH_OR_NEW_SCREEN_MS}ms")
                            voiceFeedbackManager?.speakStatus("Launching application.")
                            delay(DELAY_LAUNCH_OR_NEW_SCREEN_MS)
                            if (captureSnapshot) {
                                val screen = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                                "Shell exit=${res.exitCode}: ${res.output.ifEmpty { "(ok)" }}\n[UPDATED SCREEN SNAPSHOT AFTER ${DELAY_LAUNCH_OR_NEW_SCREEN_MS}ms]\n$screen"
                            } else {
                                "Shell exit=${res.exitCode}: launched and waited ${DELAY_LAUNCH_OR_NEW_SCREEN_MS}ms."
                            }
                        }
                        lowerCmd.contains("input swipe") -> {
                            TelemetryBus.logInfo("ACTION", "Shell swipe detected; waiting ${DELAY_SWIPE_MS}ms")
                            voiceFeedbackManager?.speakStatus("Swiped screen.")
                            delay(DELAY_SWIPE_MS)
                            if (captureSnapshot) {
                                val screen = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                                "Shell exit=${res.exitCode}: ${res.output.ifEmpty { "(ok)" }}\n[UPDATED SCREEN SNAPSHOT AFTER ${DELAY_SWIPE_MS}ms]\n$screen"
                            } else {
                                "Shell exit=${res.exitCode}: swiped and waited ${DELAY_SWIPE_MS}ms."
                            }
                        }
                        lowerCmd.contains("input text") -> {
                            delay(DELAY_TYPE_MS)
                            "Shell exit=${res.exitCode}: typed text (${DELAY_TYPE_MS}ms)."
                        }
                        lowerCmd.contains("input tap") ||
                            lowerCmd.contains("input keyevent") -> {
                            delay(DELAY_LAUNCH_OR_NEW_SCREEN_MS)
                            if (captureSnapshot) {
                                val screen = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                                "Shell exit=${res.exitCode}: ${res.output.ifEmpty { "(ok)" }}\n[UPDATED SCREEN SNAPSHOT]\n$screen"
                            } else {
                                "Shell exit=${res.exitCode}: ${res.output.ifEmpty { "(no output)" }}"
                            }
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
                    TelemetryBus.logInfo("ACTION", "Launched $safePkg; waiting ${DELAY_LAUNCH_OR_NEW_SCREEN_MS}ms")
                    voiceFeedbackManager?.speakStatus("Launching $spokenApp.")
                    delay(DELAY_LAUNCH_OR_NEW_SCREEN_MS)
                    if (captureSnapshot) {
                        val freshSnapshot = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                        "Launched $safePkg via Shizuku and waited ${DELAY_LAUNCH_OR_NEW_SCREEN_MS}ms. Do NOT press HOME or re-launch $safePkg.\n[UPDATED SCREEN SNAPSHOT]\n$freshSnapshot"
                    } else {
                        "Launched $safePkg and waited ${DELAY_LAUNCH_OR_NEW_SCREEN_MS}ms."
                    }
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
                    delay(DELAY_TYPE_MS)
                    if (captureSnapshot) {
                        val fresh = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                        "Injected text and waited ${DELAY_TYPE_MS}ms.\n[UPDATED SCREEN SNAPSHOT]\n$fresh"
                    } else {
                        "Injected text into focused input field (${DELAY_TYPE_MS}ms)."
                    }
                } else {
                    val escaped = text.replace("\"", "\\\"").replace(" ", "%s")
                    val cmd = "input text \"$escaped\""
                    TelemetryBus.logAction("ACTION", "Executing command: $cmd")
                    val fallback = shizukuManager.executeCommand(cmd)
                    if (fallback.success) {
                        voiceFeedbackManager?.speakStatus("Text entered.")
                        delay(DELAY_TYPE_MS)
                        if (captureSnapshot) {
                            val fresh = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                            "Injected text via Shizuku fallback and waited ${DELAY_TYPE_MS}ms.\n[UPDATED SCREEN SNAPSHOT]\n$fresh"
                        } else {
                            "Injected text via Shizuku input fallback (${DELAY_TYPE_MS}ms)."
                        }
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
                    val waitMs = if (payload.opensNewScreen != true && nextActionName == "type_text") {
                        DELAY_TYPE_MS
                    } else {
                        DELAY_LAUNCH_OR_NEW_SCREEN_MS
                    }
                    voiceFeedbackManager?.speakStatus("Selected $text.")
                    delay(waitMs)
                    if (captureSnapshot) {
                        val fresh = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                        "Clicked node \"$text\" and waited ${waitMs}ms.\n[UPDATED SCREEN SNAPSHOT]\n$fresh"
                    } else {
                        "Clicked node \"$text\" and waited ${waitMs}ms."
                    }
                } else {
                    "No clickable UI node matching \"$text\" found."
                }
            }

            "press_back" -> {
                TelemetryBus.logAction("ACTION", "Executing press_back")
                if (EntityAccessibilityService.performBack()) {
                    voiceFeedbackManager?.speakStatus("Navigating back.")
                    delay(DELAY_LAUNCH_OR_NEW_SCREEN_MS)
                    if (captureSnapshot) {
                        val fresh = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                        "Executed BACK and waited ${DELAY_LAUNCH_OR_NEW_SCREEN_MS}ms.\n[UPDATED SCREEN SNAPSHOT]\n$fresh"
                    } else {
                        "Executed BACK and waited ${DELAY_LAUNCH_OR_NEW_SCREEN_MS}ms."
                    }
                } else {
                    val cmd = "input keyevent 4"
                    TelemetryBus.logAction("ACTION", "Executing command: $cmd")
                    val res = shizukuManager.executeCommand(cmd)
                    if (res.success) {
                        voiceFeedbackManager?.speakStatus("Navigating back.")
                        delay(DELAY_LAUNCH_OR_NEW_SCREEN_MS)
                        "Executed BACK via Shizuku and waited ${DELAY_LAUNCH_OR_NEW_SCREEN_MS}ms."
                    } else {
                        "BACK failed: ${res.output}"
                    }
                }
            }

            "press_home" -> {
                TelemetryBus.logAction("ACTION", "Executing press_home")
                if (EntityAccessibilityService.performHome()) {
                    voiceFeedbackManager?.speakStatus("Returning home.")
                    delay(DELAY_LAUNCH_OR_NEW_SCREEN_MS)
                    if (captureSnapshot) {
                        val fresh = EntityAccessibilityService.refreshScreenSnapshot().take(1500)
                        "Executed HOME and waited ${DELAY_LAUNCH_OR_NEW_SCREEN_MS}ms.\n[UPDATED SCREEN SNAPSHOT]\n$fresh"
                    } else {
                        "Executed HOME and waited ${DELAY_LAUNCH_OR_NEW_SCREEN_MS}ms."
                    }
                } else {
                    val cmd = "input keyevent 3"
                    TelemetryBus.logAction("ACTION", "Executing command: $cmd")
                    val res = shizukuManager.executeCommand(cmd)
                    if (res.success) {
                        voiceFeedbackManager?.speakStatus("Returning home.")
                        delay(DELAY_LAUNCH_OR_NEW_SCREEN_MS)
                        "Executed HOME via Shizuku and waited ${DELAY_LAUNCH_OR_NEW_SCREEN_MS}ms."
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
        val candidates = findInlineActionJsonBlocks(aiResponseText)
        for (rawJson in candidates) {
            results.add(executeJson(rawJson))
        }
        return results
    }

    private fun findInlineActionJsonBlocks(text: String): List<String> {
        val blocks = mutableListOf<String>()
        var objDepth = 0
        var arrDepth = 0
        var startIndex = -1
        var rootChar = '\u0000'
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

            if (startIndex == -1) {
                if (ch == '[' || ch == '{') {
                    startIndex = i
                    rootChar = ch
                    if (ch == '[') arrDepth = 1 else objDepth = 1
                }
            } else {
                when (ch) {
                    '[' -> arrDepth++
                    ']' -> if (arrDepth > 0) arrDepth--
                    '{' -> objDepth++
                    '}' -> if (objDepth > 0) objDepth--
                }

                val closed = if (rootChar == '[') {
                    arrDepth == 0 && objDepth == 0
                } else {
                    objDepth == 0 && arrDepth == 0
                }
                if (closed) {
                    val candidate = text.substring(startIndex, i + 1)
                    if (candidate.contains("\"action\"")) {
                        blocks.add(candidate)
                    }
                    startIndex = -1
                    rootChar = '\u0000'
                }
            }
        }
        return blocks
    }

    companion object {
        private const val ACTION_TIMEOUT_MS = 15_000L
        private const val BATCH_STEP_TIMEOUT_BUDGET_MS = 8_000L
        private const val DELAY_LAUNCH_OR_NEW_SCREEN_MS = 1_500L
        private const val DELAY_SWIPE_MS = 500L
        private const val DELAY_TYPE_MS = 300L

        private fun formatPackageNameForSpeech(packageName: String): String {
            val parts = packageName.split('.').filter {
                it.isNotBlank() && it !in setOf("com", "org", "net", "android", "google", "app")
            }
            return parts.lastOrNull()?.replace('_', ' ') ?: packageName
        }
    }
}
