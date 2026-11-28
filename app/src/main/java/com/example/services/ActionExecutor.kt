package com.example.services

import android.content.Context
import com.example.domain.models.DeviceActionPayload
import com.example.utils.TelemetryBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

class ActionExecutor(
    private val shizukuManager: ShizukuManager,
    private val screenReader: ScreenReader = ScreenReader(),
    private val voiceFeedbackManager: VoiceFeedbackManager? = null,
    private val appContext: Context? = null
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

        val explicitWaitBudgetMs = payloads.sumOf { (it.ms ?: it.durationMs?.toLong() ?: 0L).coerceIn(0L, 30_000L) }
        val batchTimeoutMs = maxOf(
            ACTION_TIMEOUT_MS,
            payloads.size * BATCH_STEP_TIMEOUT_BUDGET_MS + explicitWaitBudgetMs
        )
        TelemetryBus.logAction("ACTION", "Queuing chained batch of ${payloads.size} sequential actions")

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

        val extraWaitMs = (payload.ms ?: payload.durationMs?.toLong() ?: 0L).coerceIn(0L, 30_000L)
        val timeoutMs = maxOf(ACTION_TIMEOUT_MS, extraWaitMs + 5_000L)

        val deferred = actionScope.async {
            withTimeout(timeoutMs) {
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
            val msg = "Device action '$actionName' timed out after ${timeoutMs}ms."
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
            "wait", "delay" -> {
                val waitMs = (payload.ms ?: payload.durationMs?.toLong() ?: DEFAULT_WAIT_MS)
                    .coerceIn(0L, 30_000L)
                TelemetryBus.logInfo("ACTION", "Chained wait step: sleeping ${waitMs}ms")
                delay(waitMs)
                if (captureSnapshot) {
                    val fresh = screenReader.refreshSnapshot().take(1500)
                    "Waited ${waitMs}ms.\n[UPDATED SCREEN SNAPSHOT]\n$fresh"
                } else {
                    "Waited ${waitMs}ms."
                }
            }

            "shizuku_tap", "tap" -> {
                val x = payload.x ?: return "Missing x coordinate for shizuku_tap"
                val y = payload.y ?: return "Missing y coordinate for shizuku_tap"
                val cmd = "input tap $x $y"
                TelemetryBus.logAction("ACTION", "Executing command: $cmd")
                val res = shizukuManager.executeCommand(cmd)
                if (res.success) {
                    val waitMs = when {
                        nextActionName == "wait" || nextActionName == "delay" -> 0L
                        payload.opensNewScreen != true && nextActionName == "type_text" -> DELAY_TYPE_MS
                        else -> DELAY_LAUNCH_OR_NEW_SCREEN_MS
                    }
                    if (waitMs > 0L) {
                        TelemetryBus.logInfo("ACTION", "Tap sent; dynamic delay ${waitMs}ms")
                        delay(waitMs)
                    }
                    if (captureSnapshot) {
                        val fresh = screenReader.refreshSnapshot().take(1500)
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
                    val postDelay = if (nextActionName == "wait" || nextActionName == "delay") 0L else DELAY_SWIPE_MS
                    if (postDelay > 0L) {
                        TelemetryBus.logInfo("ACTION", "Swipe sent; waiting ${postDelay}ms for scroll")
                        delay(postDelay)
                    }
                    voiceFeedbackManager?.speakStatus("Swiped screen.")
                    if (captureSnapshot) {
                        val freshSnapshot = screenReader.refreshSnapshot().take(1500)
                        "Swiped ($x1,$y1)->($x2,$y2) in ${dur}ms and waited ${postDelay}ms.\n[UPDATED SCREEN SNAPSHOT]\n$freshSnapshot"
                    } else {
                        "Swiped ($x1,$y1)->($x2,$y2) and waited ${postDelay}ms."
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
                                val screen = screenReader.refreshSnapshot().take(1500)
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
                                val screen = screenReader.refreshSnapshot().take(1500)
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
                                val screen = screenReader.refreshSnapshot().take(1500)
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
                        val freshSnapshot = screenReader.refreshSnapshot().take(1500)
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
                TelemetryBus.logAction("ACTION", "Executing type_text (${text.length} chars) via Clipboard/Accessibility")
                val injected = screenReader.focusAndPasteFromClipboard(appContext, text)
                if (injected) {
                    voiceFeedbackManager?.speakStatus("Text entered.")
                    delay(DELAY_TYPE_MS)
                    if (captureSnapshot) {
                        val fresh = screenReader.refreshSnapshot().take(1500)
                        "Injected text via Accessibility and waited ${DELAY_TYPE_MS}ms.\n[UPDATED SCREEN SNAPSHOT]\n$fresh"
                    } else {
                        "Injected text into focused input field (${DELAY_TYPE_MS}ms)."
                    }
                } else {
                    val pastedViaShizuku = tryShizukuClipboardPasteFallback(text)
                    if (pastedViaShizuku) {
                        voiceFeedbackManager?.speakStatus("Text entered.")
                        delay(DELAY_TYPE_MS)
                        if (captureSnapshot) {
                            val fresh = screenReader.refreshSnapshot().take(1500)
                            "Pasted clipboard text via Shizuku fallback and waited ${DELAY_TYPE_MS}ms.\n[UPDATED SCREEN SNAPSHOT]\n$fresh"
                        } else {
                            "Pasted clipboard text via Shizuku fallback (${DELAY_TYPE_MS}ms)."
                        }
                    } else {
                        val err = "Failed to inject text. Check Accessibility permissions."
                        TelemetryBus.logError("ACTION", "[ERR] $err")
                        err
                    }
                }
            }

            "click_text" -> {
                val text = payload.text?.trim().orEmpty()
                if (text.isEmpty()) return "Missing text for click_text"
                TelemetryBus.logAction("ACTION", "Executing click_text: \"$text\"")
                val ok = screenReader.clickByText(text)
                if (ok) {
                    val waitMs = when {
                        nextActionName == "wait" || nextActionName == "delay" -> 0L
                        payload.opensNewScreen != true && nextActionName == "type_text" -> DELAY_TYPE_MS
                        else -> DELAY_LAUNCH_OR_NEW_SCREEN_MS
                    }
                    voiceFeedbackManager?.speakStatus("Selected $text.")
                    if (waitMs > 0L) delay(waitMs)
                    if (captureSnapshot) {
                        val fresh = screenReader.refreshSnapshot().take(1500)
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
                if (screenReader.performBack()) {
                    voiceFeedbackManager?.speakStatus("Navigating back.")
                    delay(DELAY_LAUNCH_OR_NEW_SCREEN_MS)
                    if (captureSnapshot) {
                        val fresh = screenReader.refreshSnapshot().take(1500)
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
                if (screenReader.performHome()) {
                    voiceFeedbackManager?.speakStatus("Returning home.")
                    delay(DELAY_LAUNCH_OR_NEW_SCREEN_MS)
                    if (captureSnapshot) {
                        val fresh = screenReader.refreshSnapshot().take(1500)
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
                screenReader.refreshSnapshot()
            }

            else -> "Unsupported action: ${payload.action}"
        }
    }

    private suspend fun tryShizukuClipboardPasteFallback(text: String): Boolean {
        val copied = screenReader.copyTextToClipboard(appContext, text)
        if (!copied) return false

        val bounds = screenReader.findChatInputBounds()
        if (bounds != null) {
            val (cx, cy) = bounds
            val tapRes = shizukuManager.executeCommand("input tap $cx $cy")
            if (tapRes.success) {
                delay(250L)
                val keyPasteRes = shizukuManager.executeCommand("input keyevent $KEYCODE_PASTE")
                if (keyPasteRes.success) {
                    return true
                }
            }

            // Long-press the input field to bring up the system Paste menu, then click Paste/لصق
            val longPressRes = shizukuManager.executeCommand("input swipe $cx $cy $cx $cy 800")
            if (longPressRes.success) {
                delay(450L)
                if (screenReader.clickByText("Paste") || screenReader.clickByText("لصق")) {
                    return true
                }
            }
        }

        // Only allow KEYCODE_PASTE blind fallback when Accessibility is already active or focused
        if (screenReader.isConnected.value) {
            val keyPasteRes = shizukuManager.executeCommand("input keyevent $KEYCODE_PASTE")
            if (keyPasteRes.success) {
                return true
            }
        }
        return false
    }

    suspend fun sendReplyViaShizuku(
        appPackage: String,
        sender: String,
        replyText: String
    ): Pair<Boolean, String> {
        val safePkg = appPackage.replace(Regex("[^A-Za-z0-9._]"), "")
        val cleanReply = replyText.trim()
        if (safePkg.isEmpty() || cleanReply.isEmpty()) {
            return false to "Missing package or reply text."
        }

        return try {
            TelemetryBus.logAction("TWIN", "Preparing reply to \"$sender\" on $safePkg (Clipboard + Accessibility)")

            // 1. Copy reply (supports Arabic/Unicode safely) to Android Clipboard first
            screenReader.copyTextToClipboard(appContext, cleanReply)

            // 2. Launch / bring the chat app to the foreground via Shizuku
            val launchCmd = "monkey -p $safePkg -c android.intent.category.LAUNCHER 1"
            val launchRes = shizukuManager.executeCommand(launchCmd)
            if (!launchRes.success) {
                val msg = "Failed to open $safePkg via Shizuku: ${launchRes.output}"
                TelemetryBus.logError("TWIN", "[ERR] $msg")
                return false to msg
            }
            delay(DELAY_LAUNCH_OR_NEW_SCREEN_MS)

            // 3. If not already inside the sender's chat thread, try clicking sender row via Accessibility
            if (sender.isNotBlank()) {
                val openedChat = screenReader.clickByText(sender)
                if (openedChat) {
                    delay(1_000L)
                }
            }

            // 4. Find chat EditText via Accessibility, perform ACTION_FOCUS then ACTION_PASTE (never shell `input text`)
            val injected = screenReader.focusAndPasteFromClipboard(appContext, cleanReply)
            val textReady = if (injected) {
                true
            } else {
                // 5. Fallback via Shizuku KEYCODE_PASTE (279) or long-press Paste menu if Accessibility paste failed
                tryShizukuClipboardPasteFallback(cleanReply)
            }

            if (!textReady) {
                val err = "Failed to inject text. Check Accessibility permissions."
                TelemetryBus.logError("TWIN", "[ERR] $err")
                return false to err
            }
            delay(DELAY_TYPE_MS)

            // 6. Find Send button via Accessibility ("Send" / "إرسال" / :id/send) and click, or Enter keyevent 66
            val clickedSend = screenReader.clickSendButton()
            val sendOk = if (clickedSend) {
                true
            } else {
                shizukuManager.executeCommand("input keyevent 66").success
            }

            if (sendOk) {
                voiceFeedbackManager?.speakStatus("Replied to $sender.")
                TelemetryBus.logAction("TWIN", "Reply dispatched to $sender on $safePkg")
                true to "Reply sent to $sender on $safePkg."
            } else {
                val err = "Text pasted but Send button was not found. Check Accessibility permissions."
                TelemetryBus.logError("TWIN", "[ERR] $err")
                false to err
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val err = "Failed to inject text. Check Accessibility permissions."
            TelemetryBus.logError("TWIN", "[ERR] $err (${e.message ?: e::class.java.simpleName})")
            false to err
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
        private const val DEFAULT_WAIT_MS = 500L
        private const val KEYCODE_PASTE = 279

        private fun formatPackageNameForSpeech(packageName: String): String {
            val parts = packageName.split('.').filter {
                it.isNotBlank() && it !in setOf("com", "org", "net", "android", "google", "app")
            }
            return parts.lastOrNull()?.replace('_', ' ') ?: packageName
        }
    }
}
