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
}
