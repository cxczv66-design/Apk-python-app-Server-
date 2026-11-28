package com.example.services

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityNodeInfo
import com.example.utils.TelemetryBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.security.MessageDigest
import kotlin.math.abs

class ScreenReader {

    val isConnected: StateFlow<Boolean>
        get() = _isConnected.asStateFlow()

    val screenTextFlow: SharedFlow<String>
        get() = _screenTextFlow.asSharedFlow()

    val latestScreenText: StateFlow<String>
        get() = _latestScreenText.asStateFlow()

    fun refreshSnapshot(forceEmit: Boolean = false): String {
        return refreshScreenSnapshot(forceEmit = forceEmit)
    }

    fun injectText(text: String): Boolean = Companion.injectText(text)

    suspend fun copyTextToClipboard(context: Context?, text: String): Boolean =
        Companion.copyTextToClipboard(context, text)

    suspend fun focusAndPasteFromClipboard(context: Context?, text: String): Boolean =
        Companion.focusAndPasteFromClipboard(context, text)

    fun findChatInputBounds(): Pair<Int, Int>? = Companion.findChatInputBounds()

    fun clickSendButton(): Boolean = Companion.clickSendButton()

    fun clickByText(text: String): Boolean = Companion.clickByText(text)

    fun performBack(): Boolean = Companion.performBack()

    fun performHome(): Boolean = Companion.performHome()

    fun computeMd5(snapshot: String): String = computeScreenMd5(snapshot)

    fun hasHashChanged(previousMd5: String?, currentSnapshot: String): Boolean =
        hasScreenHashChanged(previousMd5, currentSnapshot)

    fun isAccessibilityEnabledInSettings(context: Context): Boolean =
        isAccessibilityServiceEnabledInSettings(context)

    companion object {
        private const val MAX_TREE_DEPTH = 16
        private const val MAX_NODES = 120
        const val SIGNIFICANT_CHANGE_THRESHOLD = 0.05

        @Volatile
        private var serviceRef: WeakReference<AccessibilityService>? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnectedFlow: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _screenTextFlow = MutableSharedFlow<String>(
            replay = 1,
            extraBufferCapacity = 16,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        val screenTextSharedFlow: SharedFlow<String> = _screenTextFlow.asSharedFlow()

        private val _latestScreenText = MutableStateFlow("")
        val latestScreenTextFlow: StateFlow<String> = _latestScreenText.asStateFlow()

        internal fun attachService(service: AccessibilityService) {
            serviceRef = WeakReference(service)
            _isConnected.value = true
            TelemetryBus.logInfo("ACCESS", "ScreenReader bound to EntityAccessibilityService")
            captureAndEmitFromService(service, forceEmit = false)
        }

        internal fun detachService(service: AccessibilityService) {
            if (serviceRef?.get() === service) {
                serviceRef = null
            }
            _isConnected.value = false
            TelemetryBus.logWarn("ACCESS", "ScreenReader unbound from EntityAccessibilityService")
        }

        internal fun captureAndEmitFromService(
            service: AccessibilityService,
            forceEmit: Boolean = false
        ): String {
            val root = try {
                service.rootInActiveWindow
            } catch (e: Exception) {
                TelemetryBus.logError("ACCESS", "Failed to access root window: ${e.message}")
                null
            } ?: return _latestScreenText.value

            val builder = StringBuilder()
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg.isNotEmpty()) {
                builder.appendLine("ACTIVE_PACKAGE: $pkg")
            }

            val count = intArrayOf(0)
            collectNodeDescriptions(root, depth = 0, nodeCounter = count, out = builder)

            val snapshot = builder.toString().trim()
            if (snapshot.isEmpty()) {
                return _latestScreenText.value
            }

            val previous = _latestScreenText.value
            if (!forceEmit && previous.isNotEmpty() && !hasSignificantScreenChange(previous, snapshot)) {
                return previous
            }

            _latestScreenText.value = snapshot
            _screenTextFlow.tryEmit(snapshot)
            return snapshot
        }

        private fun collectNodeDescriptions(
            node: AccessibilityNodeInfo?,
            depth: Int,
            nodeCounter: IntArray,
            out: StringBuilder
        ) {
            if (node == null || depth > MAX_TREE_DEPTH || nodeCounter[0] >= MAX_NODES) return
            nodeCounter[0]++

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val isClickable = node.isClickable
            val isEditable = node.isEditable

            if (text.isNotEmpty() || desc.isNotEmpty() || isEditable || isClickable) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val centerX = rect.centerX()
                val centerY = rect.centerY()

                val label = buildString {
                    if (text.isNotEmpty()) append(text)
                    if (desc.isNotEmpty() && desc != text) {
                        if (isNotEmpty()) append(" | ")
                        append(desc)
                    }
                }

                if (label.isNotEmpty() || isEditable) {
                    val flags = buildList {
                        if (isEditable) add("EDIT")
                        if (isClickable) add("TAP")
                        if (node.isFocused) add("FOCUSED")
                    }.joinToString(",")
                    val tag = if (flags.isNotEmpty()) "[$flags]" else ""
                    out.appendLine("$tag \"$label\" @($centerX,$centerY)")
                }
            }

            for (i in 0 until node.childCount) {
                if (nodeCounter[0] >= MAX_NODES) break
                val child = node.getChild(i)
                collectNodeDescriptions(child, depth + 1, nodeCounter, out)
            }
        }

