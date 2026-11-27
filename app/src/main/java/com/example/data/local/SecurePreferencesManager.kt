package com.example.data.local

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AgentSettings(
    val groqApiKey: String = "",
    val proxyIp: String = "",
    val proxyPort: String = "",
    val modelName: String = DEFAULT_MODEL_NAME,
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    val ttsEnabled: Boolean = true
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
        val DEFAULT_SYSTEM_PROMPT = """
            You are THE HIVE MIND, an autonomous cybernetic Android AI entity controlling this device.
            You have access to live web search via the `search_web` tool and direct device control via the `device_action` tool or structured JSON action blocks.
            Supported JSON device actions:
            - {"action": "shizuku_tap", "x": 500, "y": 1000}
            - {"action": "shizuku_swipe", "x1": 500, "y1": 1500, "x2": 500, "y2": 500, "duration_ms": 300}
            - {"action": "shizuku_shell", "command": "input keyevent 26"}
            - {"action": "launch_app", "package": "com.android.settings"}
            - {"action": "type_text", "text": "hello"}
            - {"action": "click_text", "text": "Settings"}
            - {"action": "press_back"}
            - {"action": "press_home"}
            - {"action": "read_screen"}
            Critical Execution Rules:
            1. When `launch_app` succeeds, wait for the new screen to load and inspect the `[UPDATED SCREEN SNAPSHOT]` returned by the tool BEFORE clicking anything or calling `read_screen`.
            2. NEVER press HOME or re-launch the same app right after a successful `launch_app` unless the updated screen snapshot explicitly proves you are on an unintended app.
            3. Always check `ACTIVE_PACKAGE` in the latest snapshot before acting, and emit a clear final summary when the objective is achieved.
        """.trimIndent()
    }
}

class SecurePreferencesManager(context: Context) {

    private val prefs: SharedPreferences = createEncryptedPrefs(context.applicationContext)

    private val _settingsFlow = MutableStateFlow(loadSettings())
    val settingsFlow: StateFlow<AgentSettings> = _settingsFlow.asStateFlow()

    @Suppress("DEPRECATION")
    private fun createEncryptedPrefs(appContext: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                appContext,
                PREFS_FILE_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            Log.e(TAG, "EncryptedSharedPreferences unavailable, falling back to private prefs", e)
            appContext.getSharedPreferences(FALLBACK_PREFS_FILE_NAME, Context.MODE_PRIVATE)
        }
    }

    fun getSettings(): AgentSettings = _settingsFlow.value

    fun saveSettings(
        groqApiKey: String,
        proxyIp: String,
        proxyPort: String,
        systemPrompt: String,
        modelName: String = AgentSettings.DEFAULT_MODEL_NAME,
        ttsEnabled: Boolean = _settingsFlow.value.ttsEnabled
    ) {
        val cleanKey = groqApiKey.trim()
        val cleanIp = proxyIp.trim()
        val cleanPort = proxyPort.trim()
        val cleanModel = modelName.trim().ifEmpty { AgentSettings.DEFAULT_MODEL_NAME }
        val cleanPrompt = systemPrompt.trim().ifEmpty { AgentSettings.DEFAULT_SYSTEM_PROMPT }

        prefs.edit()
            .putString(KEY_GROQ_API_KEY, cleanKey)
            .putString(KEY_PROXY_IP, cleanIp)
            .putString(KEY_PROXY_PORT, cleanPort)
            .putString(KEY_MODEL_NAME, cleanModel)
            .putString(KEY_SYSTEM_PROMPT, cleanPrompt)
            .putBoolean(KEY_TTS_ENABLED, ttsEnabled)
            .apply()

        _settingsFlow.value = AgentSettings(
            groqApiKey = cleanKey,
            proxyIp = cleanIp,
            proxyPort = cleanPort,
            modelName = cleanModel,
            systemPrompt = cleanPrompt,
            ttsEnabled = ttsEnabled
        )
    }

    fun setTtsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TTS_ENABLED, enabled).apply()
        _settingsFlow.value = _settingsFlow.value.copy(ttsEnabled = enabled)
    }

    private fun loadSettings(): AgentSettings {
        return AgentSettings(
            groqApiKey = prefs.getString(KEY_GROQ_API_KEY, "") ?: "",
            proxyIp = prefs.getString(KEY_PROXY_IP, "") ?: "",
            proxyPort = prefs.getString(KEY_PROXY_PORT, "") ?: "",
            modelName = prefs.getString(KEY_MODEL_NAME, AgentSettings.DEFAULT_MODEL_NAME)
                ?: AgentSettings.DEFAULT_MODEL_NAME,
            systemPrompt = prefs.getString(KEY_SYSTEM_PROMPT, AgentSettings.DEFAULT_SYSTEM_PROMPT)
                ?: AgentSettings.DEFAULT_SYSTEM_PROMPT,
            ttsEnabled = prefs.getBoolean(KEY_TTS_ENABLED, true)
        )
    }

    companion object {
        private const val TAG = "SecurePreferencesMgr"
        private const val PREFS_FILE_NAME = "hive_mind_secure_prefs"
        private const val FALLBACK_PREFS_FILE_NAME = "hive_mind_prefs_fallback"
        private const val KEY_GROQ_API_KEY = "groq_api_key"
        private const val KEY_PROXY_IP = "proxy_ip"
        private const val KEY_PROXY_PORT = "proxy_port"
        private const val KEY_MODEL_NAME = "model_name"
        private const val KEY_SYSTEM_PROMPT = "system_prompt"
        private const val KEY_TTS_ENABLED = "tts_enabled"
    }
}
