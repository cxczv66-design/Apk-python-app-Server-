package com.example.data.remote

import android.util.Log
import com.example.data.local.SecurePreferencesManager
import com.example.utils.TelemetryBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Headless protocol-level messaging client that communicates with a local bridge
 * (e.g., Termux Node.js Baileys for WhatsApp Web, GramJS for Telegram, or Messenger bridge)
 * over WebSocket or HTTP POST without rendering or opening any UI.
 */
class ProtocolAutomation(
    private val preferencesManager: SecurePreferencesManager,
    customClient: OkHttpClient? = null
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val bridgeClient: OkHttpClient = customClient ?: OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(BRIDGE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(BRIDGE_IO_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(BRIDGE_IO_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(BRIDGE_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    private val wsMutex = Mutex()
    private val pendingAcks = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    @Volatile
    private var activeWebSocket: WebSocket? = null

    @Volatile
    private var activeWebSocketUrl: String? = null

    @Volatile
    var lastDispatchLatencyMs: Long = 0L
        private set

    @Volatile
    var lastProtocolError: String? = null
        private set

    suspend fun sendDirectMessage(
        platform: String,
        recipientId: String,
        message: String
    ): Boolean = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val cleanPlatform = normalizePlatform(platform)
        val cleanRecipient = recipientId.trim()
        val cleanMessage = message.trim()

        if (cleanPlatform.isEmpty() || cleanRecipient.isEmpty() || cleanMessage.isEmpty()) {
            lastProtocolError = "Missing platform, recipientId, or message."
            TelemetryBus.logWarn("PROTO", lastProtocolError ?: "Invalid protocol arguments")
            return@withContext false
        }

        val bridgeEnabled = preferencesManager.isProtocolBridgeEnabled()
        val bridgeUrl = preferencesManager.getProtocolBridgeUrl().trim()
        if (!bridgeEnabled || bridgeUrl.isEmpty()) {
            lastProtocolError = "Protocol bridge disabled or unconfigured."
            TelemetryBus.logDebug("PROTO", "Skipped headless send ($cleanPlatform): bridge disabled")
            return@withContext false
        }

        val sessionToken = preferencesManager.getProtocolSessionToken(cleanPlatform)
        val requestId = UUID.randomUUID().toString()
        val payload = buildJsonObject {
            put("id", JsonPrimitive(requestId))
            put("type", JsonPrimitive("send_message"))
            put("platform", JsonPrimitive(cleanPlatform))
            put("recipientId", JsonPrimitive(cleanRecipient))
            put("message", JsonPrimitive(cleanMessage))
            put("timestamp", JsonPrimitive(System.currentTimeMillis()))
        }.toString()

        val success = try {
            if (bridgeUrl.startsWith("ws://", ignoreCase = true) ||
                bridgeUrl.startsWith("wss://", ignoreCase = true)
            ) {
                sendViaWebSocket(
                    wsUrl = bridgeUrl,
                    requestId = requestId,
                    payload = payload,
                    sessionToken = sessionToken
                )
            } else {
                sendViaHttpPost(
                    baseUrl = bridgeUrl,
                    payload = payload,
                    sessionToken = sessionToken
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastProtocolError = e.message ?: e::class.java.simpleName
            TelemetryBus.logWarn("PROTO", "Protocol bridge error ($cleanPlatform): $lastProtocolError")
            false
        }

        val elapsed = System.currentTimeMillis() - startMs
        lastDispatchLatencyMs = elapsed
        if (success) {
            lastProtocolError = null
            TelemetryBus.logAction(
                "PROTO",
                "Headless $cleanPlatform message sent to \"$cleanRecipient\" in ${elapsed}ms"
            )
        } else {
            TelemetryBus.logWarn(
                "PROTO",
                "Headless $cleanPlatform dispatch unsuccessful (${elapsed}ms): ${lastProtocolError ?: "no ack"}"
            )
        }
        success
    }

    private suspend fun sendViaWebSocket(
        wsUrl: String,
        requestId: String,
        payload: String,
        sessionToken: String
    ): Boolean {
        val ackDeferred = CompletableDeferred<Boolean>()
        pendingAcks[requestId] = ackDeferred

        return try {
            val connectMsg = "[BRIDGE] Attempting to connect to: $wsUrl"
            TelemetryBus.logInfo("BRIDGE", connectMsg)
            Log.i(TAG, connectMsg)

            val socket = ensureWebSocket(wsUrl, sessionToken)
            if (socket == null) {
                lastProtocolError = "Unable to connect to WebSocket bridge at $wsUrl"
                return false
            }

            val queued = socket.send(payload)
            if (!queued) {
                resetWebSocket()
                lastProtocolError = "WebSocket frame send rejected"
                return false
            }

            val acked = withTimeoutOrNull(BRIDGE_ACK_WAIT_MS) {
                ackDeferred.await()
            }
            if (acked == null) {
                lastProtocolError = "Bridge ACK timed out after ${BRIDGE_ACK_WAIT_MS}ms"
                false
            } else {
                acked
            }
        } finally {
            pendingAcks.remove(requestId)
        }
    }

    private suspend fun ensureWebSocket(wsUrl: String, sessionToken: String): WebSocket? {
        val current = activeWebSocket
        if (current != null && activeWebSocketUrl == wsUrl) {
            return current
        }

        return wsMutex.withLock {
            val existing = activeWebSocket
            if (existing != null && activeWebSocketUrl == wsUrl) {
                return@withLock existing
            }

            resetWebSocket()
            val openSignal = CompletableDeferred<Boolean>()
            val requestBuilder = Request.Builder().url(wsUrl)
            if (sessionToken.isNotBlank()) {
                requestBuilder.header("Authorization", "Bearer $sessionToken")
            }

            val ws = bridgeClient.newWebSocket(
                requestBuilder.build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        TelemetryBus.logInfo("PROTO", "Connected to local protocol bridge ($wsUrl)")
                        openSignal.complete(true)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        handleBridgeAckFrame(text)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        lastProtocolError = "Unable to connect to WebSocket bridge at $wsUrl (${t.message ?: "connection failed"})"
                        openSignal.complete(false)
                        if (activeWebSocket === webSocket) {
                            activeWebSocket = null
                            activeWebSocketUrl = null
                        }
                        pendingAcks.values.forEach { it.complete(false) }
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        if (activeWebSocket === webSocket) {
                            activeWebSocket = null
                            activeWebSocketUrl = null
                        }
                    }
                }
            )

            val opened = withTimeoutOrNull(BRIDGE_CONNECT_TIMEOUT_MS) { openSignal.await() } == true
            if (opened) {
                activeWebSocket = ws
                activeWebSocketUrl = wsUrl
                ws
            } else {
                ws.cancel()
                null
            }
        }
    }

    private fun handleBridgeAckFrame(text: String) {
        try {
            val obj = json.parseToJsonElement(text).jsonObject
            val id = obj["id"]?.jsonPrimitive?.content.orEmpty()
            val ok = obj["ok"]?.jsonPrimitive?.content?.toBooleanStrictOrNull()
                ?: (obj["status"]?.jsonPrimitive?.content?.lowercase() in setOf("ok", "sent", "success"))
            if (!ok) {
                lastProtocolError = obj["error"]?.jsonPrimitive?.content ?: "Bridge rejected message"
            }
            if (id.isNotEmpty()) {
                pendingAcks[id]?.complete(ok)
            } else {
                pendingAcks.values.firstOrNull()?.complete(ok)
            }
        } catch (_: Exception) {
            val simpleOk = text.contains("ok", ignoreCase = true) || text.contains("sent", ignoreCase = true)
            pendingAcks.values.firstOrNull()?.complete(simpleOk)
        }
    }

    private fun sendViaHttpPost(
        baseUrl: String,
        payload: String,
        sessionToken: String
    ): Boolean {
        val targetUrl = if (baseUrl.endsWith("/send", ignoreCase = true)) {
            baseUrl
        } else {
            "${baseUrl.trimEnd('/')}/send"
        }

        val connectMsg = "[BRIDGE] Attempting to connect to: $targetUrl"
        TelemetryBus.logInfo("BRIDGE", connectMsg)
        Log.i(TAG, connectMsg)

        val reqBuilder = Request.Builder()
            .url(targetUrl)
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Content-Type", "application/json")
        if (sessionToken.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $sessionToken")
        }

        bridgeClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                lastProtocolError = "Bridge HTTP ${resp.code}: ${resp.message}"
                return false
            }
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) return true
            return try {
                val obj = json.parseToJsonElement(body).jsonObject
                val ok = obj["ok"]?.jsonPrimitive?.content?.toBooleanStrictOrNull()
                    ?: (obj["status"]?.jsonPrimitive?.content?.lowercase() !in setOf("error", "failed"))
                if (!ok) {
                    lastProtocolError = obj["error"]?.jsonPrimitive?.content ?: "Bridge rejected HTTP send"
                }
                ok
            } catch (_: Exception) {
                true
            }
        }
    }

    private fun resetWebSocket() {
        try {
            activeWebSocket?.close(1000, "Resetting connection")
        } catch (_: Exception) {
        } finally {
            activeWebSocket = null
            activeWebSocketUrl = null
        }
    }

    fun close() {
        pendingAcks.values.forEach { it.complete(false) }
        pendingAcks.clear()
        resetWebSocket()
    }

    companion object {
        private const val TAG = "ProtocolAutomation"
        private const val BRIDGE_CONNECT_TIMEOUT_MS = 350L
        private const val BRIDGE_IO_TIMEOUT_MS = 450L
        private const val BRIDGE_CALL_TIMEOUT_MS = 490L
        private const val BRIDGE_ACK_WAIT_MS = 420L

        fun normalizePlatform(rawPlatform: String): String {
            val lower = rawPlatform.trim().lowercase()
            return when {
                lower.contains("whatsapp") -> "whatsapp"
                lower.contains("telegram") || lower.contains("nekogram") -> "telegram"
                lower.contains("messenger") || lower.contains("facebook.orca") || lower.contains("facebook.mlite") -> "messenger"
                else -> lower
            }
        }
    }
}
