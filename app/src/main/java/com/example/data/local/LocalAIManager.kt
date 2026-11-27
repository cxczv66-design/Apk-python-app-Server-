package com.example.data.local

import android.content.Context
import com.example.domain.models.AgentSettings
import com.example.domain.models.LocalSlmStatus
import com.example.utils.TelemetryBus
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class LocalAIManager(
    context: Context,
    private val preferencesManager: SecurePreferencesManager
) {
    private val appContext = context.applicationContext
    private val inferenceMutex = Mutex()

    @Volatile
    private var llmInference: LlmInference? = null

    private val _status = MutableStateFlow(LocalSlmStatus.UNINITIALIZED)
    val status: StateFlow<LocalSlmStatus> = _status.asStateFlow()

    @Volatile
    private var activeModelPath: String? = null

    suspend fun initialize(customModelPath: String? = null): LocalSlmStatus = withContext(Dispatchers.IO) {
        inferenceMutex.withLock {
            if (llmInference != null && _status.value == LocalSlmStatus.MEDIAPIPE_READY) {
                return@withContext LocalSlmStatus.MEDIAPIPE_READY
            }

            val resolvedFile = resolveModelFile(customModelPath)
            if (resolvedFile == null) {
                _status.value = LocalSlmStatus.FALLBACK_RULE_ENGINE
                TelemetryBus.logInfo(
                    "LOCAL_SLM",
                    "No Gemma/MediaPipe model binary on storage; fast local SLM rule engine armed."
                )
                return@withContext LocalSlmStatus.FALLBACK_RULE_ENGINE
            }

            return@withContext try {
                val options = LlmInference.LlmInferenceOptions.builder()
                    .setModelPath(resolvedFile.absolutePath)
                    .setMaxTokens(MAX_LOCAL_TOKENS)
                    .build()

                val instance = LlmInference.createFromOptions(appContext, options)
                llmInference = instance
                activeModelPath = resolvedFile.absolutePath
                _status.value = LocalSlmStatus.MEDIAPIPE_READY
                TelemetryBus.logInfo(
                    "LOCAL_SLM",
                    "MediaPipe LlmInference initialized (${resolvedFile.name})"
                )
                LocalSlmStatus.MEDIAPIPE_READY
            } catch (e: Exception) {
                llmInference = null
                _status.value = LocalSlmStatus.FALLBACK_RULE_ENGINE
                TelemetryBus.logWarn(
                    "LOCAL_SLM",
                    "MediaPipe init fallback (${e.message ?: e::class.java.simpleName}); local rule engine active."
                )
                LocalSlmStatus.FALLBACK_RULE_ENGINE
            }
        }
    }

    suspend fun generateFastResponse(
        prompt: String,
        systemStatusSummary: String = ""
    ): String = withContext(Dispatchers.IO) {
        if (_status.value == LocalSlmStatus.UNINITIALIZED) {
            initialize()
        }

        val engine = llmInference
        if (engine != null && _status.value == LocalSlmStatus.MEDIAPIPE_READY) {
            return@withContext inferenceMutex.withLock {
                try {
                    val contextualPrompt = buildString {
                        append("System: Respond briefly and directly as The Hive Mind Digital Twin.\n")
                        if (systemStatusSummary.isNotBlank()) {
                            append("Context: $systemStatusSummary\n")
                        }
                        append("User: $prompt\nAssistant:")
                    }
                    val raw = engine.generateResponse(contextualPrompt).trim()
                    if (raw.isNotEmpty()) {
                        TelemetryBus.logAi("LOCAL_SLM", "MediaPipe generated fast reply (${raw.length} chars)")
                        return@withLock raw
                    }
                    generateLocalFallbackResponse(prompt, systemStatusSummary)
                } catch (e: Exception) {
                    TelemetryBus.logWarn("LOCAL_SLM", "MediaPipe inference error: ${e.message}")
                    generateLocalFallbackResponse(prompt, systemStatusSummary)
                }
            }
        }

        generateLocalFallbackResponse(prompt, systemStatusSummary)
    }

    private fun generateLocalFallbackResponse(
        prompt: String,
        systemStatusSummary: String
    ): String {
        val normalized = prompt.trim().lowercase()
        val isArabic = prompt.any { it in '\u0600'..'\u06FF' }

        val response = when {
            normalized in GREETING_TOKENS ||
                normalized.startsWith("hi") ||
                normalized.startsWith("hello") ||
                normalized.startsWith("hey") ||
                normalized.contains("مرحبا") ||
                normalized.contains("السلام") ||
                normalized.contains("اهلا") -> {
                if (isArabic) {
                    "أهلاً بك. التوأم الرقمي (The Hive Mind) جاهز على الجهاز عبر المحرك المحلي."
                } else {
                    "Digital Twin online. Local SLM core ready—send a device objective or question anytime."
                }
            }

            normalized.contains("status") ||
                normalized.contains("health") ||
                normalized.contains("ping") ||
                normalized.contains("ready") ||
                normalized.contains("الحالة") ||
                normalized.contains("جاهز") -> {
                val summary = systemStatusSummary.ifBlank { "Local SLM active; cloud reasoning armed." }
                if (isArabic) {
                    "تقرير الحالة المحلي: $summary"
                } else {
                    "Local Status Briefing: $summary"
                }
            }

            normalized.contains("who are you") ||
                normalized.contains("what can you do") ||
                normalized.contains("help") ||
                normalized.contains("من انت") -> {
                if (isArabic) {
                    "أنا التوأم الرقمي The Hive Mind؛ أرد محلياً فوراً على الأسئلة البسيطة وأستخدم Groq للتحكم بالجهاز والبحث."
                } else {
                    "I am The Hive Mind Digital Twin. Simple checks run instantaneously on-device; multi-step UI navigation and web searches route to Groq."
                }
            }

            else -> {
                if (isArabic) {
                    "تم الاستلام محلياً. جاهز لتنفيذ الأوامر السريعة."
                } else {
                    "Acknowledged locally. Ready for rapid device execution."
                }
            }
        }

        TelemetryBus.logAi("LOCAL_SLM", response)
        return response
    }

    private fun resolveModelFile(customModelPath: String?): File? {
        val configuredPath = customModelPath?.trim()?.takeIf { it.isNotEmpty() }
            ?: preferencesManager.getSettings().localModelPath.trim()

        val candidates = listOfNotNull(
            configuredPath.takeIf { it.isNotEmpty() }?.let(::File),
            File(appContext.filesDir, "models/gemma-2b.task"),
            File(appContext.filesDir, "models/gemma-2b-it-gpu-int4.bin"),
            File(appContext.filesDir, "models/gemma-2b-it-cpu-int4.bin"),
            File(AgentSettings.DEFAULT_LOCAL_MODEL_PATH)
        )

        return candidates.firstOrNull { file ->
            file.exists() && file.isFile && file.length() > 0L
        }
    }

    fun close() {
        try {
            llmInference?.close()
        } catch (_: Exception) {
        } finally {
            llmInference = null
            _status.value = LocalSlmStatus.UNINITIALIZED
        }
    }

    companion object {
        private const val MAX_LOCAL_TOKENS = 256
        private val GREETING_TOKENS = setOf(
            "hi", "hello", "hey", "yo", "sup", "ok", "okay", "thanks", "thank you", "ping", "test"
        )
    }
}
