package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.LocalAIManager
import com.example.data.local.SecurePreferencesManager
import com.example.data.network.NetworkModule
import com.example.data.network.WebSearchEngine
import com.example.domain.models.AgentSettings
import com.example.domain.models.DeviceActionPayload
import com.example.domain.models.GroqChatRequest
import com.example.domain.models.GroqMessage
import com.example.domain.models.GroqTool
import com.example.domain.models.GroqToolFunction
import com.example.domain.models.InferenceRoute
import com.example.domain.models.LocalSlmStatus
import com.example.domain.models.ReasoningResult
import com.example.domain.repositories.AIReasoningEngine
import com.example.presentation.ui.MainScreen
import com.example.presentation.ui.theme.TheHiveMindTheme
import com.example.presentation.viewmodels.MainViewModel
import androidx.compose.ui.test.performScrollTo
import com.example.data.local.IncomingMessage
import com.example.data.remote.ProtocolAutomation
import com.example.domain.repositories.LocalResponseEngine
import com.example.domain.repositories.SkillManager
import com.example.services.ActionExecutor
import com.example.services.DigitalTwinCoordinator
import com.example.services.EntityNotificationListener
import com.example.services.ScreenReader
import com.example.services.ShizukuManager
import com.example.services.TtsSpeechSink
import com.example.services.VoiceFeedbackManager
import com.example.utils.TelemetryBus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import com.example.presentation.ui.screens.DashboardScreen
import com.example.presentation.viewmodels.MainUiState
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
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
    fun `action payload deserializes shizuku_tap type_text and wait ms`() {
        val json = Json { ignoreUnknownKeys = true }
        val tap = json.decodeFromString<DeviceActionPayload>(
            """{"action": "shizuku_tap", "x": 500, "y": 1000}"""
        )
        assertEquals("shizuku_tap", tap.action)
        assertEquals(500, tap.x)
        assertEquals(1000, tap.y)

        val wait = json.decodeFromString<DeviceActionPayload>(
            """{"action": "wait", "ms": 500}"""
        )
        assertEquals("wait", wait.action)
        assertEquals(500L, wait.ms)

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
        composeRule.onNodeWithTag("tts_enabled_switch").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("notification_listener_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("safe_mode_switch").performScrollTo().assertIsDisplayed()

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

        val request = GroqChatRequest(
            model = "llama-3.3-70b-versatile",
            messages = listOf(
                GroqMessage(role = "system", content = "sys"),
                GroqMessage(role = "user", content = "search news")
            ),
            temperature = 0.25,
            maxTokens = 1024,
            tools = listOf(
                GroqTool(
                    type = "function",
                    function = GroqToolFunction(
                        name = "search_web",
                        description = "Search the web for real-time information.",
                        parameters = buildJsonObject {
                            put("type", JsonPrimitive("object"))
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "query",
                                        buildJsonObject {
                                            put("type", JsonPrimitive("string"))
                                            put("description", JsonPrimitive("The search query string."))
                                        }
                                    )
                                }
                            )
                            put(
                                "required",
                                buildJsonArray {
                                    add(JsonPrimitive("query"))
                                }
                            )
                        }
                    )
                )
            ),
            toolChoice = "auto"
        )

        val encoded = networkModule.json.encodeToString(GroqChatRequest.serializer(), request)
        val parsed = Json.parseToJsonElement(encoded) as JsonObject
        assertEquals("auto", parsed["tool_choice"]?.let { (it as JsonPrimitive).content })
        val toolsArr = parsed["tools"] as JsonArray
        val firstTool = toolsArr[0] as JsonObject
        assertEquals("function", (firstTool["type"] as JsonPrimitive).content)
        val fnObj = firstTool["function"] as JsonObject
        assertEquals("search_web", (fnObj["name"] as JsonPrimitive).content)
        val messagesArr = parsed["messages"] as JsonArray
        val userMsg = messagesArr[1] as JsonObject
        assertFalse(userMsg.containsKey("tool_calls"))
        assertFalse(userMsg.containsKey("tool_call_id"))
    }

    @Test
    fun `screen reader change detector requires more than 5 percent diff`() {
        val baseLines = (1..25).joinToString("\n") { "[TAP] \"Item $it\" @(200,${100 + it * 40})" }
        val minorChange = baseLines.replace("Item 1\"", "Item 1B\"")
        val majorChange = baseLines
            .replace("Item 1\"", "Item 1B\"")
            .replace("Item 2\"", "Item 2B\"")

        assertFalse(ScreenReader.hasSignificantScreenChange(baseLines, baseLines))
        assertFalse(ScreenReader.hasSignificantScreenChange(baseLines, minorChange))
        assertTrue(ScreenReader.hasSignificantScreenChange(baseLines, majorChange))
    }

    @Test
    fun `reasoning engine routes simple intents to local SLM with zero groq calls`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SecurePreferencesManager(context)
        prefs.saveSettings(
            groqApiKey = "",
            proxyIp = "",
            proxyPort = "",
            systemPrompt = "Test",
            modelName = "llama-3.3-70b-versatile"
        )

        var cloudCalls = 0
        val spyInterceptor = Interceptor { chain ->
            cloudCalls++
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(
                    """{"id":"chatcmpl-cloud","choices":[{"index":0,"message":{"role":"assistant","content":"Cloud reply"},"finish_reason":"stop"}]}"""
                        .toResponseBody("application/json".toMediaType())
                )
                .build()
        }

        val networkModule = NetworkModule(prefs, extraInterceptor = spyInterceptor)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val localAIManager = LocalAIManager(context, prefs)
        val screenReader = ScreenReader()
        val engine = AIReasoningEngine(
            chatDao = db.chatDao(),
            preferencesManager = prefs,
            localAIManager = localAIManager,
            networkModule = networkModule,
            webSearchEngine = WebSearchEngine(networkModule),
            actionExecutor = ActionExecutor(ShizukuManager(context), screenReader),
            screenReader = screenReader
        )

        assertEquals(InferenceRoute.LOCAL_SLM, engine.classifyIntent("hello"))
        assertEquals(InferenceRoute.LOCAL_SLM, engine.classifyIntent("status"))
        assertEquals(InferenceRoute.CLOUD_GROQ, engine.classifyIntent("open settings"))
        assertEquals(InferenceRoute.CLOUD_GROQ, engine.classifyIntent("search news"))

        val result = runBlocking {
            val slmStatus = localAIManager.initialize()
            assertEquals(LocalSlmStatus.FALLBACK_RULE_ENGINE, slmStatus)
            engine.runReasoningLoop(
                userInput = "hello",
                includeScreenContext = false,
                systemStatusSummary = "LocalSLM=OK"
            )
        }
        localAIManager.close()
        db.close()

        assertEquals(0, cloudCalls)
        assertTrue(result is ReasoningResult.Success)
        val success = result as ReasoningResult.Success
        assertEquals(InferenceRoute.LOCAL_SLM, success.route)
        assertTrue(success.reply.isNotBlank())
    }

    @Test
    fun `reasoning engine retries gracefully on HTTP 429 and logs SYS cooldown`() {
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
        val mock429Interceptor = Interceptor { chain ->
            callCount++
            if (callCount == 1) {
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(429)
                    .message("Too Many Requests")
                    .body(
                        """{"error":{"message":"Rate limit reached"}}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            } else {
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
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
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        val screenReader = ScreenReader()
        val engine = AIReasoningEngine(
            chatDao = db.chatDao(),
            preferencesManager = prefs,
            localAIManager = LocalAIManager(context, prefs),
            networkModule = networkModule,
            webSearchEngine = WebSearchEngine(networkModule),
            actionExecutor = ActionExecutor(ShizukuManager(context), screenReader),
            screenReader = screenReader,
            rateLimitCooldownMs = 10L
        )

        TelemetryBus.clear()
        val result = runBlocking {
            engine.runReasoningLoop("Open device settings", includeScreenContext = false)
        }
        db.close()

        assertEquals(2, callCount)
        assertTrue(result is ReasoningResult.Success)
        assertEquals(
            "[STANDBY] Recovered after 429",
            (result as ReasoningResult.Success).reply
        )
        assertTrue(
            TelemetryBus.logs.value.any {
                it.tag == "SYS" && it.message.contains("Rate limit hit. Cooling down for ")
            }
        )
    }

    @Test
    fun `voice feedback manager sanitizes status updates and respects mute preference`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SecurePreferencesManager(context)
        val spokenList = mutableListOf<Pair<String, Boolean>>()

        val sink = object : TtsSpeechSink {
            override fun speak(utterance: String, flushQueue: Boolean) {
                spokenList.add(utterance to flushQueue)
            }

            override fun stop() {}
            override fun shutdown() {}
        }

        val voiceManager = VoiceFeedbackManager(context, prefs, customSink = sink)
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
    fun `action executor executes chained wait actions sequentially`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val screenReader = ScreenReader()
        val executor = ActionExecutor(ShizukuManager(context), screenReader)

        val arrayPayloads = executor.parseActionPayloads(
            """[{"action": "tap", "x": 100, "y": 200}, {"action": "wait", "ms": 500}]"""
        )
        assertEquals(2, arrayPayloads.size)
        assertEquals("tap", arrayPayloads[0].action)
        assertEquals("wait", arrayPayloads[1].action)
        assertEquals(500L, arrayPayloads[1].ms)

        val batchResult = runBlocking {
            executor.executeJson("""[{"action": "wait", "ms": 25}, {"action": "wait", "ms": 30}]""")
        }
        assertTrue(batchResult.contains("Step 1 (wait): Waited 25ms."))
        assertTrue(batchResult.contains("Step 2 (wait): Waited 30ms."))
    }

    @Test
    fun `md5 screen hash detects identical vs changed snapshots`() {
        val screenA = "ACTIVE_PACKAGE: com.android.settings\n[TAP] \"About phone\" @(500,1200)"
        val screenB = "ACTIVE_PACKAGE: com.android.settings\n[TAP] \"Model\" @(500,900)"

        val hashA = ScreenReader.computeScreenMd5(screenA)
        assertTrue(hashA.length == 32)
        assertFalse(ScreenReader.hasScreenHashChanged(hashA, screenA))
        assertTrue(ScreenReader.hasScreenHashChanged(hashA, screenB))
    }

    @Test
    fun `reasoning engine applies exponential backoff on repeated HTTP 429 responses`() {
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
        val interceptor = Interceptor { chain ->
            callCount++
            if (callCount <= 2) {
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(429)
                    .message("Too Many Requests")
                    .body(
                        """{"error":{"message":"Rate limit reached"}}"""
                            .toResponseBody("application/json".toMediaType())
                    )
                    .build()
            } else {
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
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
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        val screenReader = ScreenReader()
        val engine = AIReasoningEngine(
            chatDao = db.chatDao(),
            preferencesManager = prefs,
            localAIManager = LocalAIManager(context, prefs),
            networkModule = networkModule,
            webSearchEngine = WebSearchEngine(networkModule),
            actionExecutor = ActionExecutor(ShizukuManager(context), screenReader),
            screenReader = screenReader,
            rateLimitCooldownMs = 15_000L / 1000L
        )

        val result = runBlocking {
            engine.runReasoningLoop("Inspect active app screen", includeScreenContext = false)
        }
        db.close()

        assertEquals(3, callCount)
        assertTrue(result is ReasoningResult.Success)
    }

    @Test
    fun `notification listener filters system packages persists messaging notifications and logs EAR`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        assertFalse(EntityNotificationListener.isSupportedMessagingPackage("android", context.packageName))
        assertFalse(EntityNotificationListener.isSupportedMessagingPackage("com.android.systemui", context.packageName))
        assertTrue(EntityNotificationListener.isSupportedMessagingPackage("com.whatsapp", context.packageName))
        assertTrue(EntityNotificationListener.isSupportedMessagingPackage("org.telegram.messenger", context.packageName))
        assertTrue(EntityNotificationListener.isSupportedMessagingPackage("com.facebook.orca", context.packageName))
        assertTrue(EntityNotificationListener.isSupportedMessagingPackage("com.instagram.android", context.packageName))

        TelemetryBus.clear()

        val captured = runBlocking {
            val ignored = EntityNotificationListener.captureAndPersistNotification(
                packageName = "com.android.systemui",
                senderName = "System UI",
                messageText = "USB debugging connected",
                dao = db.incomingMessageDao(),
                ownPackageName = context.packageName
            )
            assertEquals(null, ignored)

            val saved = EntityNotificationListener.captureAndPersistNotification(
                packageName = "com.whatsapp",
                senderName = "Omar",
                messageText = "Are we launching today?",
                timestamp = 1_700_000_000_000L,
                dao = db.incomingMessageDao(),
                ownPackageName = context.packageName
            )
            assertTrue(saved != null && saved.id > 0L)

            val emitted = EntityNotificationListener.incomingMessageFlow.first()
            assertEquals("Omar", emitted.sender)
            assertEquals("com.whatsapp", emitted.appPackage)
            assertEquals("Are we launching today?", emitted.message)
            assertFalse(emitted.isProcessed)

            val storedList = db.incomingMessageDao().getUnprocessedMessages()
            assertEquals(1, storedList.size)
            assertEquals("Omar", storedList[0].sender)
            saved
        }
        db.close()

        assertTrue(captured != null)
        assertTrue(
            TelemetryBus.logs.value.any {
                it.tag == "EAR" && it.message == "[EAR] Captured message from Omar on WhatsApp"
            }
        )
    }

    @Test
    fun `local response engine handles greetings and status checks without cloud calls`() {
        val localEngine = LocalResponseEngine()

        val enGreeting = localEngine.getLocalResponse("Hello!")
        assertTrue(enGreeting != null && enGreeting.contains("AI assistant"))

        val arGreeting = localEngine.getLocalResponse("مرحبا كيف حالك")
        assertTrue(arGreeting != null && arGreeting.contains("أيوب"))

        val status = localEngine.getLocalResponse("where is Ayoub?")
        assertEquals("Ayoub is sleeping/busy right now.", status)

        assertEquals(null, localEngine.getLocalResponse("What is 25 * 4?"))
        assertEquals(null, localEngine.getLocalResponse("Search latest Android AI news"))
        assertEquals(null, localEngine.getLocalResponse("Can you summarize our project architecture?"))
    }

    @Test
    fun `digital twin coordinator routes greeting locally in safe mode and escalates complex message to groq`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SecurePreferencesManager(context)
        prefs.saveSettings(
            groqApiKey = "gsk_test_twin",
            proxyIp = "",
            proxyPort = "",
            systemPrompt = "Digital Twin",
            modelName = "llama-3.3-70b-versatile",
            safeModeEnabled = true
        )

        var cloudCalls = 0
        val interceptor = Interceptor { chain ->
            cloudCalls++
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(
                    """{"id":"chatcmpl-twin","choices":[{"index":0,"message":{"role":"assistant","content":"25 multiplied by 4 is 100."},"finish_reason":"stop"}]}"""
                        .toResponseBody("application/json".toMediaType())
                )
                .build()
        }

        val networkModule = NetworkModule(prefs, extraInterceptor = interceptor)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val screenReader = ScreenReader()
        val shizuku = ShizukuManager(context)
        val actionExecutor = ActionExecutor(shizuku, screenReader)
        val reasoningEngine = AIReasoningEngine(
            chatDao = db.chatDao(),
            preferencesManager = prefs,
            localResponseEngine = LocalResponseEngine(),
            networkModule = networkModule,
            webSearchEngine = WebSearchEngine(networkModule),
            actionExecutor = actionExecutor,
            screenReader = screenReader
        )
        val coordinator = DigitalTwinCoordinator(
            context = context,
            preferencesManager = prefs,
            database = db,
            networkModule = networkModule,
            screenReader = screenReader,
            shizukuManager = shizuku,
            actionExecutor = actionExecutor,
            reasoningEngine = reasoningEngine,
            incomingMessageDao = db.incomingMessageDao()
        )

        runBlocking {
            // 1. Simple greeting -> LocalResponseEngine (0 Groq calls) + queued in Safe Mode
            val greetingMsg = IncomingMessage(
                id = 1L,
                sender = "Ali",
                appPackage = "com.whatsapp",
                message = "hi"
            )
            val localRes = coordinator.handleIncomingNotification(greetingMsg)
            assertTrue(localRes is ReasoningResult.Success)
            assertEquals(InferenceRoute.LOCAL_SLM, (localRes as ReasoningResult.Success).route)
            assertEquals(0, cloudCalls)
            assertEquals(1, coordinator.pendingDrafts.value.size)

            // 2. Complex math question -> Groq Cloud (1 call) + queued in Safe Mode
            val complexMsg = IncomingMessage(
                id = 2L,
                sender = "Sara",
                appPackage = "org.telegram.messenger",
                message = "What is 25 * 4?"
            )
            val cloudRes = coordinator.handleIncomingNotification(complexMsg)
            assertTrue(cloudRes is ReasoningResult.Success)
            assertEquals(InferenceRoute.CLOUD_GROQ, (cloudRes as ReasoningResult.Success).route)
            assertEquals(1, cloudCalls)
            assertEquals(2, coordinator.pendingDrafts.value.size)
            assertEquals("25 multiplied by 4 is 100.", coordinator.pendingDrafts.value[1].draftedReply)
        }
        db.close()
    }

    @Test
    fun `arabic reply copies to clipboard and fails gracefully without crash when accessibility is unavailable`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shizuku = ShizukuManager(context)
        val screenReader = ScreenReader()
        val executor = ActionExecutor(shizuku, screenReader, appContext = context)
        val arabicReply = "أيوب غير متاح حالياً، أنا مساعده الذكي. كيف يمكنني مساعدتك؟"

        TelemetryBus.clear()
        val (ok, message) = runBlocking {
            executor.sendReplyViaShizuku(
                appPackage = "com.whatsapp",
                sender = "Omar",
                replyText = arabicReply
            )
        }

        // In Robolectric Shizuku/Accessibility are inactive, so it must fail cleanly without NPE
        assertFalse(ok)
        assertTrue(message.isNotBlank())

        // ClipboardManager must still hold the Arabic text cleanly
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clipText = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        assertEquals(arabicReply, clipText)

        // Ensure [ERR] log entry was emitted
        assertTrue(TelemetryBus.logs.value.any { it.message.contains("[ERR]") })
    }

    @Test
    fun `notification listener posts silent low priority capture notification for new message`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val posted = EntityNotificationListener.postCapturedMessageNotification(context, "Omar")
        assertTrue(posted)

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val activeNotifications = shadowOf(nm).allNotifications
        assertTrue(activeNotifications.isNotEmpty())
        val contentText = activeNotifications.last().extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        assertEquals("Hive Mind captured a message from Omar", contentText)
    }

    @Test
    fun `dashboard screen displays clear reply error banner without crashing`() {
        composeRule.setContent {
            TheHiveMindTheme {
                DashboardScreen(
                    uiState = MainUiState(
                        lastReplyError = "[ERR] Failed to inject text. Check Accessibility permissions."
                    ),
                    onObjectiveChange = {},
                    onStartOrStopEntity = {},
                    onNavigateToSettings = {},
                    onRequestShizuku = {},
                    onOpenAccessibility = {},
                    onOpenOverlay = {},
                    onClearLogs = {}
                )
            }
        }

        composeRule.onNodeWithTag("reply_error_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("reply_error_accessibility_button").assertIsDisplayed()
        composeRule.onNodeWithText("[ERR] Failed to inject text. Check Accessibility permissions.").assertIsDisplayed()
    }

    @Test
    fun `protocol automation dispatches headless message under 500ms with encrypted session token`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SecurePreferencesManager(context)
        prefs.saveProtocolBridgeConfig(
            bridgeUrl = "http://127.0.0.1:8765",
            whatsappToken = "wa_encrypted_tok_123",
            telegramToken = "tg_encrypted_tok_456",
            messengerToken = "",
            enabled = true
        )

        var capturedAuth = ""
        var capturedBody = ""
        val customClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedAuth = req.header("Authorization").orEmpty()
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedBody = buf.readUtf8()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"ok":true}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val protocol = ProtocolAutomation(prefs, customClient)
        val ok = runBlocking {
            protocol.sendDirectMessage(
                platform = "com.whatsapp",
                recipientId = "201001234567@s.whatsapp.net",
                message = "مرحبا من الوكيل الصامت"
            )
        }

        assertTrue(ok)
        assertTrue(protocol.lastDispatchLatencyMs < 500L)
        assertEquals("Bearer wa_encrypted_tok_123", capturedAuth)
        assertTrue(capturedBody.contains("\"platform\":\"whatsapp\""))
        assertTrue(capturedBody.contains("مرحبا من الوكيل الصامت"))
    }

    @Test
    fun `skill manager executes read_pdf advanced_search and gracefully handles calendar permissions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SecurePreferencesManager(context)
        val interceptor = Interceptor { chain ->
            val url = chain.request().url.toString()
            val html = when {
                url.contains("duckduckgo.com") -> """
                    <html><body>
                    <div class="result"><a class="result__a" href="https://example.com/a">Article One</a><span class="result__snippet">First snippet</span></div>
                    <div class="result"><a class="result__a" href="https://example.com/b">Article Two</a><span class="result__snippet">Second snippet</span></div>
                    <div class="result"><a class="result__a" href="https://example.com/c">Article Three</a><span class="result__snippet">Third snippet</span></div>
                    </body></html>
                """.trimIndent()
                url.contains("/a") -> "<html><head><title>Page A</title></head><body><p>Deep content from URL A.</p></body></html>"
                url.contains("/b") -> "<html><head><title>Page B</title></head><body><p>Deep content from URL B.</p></body></html>"
                else -> "<html><head><title>Page C</title></head><body><p>Deep content from URL C.</p></body></html>"
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(html.toResponseBody("text/html".toMediaType()))
                .build()
        }

        val networkModule = NetworkModule(prefs, extraInterceptor = interceptor)
        val webSearchEngine = WebSearchEngine(networkModule)
        val shizuku = ShizukuManager(context)
        val protocol = ProtocolAutomation(prefs)
        val skillManager = SkillManager(context, shizuku, webSearchEngine, protocol)

        // 1. read_pdf test with synthetic PDF file
        val pdfFile = File(context.cacheDir, "sample_hive_test.pdf")
        pdfFile.writeText(
            """
            %PDF-1.4
            1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj
            2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj
            3 0 obj << /Type /Page /Parent 2 0 R /Contents 4 0 R >> endobj
            4 0 obj << /Length 44 >>
            stream
            BT (Hello Hive Mind PDF Summary) Tj ET
            endstream
            endobj
            %%EOF
            """.trimIndent()
        )

        runBlocking {
            val pdfReport = skillManager.executeSkill(
                SkillManager.SKILL_READ_PDF,
                """{"path":"${pdfFile.absolutePath}"}"""
            )
            assertTrue(pdfReport.contains("Hello Hive Mind PDF Summary"))

            // 2. advanced_search scrapes top 3 URLs via Jsoup
            val searchReport = skillManager.executeSkill(
                SkillManager.SKILL_ADVANCED_SEARCH,
                """{"query":"Hive Mind AI","max_urls":3}"""
            )
            assertTrue(searchReport.contains("Deep content from URL A."))
            assertTrue(searchReport.contains("Deep content from URL B."))
            assertTrue(searchReport.contains("Deep content from URL C."))

            // 3. manage_calendar without runtime permission returns helpful message without crashing
            val calReport = skillManager.executeSkill(
                SkillManager.SKILL_MANAGE_CALENDAR,
                """{"operation":"read"}"""
            )
            assertTrue(calReport.contains("READ_CALENDAR") || calReport.contains("Calendar"))
        }
        pdfFile.delete()
    }

    @Test
    fun `reasoning engine registers all Phase 6 skill tools and updated system prompt`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = SecurePreferencesManager(context)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val networkModule = NetworkModule(prefs)
        val webSearchEngine = WebSearchEngine(networkModule)
        val shizuku = ShizukuManager(context)
        val skillManager = SkillManager(context, shizuku, webSearchEngine)
        val engine = AIReasoningEngine(
            chatDao = db.chatDao(),
            preferencesManager = prefs,
            networkModule = networkModule,
            webSearchEngine = webSearchEngine,
            actionExecutor = ActionExecutor(shizuku, ScreenReader(), appContext = context),
            skillManager = skillManager
        )

        val toolNames = engine.buildToolDefinitions().map { it.function.name }
        assertTrue(toolNames.contains("read_pdf"))
        assertTrue(toolNames.contains("manage_calendar"))
        assertTrue(toolNames.contains("system_control"))
        assertTrue(toolNames.contains("advanced_search"))
        assertTrue(toolNames.contains("send_direct_message"))
        assertTrue(AgentSettings.DEFAULT_SYSTEM_PROMPT.contains("read_pdf"))
        assertTrue(AgentSettings.DEFAULT_SYSTEM_PROMPT.contains("manage_calendar"))
        assertTrue(AgentSettings.DEFAULT_SYSTEM_PROMPT.contains("system_control"))
        assertTrue(AgentSettings.DEFAULT_SYSTEM_PROMPT.contains("advanced_search"))
        db.close()
    }

    @Test
    fun `protocol automation reads updated bridge url from encrypted preferences at connection time and logs attempt`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val writerPrefs = SecurePreferencesManager(context)
        writerPrefs.saveProtocolBridgeConfig(
            bridgeUrl = "ws://127.0.0.1:8765",
            whatsappToken = "tok_initial",
            telegramToken = "",
            messengerToken = "",
            enabled = true
        )

        // Separate SecurePreferencesManager instance simulating stale in-memory flow cache
        val bridgePrefs = SecurePreferencesManager(context)
        assertEquals("ws://127.0.0.1:8765", bridgePrefs.getSettings().protocolBridgeUrl)

        // User saves new IP in Settings via writerPrefs
        writerPrefs.saveProtocolBridgeConfig(
            bridgeUrl = "ws://192.168.156.127:8765",
            whatsappToken = "tok_updated",
            telegramToken = "",
            messengerToken = "",
            enabled = true
        )

        TelemetryBus.clear()
        val protocol = ProtocolAutomation(bridgePrefs)
        val ok = runBlocking {
            protocol.sendDirectMessage(
                platform = "whatsapp",
                recipientId = "12345@s.whatsapp.net",
                message = "Bridge URL update test"
            )
        }

        // No server is listening at 192.168.156.127:8765 in test, so send returns false,
        // but it MUST attempt the updated URL and log it — NOT ws://127.0.0.1:8765.
        assertFalse(ok)
        val logs = TelemetryBus.logs.value.map { it.message }
        assertTrue(logs.any { it.contains("[BRIDGE] Attempting to connect to: ws://192.168.156.127:8765") })
        assertTrue(protocol.lastProtocolError?.contains("192.168.156.127:8765") == true)
        assertFalse(logs.any { it.contains("127.0.0.1:8765") })
        protocol.close()
    }
}
