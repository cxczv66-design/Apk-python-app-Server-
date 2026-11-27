package com.example.data.remote

import com.example.data.local.SecurePreferencesManager
import com.example.service.TelemetryBus
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

class NetworkModule(
    private val preferencesManager: SecurePreferencesManager,
    private val extraInterceptor: Interceptor? = null
) {
    @OptIn(ExperimentalSerializationApi::class)
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = true
    }

    private data class ProxyKey(val ip: String, val port: Int?)

    @Volatile
    private var cachedProxyKey: ProxyKey? = null

    @Volatile
    private var cachedOkHttpClient: OkHttpClient? = null

    @Volatile
    private var cachedGroqApi: GroqApi? = null

    @Synchronized
    fun getOkHttpClient(): OkHttpClient {
        val settings = preferencesManager.getSettings()
        val desiredKey = if (settings.hasValidProxy) {
            ProxyKey(settings.proxyIp.trim(), settings.parsedProxyPort)
        } else {
            ProxyKey("", null)
        }

        val currentClient = cachedOkHttpClient
        if (currentClient != null && cachedProxyKey == desiredKey) {
            return currentClient
        }

        val loggingInterceptor = HttpLoggingInterceptor { message ->
            TelemetryBus.logDebug("HTTP", message.take(500))
        }.apply {
            level = HttpLoggingInterceptor.Level.BASIC
        }

        val builder = OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .addInterceptor(loggingInterceptor)

        if (extraInterceptor != null) {
            builder.addInterceptor(extraInterceptor)
        }

        if (desiredKey.ip.isNotEmpty() && desiredKey.port != null) {
            val proxy = Proxy(
                Proxy.Type.HTTP,
                InetSocketAddress(desiredKey.ip, desiredKey.port)
            )
            builder.proxy(proxy)
            TelemetryBus.logInfo("NET", "Applying dynamic HTTP proxy ${desiredKey.ip}:${desiredKey.port}")
        } else {
            builder.proxy(Proxy.NO_PROXY)
            if (cachedProxyKey != null && cachedProxyKey != desiredKey) {
                TelemetryBus.logInfo("NET", "Proxy disabled; switching to direct network route")
            }
        }

        return builder.build().also { client ->
            cachedProxyKey = desiredKey
            cachedOkHttpClient = client
            cachedGroqApi = null
        }
    }

    @Synchronized
    fun getGroqApi(): GroqApi {
        val client = getOkHttpClient()
        val existingApi = cachedGroqApi
        if (existingApi != null) {
            return existingApi
        }

        val retrofit = Retrofit.Builder()
            .baseUrl(GROQ_BASE_URL)
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()

        return retrofit.create(GroqApi::class.java).also {
            cachedGroqApi = it
        }
    }

    companion object {
        private const val GROQ_BASE_URL = "https://api.groq.com/"
    }
}
