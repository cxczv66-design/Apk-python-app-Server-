package com.example.services

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.data.local.SecurePreferencesManager
import com.example.utils.TelemetryBus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

interface TtsSpeechSink {
    fun speak(utterance: String, flushQueue: Boolean)
    fun stop()
    fun shutdown()
}

class VoiceFeedbackManager(
    context: Context,
    private val preferencesManager: SecurePreferencesManager,
    private val customSink: TtsSpeechSink? = null
) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private val utteranceCounter = AtomicInteger(0)

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    @Volatile
    private var arabicSupported = false

    @Volatile
    private var lastSpokenNormalized: String = ""

    @Volatile
    private var lastSpokenTimeMs: Long = 0L

    fun initialize() {
        if (customSink != null) {
            _isReady.value = true
            TelemetryBus.logInfo("TTS", "Voice feedback sink initialized")
            return
        }
        if (tts != null) return

        try {
            tts = TextToSpeech(appContext, this)
        } catch (e: Exception) {
            _isReady.value = false
            TelemetryBus.logWarn("TTS", "TextToSpeech engine unavailable: ${e.message}")
        }
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            _isReady.value = false
            TelemetryBus.logWarn("TTS", "TextToSpeech initialization failed (status=$status)")
            return
        }

        val engine = tts ?: return
        try {
            val defaultLang = engine.setLanguage(Locale.US)
            if (defaultLang == TextToSpeech.LANG_MISSING_DATA ||
                defaultLang == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                engine.language = Locale.getDefault()
            }

            val arSupport = engine.isLanguageAvailable(Locale("ar"))
            arabicSupported = arSupport >= TextToSpeech.LANG_AVAILABLE

            engine.setSpeechRate(DEFAULT_SPEECH_RATE)
            engine.setPitch(DEFAULT_PITCH)
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    _isSpeaking.value = true
                }

                override fun onDone(utteranceId: String?) {
                    _isSpeaking.value = false
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    _isSpeaking.value = false
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    _isSpeaking.value = false
                }
            })

            _isReady.value = true
            TelemetryBus.logInfo("TTS", "TextToSpeech neural voice ready (arabic=$arabicSupported)")
        } catch (e: Exception) {
            _isReady.value = false
            TelemetryBus.logWarn("TTS", "TextToSpeech configuration error: ${e.message}")
        }
    }

    fun speakStatus(rawText: String, flushQueue: Boolean = false) {
        if (!preferencesManager.getSettings().ttsEnabled) return

        val spoken = sanitizeForSpeech(rawText)
        if (spoken.isEmpty()) return

        val now = System.currentTimeMillis()
        if (!flushQueue &&
            spoken.equals(lastSpokenNormalized, ignoreCase = true) &&
            (now - lastSpokenTimeMs) < DEDUP_WINDOW_MS
        ) {
            return
        }

        lastSpokenNormalized = spoken
        lastSpokenTimeMs = now

        if (customSink != null) {
            TelemetryBus.logInfo("TTS", "Audio status: \"$spoken\"")
            customSink.speak(spoken, flushQueue)
            return
        }

        val engine = tts
        if (engine == null || !_isReady.value) {
            TelemetryBus.logDebug("TTS", "Voice skipped (engine not ready): \"$spoken\"")
            return
        }

        try {
            val containsArabic = spoken.any { ch -> ch in '\u0600'..'\u06FF' }
            if (containsArabic && arabicSupported) {
                engine.language = Locale("ar")
            } else {
                engine.language = Locale.US
            }

            val queueMode = if (flushQueue) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val utteranceId = "hive_tts_${utteranceCounter.incrementAndGet()}"
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }
            engine.speak(spoken, queueMode, params, utteranceId)
            TelemetryBus.logInfo("TTS", "Speaking: \"$spoken\"")
        } catch (e: Exception) {
            TelemetryBus.logWarn("TTS", "Speech synthesis failed: ${e.message}")
        }
    }

    fun stop() {
        _isSpeaking.value = false
        if (customSink != null) {
            customSink.stop()
            return
        }
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
    }

    fun shutdown() {
        _isReady.value = false
        _isSpeaking.value = false
        if (customSink != null) {
            customSink.shutdown()
            return
        }
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        } finally {
            tts = null
        }
    }

    companion object {
        private const val DEFAULT_SPEECH_RATE = 1.04f
        private const val DEFAULT_PITCH = 0.94f
        private const val MAX_SPOKEN_CHARS = 180
        private const val DEDUP_WINDOW_MS = 3_500L

        fun sanitizeForSpeech(input: String): String {
            var cleaned = input
                .replace(Regex("\\[UPDATED SCREEN SNAPSHOT.*", RegexOption.DOT_MATCHES_ALL), "")
                .replace(Regex("\\[CURRENT DEVICE SCREEN SNAPSHOT].*", RegexOption.DOT_MATCHES_ALL), "")
                .replace(Regex("\\[STANDBY]", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\[.*?]"), "")
                .replace(Regex("\\{[^}]*\"action\"[^}]*}"), "")
                .replace(Regex("https?://\\S+"), "")
                .replace(Regex("[`*#_<>|]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()

            if (cleaned.length > MAX_SPOKEN_CHARS) {
                val slice = cleaned.take(MAX_SPOKEN_CHARS)
                val lastSpace = slice.lastIndexOf(' ')
                cleaned = if (lastSpace > 40) slice.substring(0, lastSpace) else slice
            }
            return cleaned
        }
    }
}
