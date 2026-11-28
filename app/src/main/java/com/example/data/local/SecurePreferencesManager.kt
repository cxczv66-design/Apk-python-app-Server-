package com.example.data.local

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.example.domain.models.AgentSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    fun refreshSettingsFromPrefs(): AgentSettings {
        val fresh = loadSettings()
        _settingsFlow.value = fresh
        return fresh
    }

    fun getProtocolBridgeUrl(): String {
        val raw = prefs.getString(KEY_PROTOCOL_BRIDGE_URL, AgentSettings.DEFAULT_PROTOCOL_BRIDGE_URL)
            ?.trim()
            .orEmpty()
        return raw.ifEmpty { AgentSettings.DEFAULT_PROTOCOL_BRIDGE_URL }
    }

    fun isProtocolBridgeEnabled(): Boolean {
        return prefs.getBoolean(KEY_PROTOCOL_BRIDGE_ENABLED, _settingsFlow.value.protocolBridgeEnabled)
    }

    fun saveSettings(
        groqApiKey: String,
        proxyIp: String,
        proxyPort: String,
        systemPrompt: String,
        modelName: String = AgentSettings.DEFAULT_MODEL_NAME,
        ttsEnabled: Boolean = prefs.getBoolean(KEY_TTS_ENABLED, _settingsFlow.value.ttsEnabled),
        safeModeEnabled: Boolean = prefs.getBoolean(KEY_SAFE_MODE_ENABLED, _settingsFlow.value.safeModeEnabled),
        localModelPath: String = prefs.getString(KEY_LOCAL_MODEL_PATH, _settingsFlow.value.localModelPath)
            ?: _settingsFlow.value.localModelPath,
        protocolBridgeEnabled: Boolean = isProtocolBridgeEnabled(),
        protocolBridgeUrl: String = getProtocolBridgeUrl(),
        whatsappSessionToken: String = prefs.getString(KEY_WHATSAPP_SESSION_TOKEN, _settingsFlow.value.whatsappSessionToken)
            ?: _settingsFlow.value.whatsappSessionToken,
        telegramSessionToken: String = prefs.getString(KEY_TELEGRAM_SESSION_TOKEN, _settingsFlow.value.telegramSessionToken)
            ?: _settingsFlow.value.telegramSessionToken,
        messengerSessionToken: String = prefs.getString(KEY_MESSENGER_SESSION_TOKEN, _settingsFlow.value.messengerSessionToken)
            ?: _settingsFlow.value.messengerSessionToken
    ) {
        val cleanKey = groqApiKey.trim()
        val cleanIp = proxyIp.trim()
        val cleanPort = proxyPort.trim()
        val cleanModel = modelName.trim().ifEmpty { AgentSettings.DEFAULT_MODEL_NAME }
        val cleanPrompt = systemPrompt.trim().ifEmpty { AgentSettings.DEFAULT_SYSTEM_PROMPT }
        val cleanLocalPath = localModelPath.trim().ifEmpty { AgentSettings.DEFAULT_LOCAL_MODEL_PATH }
        val cleanBridgeUrl = protocolBridgeUrl.trim().ifEmpty { AgentSettings.DEFAULT_PROTOCOL_BRIDGE_URL }
        val cleanWaToken = whatsappSessionToken.trim()
        val cleanTgToken = telegramSessionToken.trim()
        val cleanMsgToken = messengerSessionToken.trim()

        prefs.edit()
            .putString(KEY_GROQ_API_KEY, cleanKey)
            .putString(KEY_PROXY_IP, cleanIp)
            .putString(KEY_PROXY_PORT, cleanPort)
            .putString(KEY_MODEL_NAME, cleanModel)
            .putString(KEY_SYSTEM_PROMPT, cleanPrompt)
            .putBoolean(KEY_TTS_ENABLED, ttsEnabled)
            .putBoolean(KEY_SAFE_MODE_ENABLED, safeModeEnabled)
            .putString(KEY_LOCAL_MODEL_PATH, cleanLocalPath)
            .putBoolean(KEY_PROTOCOL_BRIDGE_ENABLED, protocolBridgeEnabled)
            .putString(KEY_PROTOCOL_BRIDGE_URL, cleanBridgeUrl)
            .putString(KEY_WHATSAPP_SESSION_TOKEN, cleanWaToken)
            .putString(KEY_TELEGRAM_SESSION_TOKEN, cleanTgToken)
            .putString(KEY_MESSENGER_SESSION_TOKEN, cleanMsgToken)
            .commit()

        _settingsFlow.value = AgentSettings(
            groqApiKey = cleanKey,
            proxyIp = cleanIp,
            proxyPort = cleanPort,
            modelName = cleanModel,
            systemPrompt = cleanPrompt,
            ttsEnabled = ttsEnabled,
            safeModeEnabled = safeModeEnabled,
            localModelPath = cleanLocalPath,
            protocolBridgeEnabled = protocolBridgeEnabled,
            protocolBridgeUrl = cleanBridgeUrl,
            whatsappSessionToken = cleanWaToken,
            telegramSessionToken = cleanTgToken,
            messengerSessionToken = cleanMsgToken
        )
    }

    fun saveProtocolBridgeConfig(
        bridgeUrl: String,
        whatsappToken: String,
        telegramToken: String,
        messengerToken: String,
        enabled: Boolean
    ) {
        val current = refreshSettingsFromPrefs()
        saveSettings(
            groqApiKey = current.groqApiKey,
            proxyIp = current.proxyIp,
            proxyPort = current.proxyPort,
            systemPrompt = current.systemPrompt,
            modelName = current.modelName,
            ttsEnabled = current.ttsEnabled,
            safeModeEnabled = current.safeModeEnabled,
            localModelPath = current.localModelPath,
            protocolBridgeEnabled = enabled,
            protocolBridgeUrl = bridgeUrl,
            whatsappSessionToken = whatsappToken,
            telegramSessionToken = telegramToken,
            messengerSessionToken = messengerToken
        )
    }

    fun setProtocolBridgeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PROTOCOL_BRIDGE_ENABLED, enabled).commit()
        _settingsFlow.value = refreshSettingsFromPrefs()
    }

    fun getProtocolSessionToken(platform: String): String {
        val normalized = platform.trim().lowercase()
        return when {
            normalized.contains("whatsapp") -> prefs.getString(KEY_WHATSAPP_SESSION_TOKEN, "") ?: ""
            normalized.contains("telegram") -> prefs.getString(KEY_TELEGRAM_SESSION_TOKEN, "") ?: ""
            normalized.contains("messenger") || normalized.contains("facebook.orca") || normalized.contains("facebook.mlite") ->
                prefs.getString(KEY_MESSENGER_SESSION_TOKEN, "") ?: ""
            else -> ""
        }.trim()
    }

    fun setTtsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TTS_ENABLED, enabled).commit()
        _settingsFlow.value = _settingsFlow.value.copy(ttsEnabled = enabled)
    }

    fun setSafeModeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SAFE_MODE_ENABLED, enabled).commit()
        _settingsFlow.value = _settingsFlow.value.copy(safeModeEnabled = enabled)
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
            ttsEnabled = prefs.getBoolean(KEY_TTS_ENABLED, true),
            safeModeEnabled = prefs.getBoolean(KEY_SAFE_MODE_ENABLED, true),
            localModelPath = prefs.getString(KEY_LOCAL_MODEL_PATH, AgentSettings.DEFAULT_LOCAL_MODEL_PATH)
                ?: AgentSettings.DEFAULT_LOCAL_MODEL_PATH,
            protocolBridgeEnabled = prefs.getBoolean(KEY_PROTOCOL_BRIDGE_ENABLED, false),
            protocolBridgeUrl = prefs.getString(KEY_PROTOCOL_BRIDGE_URL, AgentSettings.DEFAULT_PROTOCOL_BRIDGE_URL)
                ?.trim()
                ?.ifEmpty { AgentSettings.DEFAULT_PROTOCOL_BRIDGE_URL }
                ?: AgentSettings.DEFAULT_PROTOCOL_BRIDGE_URL,
            whatsappSessionToken = prefs.getString(KEY_WHATSAPP_SESSION_TOKEN, "") ?: "",
            telegramSessionToken = prefs.getString(KEY_TELEGRAM_SESSION_TOKEN, "") ?: "",
            messengerSessionToken = prefs.getString(KEY_MESSENGER_SESSION_TOKEN, "") ?: ""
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
        private const val KEY_SAFE_MODE_ENABLED = "safe_mode_enabled"
        private const val KEY_LOCAL_MODEL_PATH = "local_model_path"
        private const val KEY_PROTOCOL_BRIDGE_ENABLED = "protocol_bridge_enabled"
        private const val KEY_PROTOCOL_BRIDGE_URL = "protocol_bridge_url"
        private const val KEY_WHATSAPP_SESSION_TOKEN = "protocol_whatsapp_session_token"
        private const val KEY_TELEGRAM_SESSION_TOKEN = "protocol_telegram_session_token"
        private const val KEY_MESSENGER_SESSION_TOKEN = "protocol_messenger_session_token"
    }
}
