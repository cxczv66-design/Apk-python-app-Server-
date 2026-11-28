package com.example.domain.repositories

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.example.data.network.WebSearchEngine
import com.example.data.remote.ProtocolAutomation
import com.example.domain.models.GroqTool
import com.example.domain.models.GroqToolFunction
import com.example.services.ShizukuManager
import com.example.utils.TelemetryBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.Inflater

/**
 * Multi-Agent Skill Orchestrator defining high-level capabilities invocable by Groq via JSON:
 * - read_pdf
 * - manage_calendar
 * - system_control
 * - advanced_search
 * - send_direct_message
 */
class SkillManager(
    private val context: Context?,
    private val shizukuManager: ShizukuManager,
    private val webSearchEngine: WebSearchEngine,
    private val protocolAutomation: ProtocolAutomation? = null
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun isSkillName(name: String): Boolean = name in SUPPORTED_SKILL_NAMES

    suspend fun executeSkill(skillName: String, rawArgsJson: String): String =
        withContext(Dispatchers.IO) {
            val args = try {
                if (rawArgsJson.isBlank()) JsonObject(emptyMap())
                else json.parseToJsonElement(rawArgsJson).jsonObject
            } catch (e: Exception) {
                return@withContext "Invalid JSON arguments for skill '$skillName': ${e.message}"
            }

            when (skillName) {
                SKILL_READ_PDF -> {
                    val path = args["path"]?.jsonPrimitive?.content
                        ?: args["uri"]?.jsonPrimitive?.content.orEmpty()
                    val maxPages = args["max_pages"]?.jsonPrimitive?.intOrNull ?: 10
                    readPdf(path, maxPages)
                }

                SKILL_MANAGE_CALENDAR -> {
                    val operation = args["operation"]?.jsonPrimitive?.content.orEmpty()
                    val title = args["title"]?.jsonPrimitive?.content
                    val description = args["description"]?.jsonPrimitive?.content
                    val location = args["location"]?.jsonPrimitive?.content
                    val startMs = args["start_time_ms"]?.jsonPrimitive?.longOrNull
                    val endMs = args["end_time_ms"]?.jsonPrimitive?.longOrNull
                    val eventId = args["event_id"]?.jsonPrimitive?.longOrNull
                    val limit = args["limit"]?.jsonPrimitive?.intOrNull ?: 10
                    manageCalendar(
                        operation = operation,
                        title = title,
                        description = description,
                        location = location,
                        startTimeMs = startMs,
                        endTimeMs = endMs,
                        eventId = eventId,
                        limit = limit
                    )
                }

                SKILL_SYSTEM_CONTROL -> {
                    val setting = args["setting"]?.jsonPrimitive?.content.orEmpty()
                    val value = args["value"]?.jsonPrimitive?.content
                        ?: args["enabled"]?.jsonPrimitive?.content.orEmpty()
                    systemControl(setting, value)
                }

                SKILL_ADVANCED_SEARCH -> {
                    val query = args["query"]?.jsonPrimitive?.content.orEmpty()
                    val maxUrls = args["max_urls"]?.jsonPrimitive?.intOrNull ?: 3
                    advancedSearch(query, maxUrls)
                }

                SKILL_SEND_DIRECT_MESSAGE -> {
                    val platform = args["platform"]?.jsonPrimitive?.content.orEmpty()
                    val recipient = args["recipient_id"]?.jsonPrimitive?.content
                        ?: args["recipient"]?.jsonPrimitive?.content.orEmpty()
                    val message = args["message"]?.jsonPrimitive?.content.orEmpty()
                    sendDirectMessage(platform, recipient, message)
                }

                else -> "Unsupported skill: $skillName"
            }
        }

    suspend fun readPdf(pathOrUri: String, maxPages: Int = 10): String = withContext(Dispatchers.IO) {
        val target = pathOrUri.trim()
        if (target.isEmpty()) {
            return@withContext "read_pdf error: missing PDF file path or URI."
        }

        TelemetryBus.logAction("SKILL", "read_pdf(target=\"$target\")")
        return@withContext try {
            val bytes = loadPdfBytes(target)
                ?: return@withContext "read_pdf error: PDF file not found or unreadable at \"$target\"."

            val pageCount = countPdfPages(target, bytes)
            val extracted = extractTextFromPdfBytes(bytes)

            if (extracted.isBlank()) {
                return@withContext "PDF loaded ($pageCount page(s)), but no selectable text stream was found (it may be scanned/image-only)."
            }

            val normalizedLines = extracted.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val summaryPreview = normalizedLines.take(5).joinToString(" • ").take(450)
            val bodyExcerpt = normalizedLines.joinToString("\n").take(MAX_PDF_TEXT_CHARS)

            TelemetryBus.logInfo("SKILL", "read_pdf extracted ${bodyExcerpt.length} chars across $pageCount page(s)")
            buildString {
                appendLine("PDF Extraction Report ($target)")
                appendLine("Pages: ${if (pageCount > 0) pageCount else "Unknown"} (limit=${maxPages.coerceIn(1, 50)})")
                appendLine("Summary Highlights: $summaryPreview")
                appendLine("Extracted Content:")
                append(bodyExcerpt)
            }.trim()
        } catch (e: Exception) {
            val err = "read_pdf failed: ${e.message ?: e::class.java.simpleName}"
            TelemetryBus.logError("SKILL", err)
            err
        }
    }

    private fun loadPdfBytes(pathOrUri: String): ByteArray? {
        if (pathOrUri.startsWith("content://", ignoreCase = true) && context != null) {
            return context.contentResolver.openInputStream(Uri.parse(pathOrUri))?.use { it.readBytes() }
        }
        val file = File(pathOrUri.removePrefix("file://"))
        if (!file.exists() || !file.canRead()) return null
        return file.readBytes()
    }

    private fun countPdfPages(pathOrUri: String, bytes: ByteArray): Int {
        val isRobolectric = android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
        if (!isRobolectric && context != null && !pathOrUri.startsWith("content://")) {
            val file = File(pathOrUri.removePrefix("file://"))
            if (file.exists()) {
                try {
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        PdfRenderer(pfd).use { renderer ->
                            if (renderer.pageCount > 0) return renderer.pageCount
                        }
                    }
                } catch (_: Exception) {
                    // Fall back to stream tag scan when PdfRenderer is unavailable
                } catch (_: LinkageError) {
                    // Fall back when native/ART PdfRenderer bindings (e.g. FileDescriptor.getOwnerId$) are missing
                }
            }
        }
        val rawLatin = String(bytes, Charsets.ISO_8859_1)
        return Regex("""/Type\s*/Page(?![a-zA-Z])""").findAll(rawLatin).count().coerceAtLeast(1)
    }

    private fun extractTextFromPdfBytes(bytes: ByteArray): String {
        val raw = String(bytes, Charsets.ISO_8859_1)
        val collected = StringBuilder()

        // 1. Decompress FlateDecode content streams if present
        val streamRegex = Regex("""stream\r?\n(.*?)\r?\nendstream""", setOf(RegexOption.DOT_MATCHES_ALL))
        for (match in streamRegex.findAll(raw)) {
            val streamStartByte = match.groups[1]?.range?.first ?: continue
            val streamEndByte = match.groups[1]?.range?.last?.plus(1) ?: continue
            if (streamEndByte <= streamStartByte || streamEndByte > bytes.size) continue

            val headerStart = (match.range.first - 220).coerceAtLeast(0)
            val dictHeader = raw.substring(headerStart, match.range.first)
            val streamBytes = bytes.copyOfRange(streamStartByte, streamEndByte)

            val contentText = if (dictHeader.contains("FlateDecode")) {
                inflatePdfStream(streamBytes)?.let { String(it, Charsets.ISO_8859_1) } ?: ""
            } else {
                String(streamBytes, Charsets.ISO_8859_1)
            }

            if (contentText.contains("BT") || contentText.contains("Tj") || contentText.contains("TJ")) {
                appendPdfOperatorsText(contentText, collected)
            }
        }

        // 2. Fallback scan across raw PDF if no stream blocks matched
        if (collected.isBlank()) {
            appendPdfOperatorsText(raw, collected)
        }
        return collected.toString().trim()
    }

    private fun inflatePdfStream(compressed: ByteArray): ByteArray? {
        return try {
            val inflater = Inflater()
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(2048)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buffer, 0, count)
                }
            }
            inflater.end()
            out.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    private fun appendPdfOperatorsText(content: String, out: StringBuilder) {
        val tjRegex = Regex("""\(((?:\\.|[^\\()])*)\)\s*Tj""")
        for (m in tjRegex.findAll(content)) {
            val decoded = unescapePdfLiteral(m.groupValues[1])
            if (decoded.isNotBlank()) out.appendLine(decoded)
        }

        val tjArrayRegex = Regex("""\[(.*?)]\s*TJ""", setOf(RegexOption.DOT_MATCHES_ALL))
        val literalInArray = Regex("""\(((?:\\.|[^\\()])*)\)""")
        for (arrMatch in tjArrayRegex.findAll(content)) {
            val line = buildString {
                for (lit in literalInArray.findAll(arrMatch.groupValues[1])) {
                    append(unescapePdfLiteral(lit.groupValues[1]))
                }
            }.trim()
            if (line.isNotBlank()) out.appendLine(line)
        }
    }

    private fun unescapePdfLiteral(raw: String): String {
        return raw
            .replace("\\n", "\n")
            .replace("\\r", "")
            .replace("\\t", " ")
            .replace("\\(", "(")
            .replace("\\)", ")")
            .replace("\\\\", "\\")
            .trim()
    }

    suspend fun manageCalendar(
        operation: String,
        title: String? = null,
        description: String? = null,
        location: String? = null,
        startTimeMs: Long? = null,
        endTimeMs: Long? = null,
        eventId: Long? = null,
        limit: Int = 10
    ): String = withContext(Dispatchers.IO) {
        val ctx = context ?: return@withContext "manage_calendar error: Android Context unavailable."
        val op = operation.trim().lowercase()
        TelemetryBus.logAction("SKILL", "manage_calendar(operation=\"$op\")")

        val hasRead = ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED
        val hasWrite = ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

        if (op == "read" && !hasRead) {
            return@withContext "Calendar read permission (READ_CALENDAR) not granted. Grant Calendar permission in App Settings."
        }
        if ((op == "create" || op == "update") && (!hasWrite || !hasRead)) {
            return@withContext "Calendar write permission (WRITE_CALENDAR) not granted. Grant Calendar permission in App Settings."
        }

        return@withContext try {
            when (op) {
                "read", "list" -> readCalendarEvents(ctx, limit.coerceIn(1, 30))
                "create", "add" -> createCalendarEvent(ctx, title, description, location, startTimeMs, endTimeMs)
                "update", "edit" -> updateCalendarEvent(ctx, eventId, title, description, location, startTimeMs, endTimeMs)
                else -> "Unsupported calendar operation '$operation'. Use 'read', 'create', or 'update'."
            }
        } catch (e: SecurityException) {
            "Calendar permission denied: ${e.message}"
        } catch (e: Exception) {
            val err = "manage_calendar failed: ${e.message ?: e::class.java.simpleName}"
            TelemetryBus.logError("SKILL", err)
            err
        }
    }

    private fun readCalendarEvents(ctx: Context, limit: Int): String {
        val projection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND,
            CalendarContract.Events.EVENT_LOCATION
        )
        val now = System.currentTimeMillis() - 3_600_000L
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val lines = mutableListOf<String>()

        ctx.contentResolver.query(
            CalendarContract.Events.CONTENT_URI,
            projection,
            "${CalendarContract.Events.DTSTART} >= ?",
            arrayOf(now.toString()),
            "${CalendarContract.Events.DTSTART} ASC"
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events._ID)
            val titleIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.TITLE)
            val startIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.DTSTART)
            val endIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.DTEND)
            val locIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.EVENT_LOCATION)

            while (cursor.moveToNext() && lines.size < limit) {
                val id = cursor.getLong(idIdx)
                val eventTitle = cursor.getString(titleIdx) ?: "(Untitled)"
                val start = fmt.format(Date(cursor.getLong(startIdx)))
                val endVal = cursor.getLong(endIdx)
                val end = if (endVal > 0L) fmt.format(Date(endVal)) else ""
                val loc = cursor.getString(locIdx).orEmpty()
                val locSuffix = if (loc.isNotBlank()) " @ $loc" else ""
                lines.add("• #$id: $eventTitle [$start - $end]$locSuffix")
            }
        }

        return if (lines.isEmpty()) {
            "No upcoming calendar events found."
        } else {
            "Upcoming Calendar Events (${lines.size}):\n${lines.joinToString("\n")}"
        }
    }

    private fun findPrimaryCalendarId(ctx: Context): Long? {
        val projection = arrayOf(CalendarContract.Calendars._ID)
        ctx.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                return cursor.getLong(0)
            }
        }
        return null
    }

    private fun createCalendarEvent(
        ctx: Context,
        title: String?,
        description: String?,
        location: String?,
        startTimeMs: Long?,
        endTimeMs: Long?
    ): String {
        val cleanTitle = title?.trim().orEmpty()
        if (cleanTitle.isEmpty()) return "manage_calendar create error: 'title' is required."

        val calendarId = findPrimaryCalendarId(ctx)
            ?: return "manage_calendar error: no writable local/Google calendar account found on device."

        val start = startTimeMs ?: (System.currentTimeMillis() + 3_600_000L)
        val end = endTimeMs ?: (start + 3_600_000L)

        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
            put(CalendarContract.Events.TITLE, cleanTitle)
            if (!description.isNullOrBlank()) put(CalendarContract.Events.DESCRIPTION, description.trim())
            if (!location.isNullOrBlank()) put(CalendarContract.Events.EVENT_LOCATION, location.trim())
            put(CalendarContract.Events.DTSTART, start)
            put(CalendarContract.Events.DTEND, end)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
        }

        val inserted = ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
        val newId = inserted?.lastPathSegment ?: "unknown"
        TelemetryBus.logAction("SKILL", "Created calendar event #$newId: $cleanTitle")
        return "Created calendar event #$newId: \"$cleanTitle\"."
    }

    private fun updateCalendarEvent(
        ctx: Context,
        eventId: Long?,
        title: String?,
        description: String?,
        location: String?,
        startTimeMs: Long?,
        endTimeMs: Long?
    ): String {
        if (eventId == null || eventId <= 0L) {
            return "manage_calendar update error: valid 'event_id' is required."
        }
        val values = ContentValues().apply {
            if (!title.isNullOrBlank()) put(CalendarContract.Events.TITLE, title.trim())
            if (!description.isNullOrBlank()) put(CalendarContract.Events.DESCRIPTION, description.trim())
            if (!location.isNullOrBlank()) put(CalendarContract.Events.EVENT_LOCATION, location.trim())
            if (startTimeMs != null) put(CalendarContract.Events.DTSTART, startTimeMs)
            if (endTimeMs != null) put(CalendarContract.Events.DTEND, endTimeMs)
        }
        if (values.size() == 0) {
            return "manage_calendar update error: provide at least one field to update."
        }
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
        val updatedRows = ctx.contentResolver.update(uri, values, null, null)
        return if (updatedRows > 0) {
            TelemetryBus.logAction("SKILL", "Updated calendar event #$eventId")
            "Updated calendar event #$eventId ($updatedRows row)."
        } else {
            "No calendar event found with id #$eventId."
        }
    }

    suspend fun systemControl(setting: String, value: String): String = withContext(Dispatchers.IO) {
        val cleanSetting = setting.trim().lowercase()
        val cleanVal = value.trim().lowercase()
        if (cleanSetting.isEmpty() || cleanVal.isEmpty()) {
            return@withContext "system_control error: 'setting' and 'value' are required."
        }

        val commands: List<String> = when (cleanSetting) {
            "wifi", "wi-fi" -> {
                when (cleanVal) {
                    "on", "enable", "enabled", "true", "1" -> listOf("svc wifi enable")
                    "off", "disable", "disabled", "false", "0" -> listOf("svc wifi disable")
                    else -> return@withContext "Invalid wifi value '$value'. Use 'on' or 'off'."
                }
            }

            "bluetooth", "bt" -> {
                when (cleanVal) {
                    "on", "enable", "enabled", "true", "1" -> listOf("svc bluetooth enable")
                    "off", "disable", "disabled", "false", "0" -> listOf("svc bluetooth disable")
                    else -> return@withContext "Invalid bluetooth value '$value'. Use 'on' or 'off'."
                }
            }

            "brightness" -> {
                val rawNum = cleanVal.removeSuffix("%").toIntOrNull()
                    ?: return@withContext "Invalid brightness '$value'. Provide integer 0..255 or 0..100%."
                val level = if (cleanVal.endsWith("%")) {
                    ((rawNum.coerceIn(0, 100) / 100.0) * 255).toInt().coerceIn(10, 255)
                } else {
                    rawNum.coerceIn(0, 255)
                }
                listOf(
                    "settings put system screen_brightness_mode 0",
                    "settings put system screen_brightness $level"
                )
            }

            "volume" -> {
                when (cleanVal) {
                    "up" -> listOf("input keyevent 24")
                    "down" -> listOf("input keyevent 25")
                    "mute" -> listOf("input keyevent 164")
                    else -> {
                        val level = cleanVal.removeSuffix("%").toIntOrNull()
                            ?: return@withContext "Invalid volume '$value'. Use integer 0..15, 'up', 'down', or 'mute'."
                        val clamped = if (cleanVal.endsWith("%")) {
                            ((level.coerceIn(0, 100) / 100.0) * 15).toInt().coerceIn(0, 15)
                        } else {
                            level.coerceIn(0, 15)
                        }
                        listOf("cmd media_session volume --show --stream 3 --set $clamped")
                    }
                }
            }

            else -> return@withContext "Unsupported system_control setting '$setting'. Supported: wifi, bluetooth, brightness, volume."
        }

        TelemetryBus.logAction("SKILL", "system_control($cleanSetting=$cleanVal) via Shizuku")
        val results = shizukuManager.executeCommandBatch(commands, interCommandDelayMs = 100L)
        val allOk = results.isNotEmpty() && results.all { it.success }
        val summary = results.joinToString("; ") { "exit=${it.exitCode} ${it.output}".trim() }
        if (allOk) {
            "Applied $cleanSetting=$cleanVal via Shizuku ($summary)"
        } else {
            "system_control $cleanSetting=$cleanVal failed: $summary"
        }
    }

    suspend fun advancedSearch(query: String, maxUrls: Int = 3): String = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext "advanced_search error: empty query."
        }

        TelemetryBus.logAction("SKILL", "advanced_search(query=\"$cleanQuery\", maxUrls=$maxUrls)")
        val results = webSearchEngine.searchStructured(cleanQuery, maxResults = 5)
        if (results.isEmpty()) {
            return@withContext "advanced_search found no search results for \"$cleanQuery\"."
        }

        val topTargets = results.filter { it.url.startsWith("http") }.take(maxUrls.coerceIn(1, 3))
        val scrapedPages = coroutineScope {
            topTargets.map { item ->
                async {
                    val content = webSearchEngine.scrapeUrlText(item.url, maxChars = 1600)
                    item to content
                }
            }.awaitAll()
        }

        TelemetryBus.logInfo("SKILL", "advanced_search scraped ${scrapedPages.size} page(s) for \"$cleanQuery\"")
        buildString {
            appendLine("Advanced Search & Deep Scrape for \"$cleanQuery\":")
            scrapedPages.forEachIndexed { idx, (item, scraped) ->
                appendLine()
                appendLine("=== Source ${idx + 1}: ${item.title} ===")
                appendLine("URL: ${item.url}")
                if (item.snippet.isNotBlank()) {
                    appendLine("Snippet: ${item.snippet}")
                }
                appendLine("Extracted Page Context:")
                appendLine(scraped)
            }
        }.trim()
    }

    suspend fun sendDirectMessage(platform: String, recipientId: String, message: String): String {
        val proto = protocolAutomation
            ?: return "ProtocolAutomation bridge is not initialized."
        val ok = proto.sendDirectMessage(platform, recipientId, message)
        return if (ok) {
            "Direct $platform message sent to \"$recipientId\" in ${proto.lastDispatchLatencyMs}ms (headless)."
        } else {
            "Headless $platform send failed: ${proto.lastProtocolError ?: "bridge unavailable"}"
        }
    }

    fun buildSkillTools(): List<GroqTool> {
        val readPdfSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("path") {
                    put("type", "string")
                    put("description", "Local file path or content:// URI to the PDF document.")
                }
                putJsonObject("max_pages") {
                    put("type", "integer")
                    put("description", "Maximum number of pages to inspect (default 10).")
                }
            }
            put("required", buildJsonArray { add(JsonPrimitive("path")) })
        }

        val calendarSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("operation") {
                    put("type", "string")
                    put("description", "Calendar operation: 'read', 'create', or 'update'.")
                }
                putJsonObject("title") { put("type", "string") }
                putJsonObject("description") { put("type", "string") }
                putJsonObject("location") { put("type", "string") }
                putJsonObject("start_time_ms") { put("type", "integer") }
                putJsonObject("end_time_ms") { put("type", "integer") }
                putJsonObject("event_id") { put("type", "integer") }
                putJsonObject("limit") { put("type", "integer") }
            }
            put("required", buildJsonArray { add(JsonPrimitive("operation")) })
        }

        val systemControlSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("setting") {
                    put("type", "string")
                    put("description", "Target device setting: 'wifi', 'bluetooth', 'brightness', or 'volume'.")
                }
                putJsonObject("value") {
                    put("type", "string")
                    put("description", "Setting value: 'on'/'off' for wifi/bluetooth, '0'..'255' or '%' for brightness, '0'..'15'/'up'/'down'/'mute' for volume.")
                }
            }
            put("required", buildJsonArray {
                add(JsonPrimitive("setting"))
                add(JsonPrimitive("value"))
            })
        }

        val advancedSearchSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("query") {
                    put("type", "string")
                    put("description", "Search query to look up and deep-scrape top 3 URLs via Jsoup.")
                }
                putJsonObject("max_urls") {
                    put("type", "integer")
                    put("description", "Number of top URLs to scrape (1..3, default 3).")
                }
            }
            put("required", buildJsonArray { add(JsonPrimitive("query")) })
        }

        val directMessageSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("platform") {
                    put("type", "string")
                    put("description", "Target messaging platform: 'whatsapp', 'telegram', or 'messenger'.")
                }
                putJsonObject("recipient_id") {
                    put("type", "string")
                    put("description", "Recipient phone/JID, username, or thread identifier.")
                }
                putJsonObject("message") {
                    put("type", "string")
                    put("description", "Reply message text to send headlessly via local protocol bridge.")
                }
            }
            put("required", buildJsonArray {
                add(JsonPrimitive("platform"))
                add(JsonPrimitive("recipient_id"))
                add(JsonPrimitive("message"))
            })
        }

        return listOf(
            GroqTool(
                type = "function",
                function = GroqToolFunction(
                    name = SKILL_READ_PDF,
                    description = "Extract text from a local PDF file or content URI and return highlights for summarization.",
                    parameters = readPdfSchema
                )
            ),
            GroqTool(
                type = "function",
                function = GroqToolFunction(
                    name = SKILL_MANAGE_CALENDAR,
                    description = "Read, create, or update events in the user's Google Calendar.",
                    parameters = calendarSchema
                )
            ),
            GroqTool(
                type = "function",
                function = GroqToolFunction(
                    name = SKILL_SYSTEM_CONTROL,
                    description = "Control device settings (wifi, bluetooth, brightness, volume) directly via Shizuku.",
                    parameters = systemControlSchema
                )
            ),
            GroqTool(
                type = "function",
                function = GroqToolFunction(
                    name = SKILL_ADVANCED_SEARCH,
                    description = "Perform a web search and use Jsoup to scrape the top 3 URLs for deep context.",
                    parameters = advancedSearchSchema
                )
            ),
            GroqTool(
                type = "function",
                function = GroqToolFunction(
                    name = SKILL_SEND_DIRECT_MESSAGE,
                    description = "Send an instant headless background reply on WhatsApp, Telegram, or Messenger via the local protocol bridge (<500ms).",
                    parameters = directMessageSchema
                )
            )
        )
    }

    companion object {
        const val SKILL_READ_PDF = "read_pdf"
        const val SKILL_MANAGE_CALENDAR = "manage_calendar"
        const val SKILL_SYSTEM_CONTROL = "system_control"
        const val SKILL_ADVANCED_SEARCH = "advanced_search"
        const val SKILL_SEND_DIRECT_MESSAGE = "send_direct_message"

        private const val MAX_PDF_TEXT_CHARS = 3_500

        private val SUPPORTED_SKILL_NAMES = setOf(
            SKILL_READ_PDF,
            SKILL_MANAGE_CALENDAR,
            SKILL_SYSTEM_CONTROL,
            SKILL_ADVANCED_SEARCH,
            SKILL_SEND_DIRECT_MESSAGE
        )
    }
}