        fun calculateScreenDifferenceRatio(previous: String, current: String): Double {
            if (previous == current) return 0.0
            if (previous.isBlank() || current.isBlank()) return 1.0

            val prevLines = previous.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val currLines = current.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val maxLineCount = maxOf(prevLines.size, currLines.size).coerceAtLeast(1)

            val prevCounts = HashMap<String, Int>(prevLines.size)
            for (line in prevLines) {
                prevCounts[line] = (prevCounts[line] ?: 0) + 1
            }

            var matchedLines = 0
            for (line in currLines) {
                val remaining = prevCounts[line] ?: 0
                if (remaining > 0) {
                    matchedLines++
                    prevCounts[line] = remaining - 1
                }
            }

            val lineDiffRatio = 1.0 - (matchedLines.toDouble() / maxLineCount.toDouble())
            if (maxLineCount >= 4) {
                return lineDiffRatio
            }

            val maxLen = maxOf(previous.length, current.length).coerceAtLeast(1)
            var mismatches = abs(previous.length - current.length)
            val minLen = minOf(previous.length, current.length)
            for (i in 0 until minLen) {
                if (previous[i] != current[i]) mismatches++
            }
            val charDiffRatio = mismatches.toDouble() / maxLen.toDouble()
            return maxOf(lineDiffRatio, charDiffRatio)
        }

        fun hasSignificantScreenChange(
            previous: String,
            current: String,
            minDiffRatio: Double = SIGNIFICANT_CHANGE_THRESHOLD
        ): Boolean {
            return calculateScreenDifferenceRatio(previous, current) > minDiffRatio
        }

        fun computeScreenMd5(snapshot: String): String {
            val normalized = snapshot.trim()
            if (normalized.isEmpty()) return ""
            val digest = MessageDigest.getInstance("MD5").digest(normalized.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                sb.append(String.format("%02x", b))
            }
            return sb.toString()
        }

        fun hasScreenHashChanged(previousMd5: String?, currentSnapshot: String): Boolean {
            if (previousMd5.isNullOrBlank()) return true
            val currentMd5 = computeScreenMd5(currentSnapshot)
            return currentMd5.isNotEmpty() && currentMd5 != previousMd5
        }

