package com.example.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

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

object TelemetryBus {
    private const val MAX_LOG_ENTRIES = 300
    private val idCounter = AtomicLong(0L)
    private val timeFormat = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }

    private val _logs = MutableStateFlow<List<TelemetryLogEntry>>(emptyList())
    val logs: StateFlow<List<TelemetryLogEntry>> = _logs.asStateFlow()

    fun logDebug(tag: String, message: String) = append(tag, LogLevel.DEBUG, message)
    fun logInfo(tag: String, message: String) = append(tag, LogLevel.INFO, message)
    fun logAction(tag: String, message: String) = append(tag, LogLevel.ACTION, message)
    fun logAi(tag: String, message: String) = append(tag, LogLevel.AI, message)
    fun logWarn(tag: String, message: String) = append(tag, LogLevel.WARN, message)
    fun logError(tag: String, message: String) = append(tag, LogLevel.ERROR, message)

    private fun append(tag: String, level: LogLevel, message: String) {
        val ts = timeFormat.get()?.format(Date()) ?: "--:--:--"
        val entry = TelemetryLogEntry(
            id = idCounter.incrementAndGet(),
            timestamp = ts,
            tag = tag,
            level = level,
            message = message
        )
        _logs.update { current ->
            val updated = current + entry
            if (updated.size > MAX_LOG_ENTRIES) {
                updated.takeLast(MAX_LOG_ENTRIES)
            } else {
                updated
            }
        }
    }

    fun clear() {
        _logs.value = emptyList()
    }
}
