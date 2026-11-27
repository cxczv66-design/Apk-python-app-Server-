package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.presentation.ui.MainScreen
import com.example.presentation.ui.theme.CyberBorder
import com.example.presentation.ui.theme.CyberObsidian
import com.example.presentation.ui.theme.CyberTextPrimary
import com.example.presentation.ui.theme.CyberTextSecondary
import com.example.presentation.ui.theme.CyberVoid
import com.example.presentation.ui.theme.NeonCyan
import com.example.presentation.ui.theme.TheHiveMindTheme
import com.example.presentation.viewmodels.MainViewModel
import com.example.services.ScreenReader
import com.example.utils.TelemetryBus
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private var showBridgeSetupPrompt by mutableStateOf(false)
    private var hasPromptedBridgeSetup = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            TelemetryBus.logInfo("PERM", "Notification permission granted")
        } else {
            TelemetryBus.logWarn("PERM", "Notification permission denied; foreground indicator hidden")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        requestRuntimePermissionsOnStartup()
        initializeShizukuOnStartup()
        checkAccessibilityAndOverlayOnStartup()

        setContent {
            TheHiveMindTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()

                MainScreen(viewModel = viewModel)

                if (showBridgeSetupPrompt && (!uiState.isAccessibilityEnabled || !uiState.isOverlayGranted)) {
                    AlertDialog(
                        onDismissRequest = { showBridgeSetupPrompt = false },
                        containerColor = CyberObsidian,
                        titleContentColor = NeonCyan,
                        textContentColor = CyberTextPrimary,
                        title = {
                            Text(
                                text = "INITIALIZE DEVICE BRIDGES",
                                style = MaterialTheme.typography.titleMedium
                            )
                        },
                        text = {
                            val missing = buildList {
                                if (!uiState.isAccessibilityEnabled) {
                                    add("• Accessibility Bridge (EntityAccessibilityService) for reading UI trees and injecting text")
                                }
                                if (!uiState.isOverlayGranted) {
                                    add("• Display Over Other Apps (SYSTEM_ALERT_WINDOW) for autonomous overlay control")
                                }
                            }.joinToString("\n")

                            Text(
                                text = "Enable the following system bridges so The Hive Mind can perceive and control the device:\n\n$missing",
                                style = MaterialTheme.typography.bodyMedium,
                                color = CyberTextSecondary
                            )
                        },
                        confirmButton = {
                            if (!uiState.isAccessibilityEnabled) {
                                Button(
                                    onClick = {
                                        showBridgeSetupPrompt = false
                                        viewModel.openAccessibilitySettings()
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = NeonCyan,
                                        contentColor = CyberVoid
                                    )
                                ) {
                                    Text("Enable Accessibility")
                                }
                            } else {
                                Button(
                                    onClick = {
                                        showBridgeSetupPrompt = false
                                        viewModel.openOverlaySettings()
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = NeonCyan,
                                        contentColor = CyberVoid
                                    )
                                ) {
                                    Text("Grant Overlay")
                                }
                            }
                        },
                        dismissButton = {
                            if (!uiState.isOverlayGranted && !uiState.isAccessibilityEnabled) {
                                OutlinedButton(
                                    onClick = {
                                        showBridgeSetupPrompt = false
                                        viewModel.openOverlaySettings()
                                    },
                                    border = BorderStroke(1.dp, CyberBorder)
                                ) {
                                    Text("Overlay", color = CyberTextPrimary)
                                }
                            } else {
                                TextButton(onClick = { showBridgeSetupPrompt = false }) {
                                    Text("Later", color = CyberTextSecondary)
                                }
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshSystemPermissions()
    }

    private fun requestRuntimePermissionsOnStartup() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun initializeShizukuOnStartup() {
        viewModel.shizukuManager.initialize()
        try {
            if (Shizuku.pingBinder() &&
                !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
            ) {
                viewModel.requestShizukuPermission()
            }
        } catch (e: Exception) {
            TelemetryBus.logWarn("SHIZUKU", "Startup check skipped: ${e.message}")
        }
    }

    private fun checkAccessibilityAndOverlayOnStartup() {
        val accessibilityReady = ScreenReader.isAccessibilityServiceEnabledInSettings(this)
        val overlayReady = Settings.canDrawOverlays(this)
        if (!accessibilityReady) {
            TelemetryBus.logWarn(
                "ACCESS",
                "EntityAccessibilityService disabled — open Settings to enable"
            )
        }
        if (!overlayReady) {
            TelemetryBus.logWarn(
                "OVERLAY",
                "Overlay permission (SYSTEM_ALERT_WINDOW) not granted"
            )
        }
        if ((!accessibilityReady || !overlayReady) && !hasPromptedBridgeSetup) {
            hasPromptedBridgeSetup = true
            showBridgeSetupPrompt = true
        }
    }
}