        suspend fun copyTextToClipboard(context: Context?, text: String): Boolean {
            if (context == null || text.isEmpty()) return false
            val writeClip: () -> Boolean = {
                try {
                    val clipboard = context.applicationContext
                        .getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    if (clipboard != null) {
                        val clip = ClipData.newPlainText("Hive Mind Reply", text)
                        clipboard.setPrimaryClip(clip)
                        TelemetryBus.logInfo("ACCESS", "Copied reply (${text.length} chars) to Clipboard")
                        true
                    } else {
                        TelemetryBus.logWarn("ACCESS", "ClipboardManager unavailable")
                        false
                    }
                } catch (e: Exception) {
                    TelemetryBus.logError("ACCESS", "Clipboard copy failed: ${e.message ?: e::class.java.simpleName}")
                    false
                }
            }

            return if (Looper.myLooper() == Looper.getMainLooper()) {
                writeClip()
            } else {
                try {
                    withContext(Dispatchers.Main.immediate) {
                        writeClip()
                    }
                } catch (_: Exception) {
                    writeClip()
                }
            }
        }

        suspend fun focusAndPasteFromClipboard(context: Context?, text: String): Boolean {
            if (context != null) {
                copyTextToClipboard(context, text)
            }

            val service = serviceRef?.get()
            if (service == null) {
                TelemetryBus.logError("ACCESS", "[ERR] Failed to inject text. Check Accessibility permissions.")
                return false
            }
            val root = try {
                service.rootInActiveWindow
            } catch (e: Exception) {
                TelemetryBus.logError("ACCESS", "Cannot inspect active window: ${e.message}")
                null
            }
            if (root == null) {
                TelemetryBus.logError("ACCESS", "[ERR] Failed to inject text. Check Accessibility permissions.")
                return false
            }

            val targetNode = findChatInputNode(root)
            if (targetNode == null) {
                TelemetryBus.logWarn("ACCESS", "No chat EditText input field found on screen")
                return false
            }

            // Focus (and click if not yet focused) then paste via Accessibility
            val focused = if (targetNode.isFocused) {
                true
            } else {
                targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS) ||
                    targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            if (!focused && targetNode.isClickable) {
                targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }

            val pasted = targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            if (pasted) {
                TelemetryBus.logAction("ACCESS", "Pasted reply (${text.length} chars) via ACTION_PASTE")
                return true
            }

            // Secondary Accessibility fallback supporting full Unicode/Arabic text
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val setOk = targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (setOk) {
                TelemetryBus.logAction("ACCESS", "Injected reply (${text.length} chars) via ACTION_SET_TEXT")
            } else {
                TelemetryBus.logWarn("ACCESS", "ACTION_PASTE and ACTION_SET_TEXT both declined by input node")
            }
            return setOk
        }

