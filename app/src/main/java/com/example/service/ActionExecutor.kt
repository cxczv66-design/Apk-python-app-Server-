package com.example.service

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
    private val shizukuManager: ShizukuManager
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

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
        return try {
            when (payload.action.lowercase()) {
                "shizuku_tap", "tap" -> {
                    val x = payload.x ?: return "Missing x coordinate for shizuku_tap"
                    val y = payload.y ?: return "Missing y coordinate for shizuku_tap"
                    val res = shizukuManager.executeCommand("input tap $x $y")
                    if (res.success) "Tapped ($x, $y) via Shizuku."
                    else "Tap failed (${res.exitCode}): ${res.output}"
                }

                "shizuku_swipe", "swipe" -> {
                    val x1 = payload.x1 ?: return "Missing x1 for shizuku_swipe"
                    val y1 = payload.y1 ?: return "Missing y1 for shizuku_swipe"
                    val x2 = payload.x2 ?: return "Missing x2 for shizuku_swipe"
                    val y2 = payload.y2 ?: return "Missing y2 for shizuku_swipe"
                    val dur = (payload.durationMs ?: 300).coerceIn(50, 3000)
                    val res = shizukuManager.executeCommand("input swipe $x1 $y1 $x2 $y2 $dur")
                    if (res.success) "Swiped ($x1,$y1)->($x2,$y2) in ${dur}ms."
                    else "Swipe failed (${res.exitCode}): ${res.output}"
                }

                "shizuku_shell", "shell" -> {
                    val cmd = payload.command?.trim().orEmpty()
                    if (cmd.isEmpty()) return "Missing command for shizuku_shell"
                    val res = shizukuManager.executeCommand(cmd)
                    "Shell exit=${res.exitCode}: ${res.output.ifEmpty { "(no output)" }}"
                }

                "launch_app" -> {
                    val pkg = (payload.packageName ?: payload.altPackageName)?.trim().orEmpty()
                    if (pkg.isEmpty()) return "Missing package for launch_app"
                    val safePkg = pkg.replace(Regex("[^A-Za-z0-9._]"), "")
                    val res = shizukuManager.executeCommand(
                        "monkey -p $safePkg -c android.intent.category.LAUNCHER 1"
                    )
                    if (res.success) "Launched $safePkg via Shizuku."
                    else "Launch failed (${res.exitCode}): ${res.output}"
                }

                "type_text" -> {
                    val text = payload.text ?: return "Missing text for type_text"
                    val injected = EntityAccessibilityService.injectText(text)
                    if (injected) {
                        "Injected text into focused input field."
                    } else {
                        val escaped = text.replace("\"", "\\\"").replace(" ", "%s")
                        val fallback = shizukuManager.executeCommand("input text \"$escaped\"")
                        if (fallback.success) {
                            "Injected text via Shizuku input fallback."
                        } else {
                            "Failed to inject text via Accessibility or Shizuku: ${fallback.output}"
                        }
                    }
                }

                "click_text" -> {
                    val text = payload.text?.trim().orEmpty()
                    if (text.isEmpty()) return "Missing text for click_text"
                    val ok = EntityAccessibilityService.clickByText(text)
                    if (ok) "Clicked node \"$text\" via Accessibility."
                    else "No clickable UI node matching \"$text\" found."
                }

                "press_back" -> {
                    if (EntityAccessibilityService.performBack()) {
                        "Executed BACK via Accessibility."
                    } else {
                        val res = shizukuManager.executeCommand("input keyevent 4")
                        if (res.success) "Executed BACK via Shizuku."
                        else "BACK failed: ${res.output}"
                    }
                }

                "press_home" -> {
                    if (EntityAccessibilityService.performHome()) {
                        "Executed HOME via Accessibility."
                    } else {
                        val res = shizukuManager.executeCommand("input keyevent 3")
                        if (res.success) "Executed HOME via Shizuku."
                        else "HOME failed: ${res.output}"
                    }
                }

                "read_screen" -> {
                    EntityAccessibilityService.refreshScreenSnapshot()
                }

                else -> "Unsupported action: ${payload.action}"
            }
        } catch (e: Exception) {
            val err = "Action execution failed: ${e.message}"
            TelemetryBus.logError("ACTION", err)
            err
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
}
