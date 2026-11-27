package com.example

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.SecurePreferencesManager
import com.example.data.remote.NetworkModule
import com.example.presentation.MainViewModel
import com.example.service.DeviceActionPayload
import com.example.ui.MainScreen
import com.example.ui.theme.TheHiveMindTheme
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import java.net.InetSocketAddress
import java.net.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class ExampleRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `read app_name from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("The Hive Mind", appName)
    }

    @Test
    fun `network module applies dynamic proxy from preferences`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SecurePreferencesManager(context)
        val networkModule = NetworkModule(prefs)

        prefs.saveSettings(
            groqApiKey = "gsk_test",
            proxyIp = "",
            proxyPort = "",
            systemPrompt = "test",
            modelName = "llama-3.3-70b-versatile"
        )
        val directClient = networkModule.getOkHttpClient()
        assertEquals(Proxy.NO_PROXY, directClient.proxy)

        prefs.saveSettings(
            groqApiKey = "gsk_test",
            proxyIp = "10.0.2.2",
            proxyPort = "8888",
            systemPrompt = "test",
            modelName = "llama-3.3-70b-versatile"
        )
        val proxiedClient = networkModule.getOkHttpClient()
        assertNotSame(directClient, proxiedClient)
        assertEquals(Proxy.Type.HTTP, proxiedClient.proxy?.type())
        val addr = proxiedClient.proxy?.address() as InetSocketAddress
        assertEquals("10.0.2.2", addr.hostString)
        assertEquals(8888, addr.port)
    }

    @Test
    fun `action payload deserializes shizuku_tap and type_text`() {
        val json = Json { ignoreUnknownKeys = true }
        val tap = json.decodeFromString<DeviceActionPayload>(
            """{"action": "shizuku_tap", "x": 500, "y": 1000}"""
        )
        assertEquals("shizuku_tap", tap.action)
        assertEquals(500, tap.x)
        assertEquals(1000, tap.y)

        val type = json.decodeFromString<DeviceActionPayload>(
            """{"action": "type_text", "text": "hello"}"""
        )
        assertEquals("type_text", type.action)
        assertEquals("hello", type.text)
    }

    @Test
    fun `main screen navigates across dashboard settings and memory tabs`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val viewModel = MainViewModel(app)

        composeRule.setContent {
            TheHiveMindTheme {
                MainScreen(viewModel = viewModel)
            }
        }

        composeRule.onNodeWithTag("start_entity_button").assertIsDisplayed()
        composeRule.onNodeWithTag("objective_input").performTextInput("Inspect screen")

        composeRule.onNodeWithTag("nav_tab_settings").performClick()
        composeRule.onNodeWithTag("groq_api_key_input").assertIsDisplayed()
        composeRule.onNodeWithTag("proxy_ip_input").assertIsDisplayed()
        composeRule.onNodeWithTag("tts_enabled_switch").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_tab_memory").performClick()
        composeRule.onNodeWithTag("memory_directive_input").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_tab_dashboard").performClick()
        composeRule.onNodeWithTag("start_entity_button").assertIsDisplayed()
    }

    @Test
    fun `groq chat request serializes tools type function and tool_choice auto`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SecurePreferencesManager(context)
        val networkModule = NetworkModule(prefs)

        val request = com.example.data.remote.GroqChatRequest(
            model = "llama-3.3-70b-versatile",
            messages = listOf(
                com.example.data.remote.GroqMessage(role = "system", content = "sys"),
                com.example.data.remote.GroqMessage(role = "user", content = "search news")
            ),
            temperature = 0.25,
            maxTokens = 1024,
            tools = listOf(
                com.example.data.remote.GroqTool(
                    type = "function",
                    function = com.example.data.remote.GroqToolFunction(
                        name = "search_web",
                        description = "Search the web for real-time information.",
                        parameters = kotlinx.serialization.json.buildJsonObject {
                            put("type", kotlinx.serialization.json.JsonPrimitive("object"))
                            put(
                                "properties",
                                kotlinx.serialization.json.buildJsonObject {
                                    put(
                                        "query",
                                        kotlinx.serialization.json.buildJsonObject {
                                            put("type", kotlinx.serialization.json.JsonPrimitive("string"))
                                            put("description", kotlinx.serialization.json.JsonPrimitive("The search query string."))
                                        }
                                    )
                                }
                            )
                            put(
                                "required",
                                kotlinx.serialization.json.buildJsonArray {
                                    add(kotlinx.serialization.json.JsonPrimitive("query"))
                                }
                            )
                        }
                    )
                )
            ),
            toolChoice = "auto"
        )

        val encoded = networkModule.json.encodeToString(
            com.example.data.remote.GroqChatRequest.serializer(),
            request
        )
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(encoded) as kotlinx.serialization.json.JsonObject
        assertEquals("auto", parsed["tool_choice"]?.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
        val toolsArr = parsed["tools"] as kotlinx.serialization.json.JsonArray
        val firstTool = toolsArr[0] as kotlinx.serialization.json.JsonObject
        assertEquals("function", (firstTool["type"] as kotlinx.serialization.json.JsonPrimitive).content)
        val fnObj = firstTool["function"] as kotlinx.serialization.json.JsonObject
        assertEquals("search_web", (fnObj["name"] as kotlinx.serialization.json.JsonPrimitive).content)
        val messagesArr = parsed["messages"] as kotlinx.serialization.json.JsonArray
        val userMsg = messagesArr[1] as kotlinx.serialization.json.JsonObject
        org.junit.Assert.assertFalse(userMsg.containsKey("tool_calls"))
        org.junit.Assert.assertFalse(userMsg.containsKey("tool_call_id"))
    }

    @Test
    fun `accessibility screen change detector requires more than 5 percent diff`() {
        val baseLines = (1..25).joinToString("\n") { "[TAP] \"Item $it\" @(200,${100 + it * 40})" }
        val minorChange = baseLines.replace("Item 1\"", "Item 1B\"") // 1/25 = 4% <= 5%
        val majorChange = baseLines
            .replace("Item 1\"", "Item 1B\"")
            .replace("Item 2\"", "Item 2B\"") // 2/25 = 8% > 5%

        org.junit.Assert.assertFalse(
            com.example.service.EntityAccessibilityService.hasSignificantScreenChange(baseLines, baseLines)
        )
        org.junit.Assert.assertFalse(
            com.example.service.EntityAccessibilityService.hasSignificantScreenChange(baseLines, minorChange)
        )
        org.junit.Assert.assertTrue(
            com.example.service.EntityAccessibilityService.hasSignificantScreenChange(baseLines, majorChange)
        )
    }

    @Test
    fun `repository retries gracefully on HTTP 429 and logs SYS cooldown`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SecurePreferencesManager(context)
        prefs.saveSettings(
            groqApiKey = "gsk_test_429",
            proxyIp = "",
            proxyPort = "",
            systemPrompt = "You are a helpful agent.",
            modelName = "llama-3.3-70b-versatile"
        )

        var callCount = 0
        val mock429Interceptor = okhttp3.Interceptor { chain ->
            callCount++
            if (callCount == 1) {
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(429)
                    .message("Too Many Requests")
                    .body(
                        """{"error":{"message":"Rate limit reached"}}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            } else {
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"id":"chatcmpl-1","choices":[{"index":0,"message":{"role":"assistant","content":"[STANDBY] Recovered after 429"},"finish_reason":"stop"}]}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            }
        }

        val networkModule = NetworkModule(prefs, extraInterceptor = mock429Interceptor)
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()

        val shizuku = com.example.service.ShizukuManager(context)
        val executor = com.example.service.ActionExecutor(shizuku)
        val repo = com.example.domain.repository.AIAgentRepository(
            chatDao = db.chatDao(),
            preferencesManager = prefs,
            networkModule = networkModule,
            webSearchEngine = com.example.data.remote.WebSearchEngine(networkModule),
            actionExecutor = executor,
            rateLimitCooldownMs = 10L
        )

        com.example.service.TelemetryBus.clear()
        val result = kotlinx.coroutines.runBlocking {
            repo.runReasoningLoop("Check status", includeScreenContext = false)
        }
        db.close()

        assertEquals(2, callCount)
        org.junit.Assert.assertTrue(result is com.example.domain.repository.ReasoningResult.Success)
        assertEquals(
            "[STANDBY] Recovered after 429",
            (result as com.example.domain.repository.ReasoningResult.Success).reply
        )
        org.junit.Assert.assertTrue(
            com.example.service.TelemetryBus.logs.value.any {
                it.tag == "SYS" && it.message.contains("Rate limit hit. Cooling down for ")
            }
        )
    }

    @Test
    fun `voice feedback manager sanitizes status updates and respects mute preference`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SecurePreferencesManager(context)
        val spokenList = mutableListOf<Pair<String, Boolean>>()

        val sink = object : com.example.service.TtsSpeechSink {
            override fun speak(utterance: String, flushQueue: Boolean) {
                spokenList.add(utterance to flushQueue)
            }

            override fun stop() {}
            override fun shutdown() {}
        }

        val voiceManager = com.example.service.VoiceFeedbackManager(context, prefs, customSink = sink)
        voiceManager.initialize()

        prefs.setTtsEnabled(true)
        voiceManager.speakStatus(
            "[STANDBY] Task complete. {\"action\": \"read_screen\"} See https://example.com [UPDATED SCREEN SNAPSHOT]\nextra",
            flushQueue = true
        )
        assertEquals(1, spokenList.size)
        assertEquals("Task complete. See", spokenList[0].first)
        assertEquals(true, spokenList[0].second)

        prefs.setTtsEnabled(false)
        voiceManager.speakStatus("Should not speak while muted")
        assertEquals(1, spokenList.size)
    }

    @Test
    fun `action executor parses batch json arrays and wrapper objects`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val executor = com.example.service.ActionExecutor(com.example.service.ShizukuManager(context))

        val arrayPayloads = executor.parseActionPayloads(
            """[{"action": "tap", "x": 500, "y": 1000}, {"action": "type_text", "text": "Hello"}]"""
        )
        assertEquals(2, arrayPayloads.size)
        assertEquals("tap", arrayPayloads[0].action)
        assertEquals(500, arrayPayloads[0].x)
        assertEquals("type_text", arrayPayloads[1].action)
        assertEquals("Hello", arrayPayloads[1].text)

        val wrapperPayloads = executor.parseActionPayloads(
            """{"actions": [{"action": "shizuku_swipe", "x1": 100, "y1": 800, "x2": 100, "y2": 200}, {"action": "click_text", "text": "About phone"}]}"""
        )
        assertEquals(2, wrapperPayloads.size)
        assertEquals("shizuku_swipe", wrapperPayloads[0].action)
        assertEquals("click_text", wrapperPayloads[1].action)
        assertEquals("About phone", wrapperPayloads[1].text)
    }

    @Test
    fun `md5 screen hash detects identical vs changed snapshots`() {
        val screenA = "ACTIVE_PACKAGE: com.android.settings\n[TAP] \"About phone\" @(500,1200)"
        val screenB = "ACTIVE_PACKAGE: com.android.settings\n[TAP] \"Model\" @(500,900)"

        val hashA = com.example.service.EntityAccessibilityService.computeScreenMd5(screenA)
        org.junit.Assert.assertTrue(hashA.length == 32)
        org.junit.Assert.assertFalse(
            com.example.service.EntityAccessibilityService.hasScreenHashChanged(hashA, screenA)
        )
        org.junit.Assert.assertTrue(
            com.example.service.EntityAccessibilityService.hasScreenHashChanged(hashA, screenB)
        )
    }

    @Test
    fun `repository applies exponential backoff on repeated HTTP 429 responses`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SecurePreferencesManager(context)
        prefs.saveSettings(
            groqApiKey = "gsk_test_backoff",
            proxyIp = "",
            proxyPort = "",
            systemPrompt = "You are a fast, fluid digital entity.",
            modelName = "llama-3.3-70b-versatile"
        )

        var callCount = 0
        val interceptor = okhttp3.Interceptor { chain ->
            callCount++
            if (callCount <= 2) {
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(429)
                    .message("Too Many Requests")
                    .body(
                        """{"error":{"message":"Rate limit reached"}}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            } else {
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"id":"chatcmpl-backoff","choices":[{"index":0,"message":{"role":"assistant","content":"[STANDBY] Backoff recovered"},"finish_reason":"stop"}]}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            }
        }

        val networkModule = NetworkModule(prefs, extraInterceptor = interceptor)
        val db = androidx.room.Room.inMemoryDatabaseBuilder(
            context,
            com.example.data.local.AppDatabase::class.java
        ).allowMainThreadQueries().build()

        val shizuku = com.example.service.ShizukuManager(context)
        val repo = com.example.domain.repository.AIAgentRepository(
            chatDao = db.chatDao(),
            preferencesManager = prefs,
            networkModule = networkModule,
            webSearchEngine = com.example.data.remote.WebSearchEngine(networkModule),
            actionExecutor = com.example.service.ActionExecutor(shizuku),
            rateLimitCooldownMs = 15_000L / 1000L // 15ms base -> 15ms, 30ms
        )

        val result = kotlinx.coroutines.runBlocking {
            repo.runReasoningLoop("Verify backoff", includeScreenContext = false)
        }
        db.close()

        assertEquals(3, callCount)
        org.junit.Assert.assertTrue(result is com.example.domain.repository.ReasoningResult.Success)
    }
}