        fun findChatInputBounds(): Pair<Int, Int>? {
            val root = try {
                serviceRef?.get()?.rootInActiveWindow
            } catch (_: Exception) {
                null
            } ?: return null
            val node = findChatInputNode(root) ?: return null
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.isEmpty) return null
            return rect.centerX() to rect.centerY()
        }

        fun injectText(text: String): Boolean {
            val service = serviceRef?.get()
            if (service == null) {
                TelemetryBus.logError("ACCESS", "AccessibilityService not active; cannot inject text")
                return false
            }
            val root = service.rootInActiveWindow
            if (root == null) {
                TelemetryBus.logError("ACCESS", "Cannot inject text: no active window")
                return false
            }

            val targetNode = findChatInputNode(root)

            if (targetNode == null) {
                TelemetryBus.logWarn("ACCESS", "No focused or editable input field found on screen")
                return false
            }

            if (!targetNode.isFocused) {
                targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            }

            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val ok = targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (ok) {
                TelemetryBus.logAction("ACCESS", "Injected text (${text.length} chars) into active field")
            } else {
                TelemetryBus.logError("ACCESS", "ACTION_SET_TEXT rejected by target node")
            }
            return ok
        }

        private fun findChatInputNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null && focused.isEnabled &&
                (focused.isEditable || focused.className?.toString()?.contains("EditText", ignoreCase = true) == true)
            ) {
                return focused
            }

            val candidates = mutableListOf<AccessibilityNodeInfo>()
            collectEditableNodes(root, depth = 0, out = candidates)
            if (candidates.isEmpty()) return null

            // Prefer messaging compose fields (e.g., WhatsApp's :id/entry) or the bottom-most EditText
            return candidates.maxWithOrNull(
                compareBy<AccessibilityNodeInfo> { node ->
                    val viewId = node.viewIdResourceName?.lowercase().orEmpty()
                    when {
                        viewId.contains("entry") || viewId.contains("message") || viewId.contains("chat_input") -> 2
                        node.className?.toString()?.contains("EditText", ignoreCase = true) == true -> 1
                        else -> 0
                    }
                }.thenBy { node ->
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    r.bottom
                }
            )
        }

        private fun collectEditableNodes(
            node: AccessibilityNodeInfo?,
            depth: Int,
            out: MutableList<AccessibilityNodeInfo>
        ) {
            if (node == null || depth > MAX_TREE_DEPTH || out.size >= 24) return
            val isEditText = node.className?.toString()?.contains("EditText", ignoreCase = true) == true
            if (node.isEnabled && (node.isEditable || isEditText)) {
                out.add(node)
            }
            for (i in 0 until node.childCount) {
                collectEditableNodes(node.getChild(i), depth + 1, out)
            }
        }

        fun clickSendButton(): Boolean {
            if (clickByText("Send") || clickByText("إرسال")) {
                return true
            }
            val root = try {
                serviceRef?.get()?.rootInActiveWindow
            } catch (_: Exception) {
                null
            } ?: return false

            val sendNode = findSendButtonNode(root, depth = 0) ?: return false
            val clicked = sendNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (clicked) {
                TelemetryBus.logAction("ACCESS", "Clicked Send button via Accessibility node")
            }
            return clicked
        }

        private fun findSendButtonNode(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || depth > MAX_TREE_DEPTH) return null
            val viewId = node.viewIdResourceName?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            val text = node.text?.toString()?.trim()?.lowercase().orEmpty()

            val matchesSend = desc == "send" ||
                desc == "إرسال" ||
                text == "send" ||
                text == "إرسال" ||
                viewId.endsWith(":id/send") ||
                viewId.contains("send_button") ||
                viewId.contains("send_btn")

            if (matchesSend && node.isEnabled) {
                var clickable: AccessibilityNodeInfo? = node
                var hops = 0
                while (clickable != null && hops < 4) {
                    if (clickable.isClickable) return clickable
                    clickable = clickable.parent
                    hops++
                }
            }

            for (i in 0 until node.childCount) {
                val found = findSendButtonNode(node.getChild(i), depth + 1)
                if (found != null) return found
            }
            return null
        }

        fun clickByText(targetText: String): Boolean {
            val root = serviceRef?.get()?.rootInActiveWindow ?: return false
            val matches = root.findAccessibilityNodeInfosByText(targetText)
            for (match in matches) {
                var current: AccessibilityNodeInfo? = match
                var hops = 0
                while (current != null && hops < 5) {
                    if (current.isClickable) {
                        val clicked = current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        if (clicked) {
                            TelemetryBus.logAction("ACCESS", "Clicked UI node matching \"$targetText\"")
                            return true
                        }
                    }
                    current = current.parent
                    hops++
                }
            }
            TelemetryBus.logWarn("ACCESS", "No clickable node found matching \"$targetText\"")
            return false
        }

        fun performBack(): Boolean {
            val service = serviceRef?.get() ?: return false
            val ok = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            if (ok) TelemetryBus.logAction("ACCESS", "Global BACK executed")
            return ok
        }

        fun performHome(): Boolean {
            val service = serviceRef?.get() ?: return false
            val ok = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            if (ok) TelemetryBus.logAction("ACCESS", "Global HOME executed")
            return ok
        }

        fun refreshScreenSnapshot(forceEmit: Boolean = false): String {
            return serviceRef?.get()?.let { captureAndEmitFromService(it, forceEmit = forceEmit) }
                ?: _latestScreenText.value.ifEmpty { "AccessibilityService not connected." }
        }

        fun isAccessibilityServiceEnabledInSettings(context: Context): Boolean {
            val expectedComponent = ComponentName(context, EntityAccessibilityService::class.java)
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false

            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabledServices)
            while (splitter.hasNext()) {
                val componentName = ComponentName.unflattenFromString(splitter.next())
                if (componentName == expectedComponent) {
                    return true
                }
            }
            return false
        }
    }
}
