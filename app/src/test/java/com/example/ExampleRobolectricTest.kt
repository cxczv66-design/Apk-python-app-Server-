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
}
