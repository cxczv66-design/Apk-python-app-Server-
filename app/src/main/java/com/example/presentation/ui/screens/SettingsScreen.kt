package com.example.presentation.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.models.AgentSettings
import com.example.presentation.ui.components.CyberGridBackdrop
import com.example.presentation.ui.components.CyberPanel
import com.example.presentation.ui.components.CyberStaggeredReveal
import com.example.presentation.ui.theme.AcidEmerald
import com.example.presentation.ui.theme.CyberBorder
import com.example.presentation.ui.theme.CyberTextMuted
import com.example.presentation.ui.theme.CyberTextPrimary
import com.example.presentation.ui.theme.CyberTextSecondary
import com.example.presentation.ui.theme.CyberVoid
import com.example.presentation.ui.theme.ElectricMagenta
import com.example.presentation.ui.theme.JetBrainsMonoFontFamily
import com.example.presentation.ui.theme.NeonCyan
import com.example.presentation.viewmodels.MainUiState

@Composable
fun SettingsScreen(
    uiState: MainUiState,
    onSaveSettings: (
        groqApiKey: String,
        proxyIp: String,
        proxyPort: String,
        systemPrompt: String,
        modelName: String
    ) -> Unit,
    onRequestShizuku: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenNotificationListener: () -> Unit = {},
    onToggleSafeMode: (Boolean) -> Unit = {},
    onToggleProtocolBridge: (Boolean) -> Unit = {},
    onSaveProtocolBridgeConfig: (
        bridgeUrl: String,
        whatsappToken: String,
        telegramToken: String,
        messengerToken: String,
        enabled: Boolean
    ) -> Unit = { _, _, _, _, _ -> },
    onToggleTts: (Boolean) -> Unit = {},
    onTestVoice: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settings = uiState.settings
    var apiKey by rememberSaveable { mutableStateOf(settings.groqApiKey) }
    var proxyIp by rememberSaveable { mutableStateOf(settings.proxyIp) }
    var proxyPort by rememberSaveable { mutableStateOf(settings.proxyPort) }
    var modelName by rememberSaveable { mutableStateOf(settings.modelName) }
    var systemPrompt by rememberSaveable { mutableStateOf(settings.systemPrompt) }
    var bridgeUrl by rememberSaveable { mutableStateOf(settings.protocolBridgeUrl) }
    var whatsappToken by rememberSaveable { mutableStateOf(settings.whatsappSessionToken) }
    var telegramToken by rememberSaveable { mutableStateOf(settings.telegramSessionToken) }
    var messengerToken by rememberSaveable { mutableStateOf(settings.messengerSessionToken) }
    var showApiKey by remember { mutableStateOf(false) }

    var hasCalendarPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
                PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val calendarPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        hasCalendarPermission = grants[Manifest.permission.READ_CALENDAR] == true &&
            grants[Manifest.permission.WRITE_CALENDAR] == true
    }

    LaunchedEffect(settings) {
        if (apiKey.isEmpty() && settings.groqApiKey.isNotEmpty()) apiKey = settings.groqApiKey
        if (proxyIp.isEmpty() && settings.proxyIp.isNotEmpty()) proxyIp = settings.proxyIp
        if (proxyPort.isEmpty() && settings.proxyPort.isNotEmpty()) proxyPort = settings.proxyPort
        if (modelName.isEmpty()) modelName = settings.modelName
        if (systemPrompt.isEmpty()) systemPrompt = settings.systemPrompt
        if (bridgeUrl.isEmpty() && settings.protocolBridgeUrl.isNotEmpty()) bridgeUrl = settings.protocolBridgeUrl
        if (whatsappToken.isEmpty() && settings.whatsappSessionToken.isNotEmpty()) whatsappToken = settings.whatsappSessionToken
        if (telegramToken.isEmpty() && settings.telegramSessionToken.isNotEmpty()) telegramToken = settings.telegramSessionToken
        if (messengerToken.isEmpty() && settings.messengerSessionToken.isNotEmpty()) messengerToken = settings.messengerSessionToken
    }

    val saveInteraction = remember { MutableInteractionSource() }
    val savePressed by saveInteraction.collectIsPressedAsState()
    val saveScale by animateFloatAsState(
        targetValue = if (savePressed) 0.97f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "saveButtonScale"
    )

    val isProxyValid = proxyIp.trim().isNotEmpty() &&
        (proxyPort.trim().toIntOrNull() in 1..65535)

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = NeonCyan,
        unfocusedBorderColor = CyberBorder,
        focusedLabelColor = NeonCyan,
        unfocusedLabelColor = CyberTextSecondary,
        focusedTextColor = CyberTextPrimary,
        unfocusedTextColor = CyberTextPrimary,
        cursorColor = NeonCyan
    )

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        CyberGridBackdrop()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            CyberStaggeredReveal(delayMillis = 0) {
                Text(
                    text = "NEURAL & PROXY CONFIGURATION",
                    style = MaterialTheme.typography.headlineSmall,
                    color = NeonCyan
                )
            }

            // API & Model Panel
            CyberStaggeredReveal(delayMillis = 50) {
                CyberPanel(
                    accentColor = if (apiKey.isNotBlank()) AcidEmerald.copy(alpha = 0.5f) else CyberBorder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Security,
                            contentDescription = null,
                            tint = AcidEmerald,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "ENCRYPTED CREDENTIALS (AES-256)",
                            style = MaterialTheme.typography.titleSmall,
                            color = AcidEmerald
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text(stringResource(R.string.label_groq_api_key)) },
                        placeholder = { Text("gsk_...", color = CyberTextMuted) },
                        leadingIcon = {
                            Icon(Icons.Filled.Key, contentDescription = null, tint = NeonCyan)
                        },
                        trailingIcon = {
                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                AnimatedContent(
                                    targetState = showApiKey,
                                    transitionSpec = {
                                        fadeIn(tween(150)) togetherWith fadeOut(tween(150))
                                    },
                                    label = "visibilityIcon"
                                ) { visible ->
                                    Icon(
                                        imageVector = if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                        contentDescription = if (visible) "Hide API Key" else "Show API Key",
                                        tint = CyberTextSecondary
                                    )
                                }
                            }
                        },
                        visualTransformation = if (showApiKey) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        singleLine = true,
                        colors = fieldColors,
                        textStyle = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("groq_api_key_input")
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = modelName,
                        onValueChange = { modelName = it },
                        label = { Text(stringResource(R.string.label_model_id)) },
                        placeholder = {
                            Text(AgentSettings.DEFAULT_MODEL_NAME, color = CyberTextMuted)
                        },
                        leadingIcon = {
                            Icon(Icons.Filled.Memory, contentDescription = null, tint = NeonCyan)
                        },
                        singleLine = true,
                        colors = fieldColors,
                        textStyle = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("model_id_input")
                    )
                }
            }

            // Dynamic Proxy Panel
            CyberStaggeredReveal(delayMillis = 100) {
                CyberPanel(
                    accentColor = if (isProxyValid) NeonCyan.copy(alpha = 0.6f) else CyberBorder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Language,
                            contentDescription = null,
                            tint = NeonCyan,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "DYNAMIC HTTP PROXY ROUTING",
                            style = MaterialTheme.typography.titleSmall,
                            color = NeonCyan
                        )
                    }

                    AnimatedVisibility(
                        visible = isProxyValid,
                        enter = expandVertically(tween(220)) + fadeIn(tween(220)),
                        exit = shrinkVertically(tween(180)) + fadeOut(tween(160))
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = NeonCyan.copy(alpha = 0.10f),
                            border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp)
                        ) {
                            Text(
                                text = "PROXY ARMED // ${proxyIp.trim()}:${proxyPort.trim()}",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = NeonCyan,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = proxyIp,
                            onValueChange = { proxyIp = it },
                            label = { Text(stringResource(R.string.label_proxy_ip)) },
                            placeholder = { Text("127.0.0.1", color = CyberTextMuted) },
                            singleLine = true,
                            colors = fieldColors,
                            textStyle = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .weight(2f)
                                .testTag("proxy_ip_input")
                        )

                        OutlinedTextField(
                            value = proxyPort,
                            onValueChange = { input ->
                                proxyPort = input.filter { it.isDigit() }.take(5)
                            },
                            label = { Text(stringResource(R.string.label_proxy_port)) },
                            placeholder = { Text("8080", color = CyberTextMuted) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = fieldColors,
                            textStyle = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("proxy_port_input")
                        )
                    }
                }
            }

            // System Prompt Panel
            CyberStaggeredReveal(delayMillis = 150) {
                CyberPanel(
                    accentColor = CyberBorder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "ENTITY PERSONALITY & DIRECTIVES",
                        style = MaterialTheme.typography.titleSmall,
                        color = ElectricMagenta
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = systemPrompt,
                        onValueChange = { systemPrompt = it },
                        label = { Text(stringResource(R.string.label_system_prompt)) },
                        minLines = 6,
                        maxLines = 12,
                        colors = fieldColors,
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = JetBrainsMonoFontFamily
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("system_prompt_input")
                    )
                }
            }

            // Voice Telemetry (TTS) Panel
            CyberStaggeredReveal(delayMillis = 175) {
                CyberPanel(
                    accentColor = if (settings.ttsEnabled) NeonCyan.copy(alpha = 0.5f) else CyberBorder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = if (settings.ttsEnabled) {
                                    Icons.Filled.RecordVoiceOver
                                } else {
                                    Icons.Filled.VolumeOff
                                },
                                contentDescription = null,
                                tint = if (settings.ttsEnabled) NeonCyan else CyberTextSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                            Column {
                                Text(
                                    text = stringResource(R.string.label_tts_enabled),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (settings.ttsEnabled) NeonCyan else CyberTextPrimary
                                )
                                Text(
                                    text = stringResource(R.string.desc_tts_enabled),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CyberTextSecondary
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Switch(
                            checked = settings.ttsEnabled,
                            onCheckedChange = onToggleTts,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = CyberVoid,
                                checkedTrackColor = NeonCyan,
                                uncheckedThumbColor = CyberTextSecondary,
                                uncheckedTrackColor = CyberBorder
                            ),
                            modifier = Modifier.testTag("tts_enabled_switch")
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedButton(
                        onClick = onTestVoice,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("test_voice_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.RecordVoiceOver,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.action_test_voice),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }

            CyberStaggeredReveal(delayMillis = 195) {
                Button(
                    onClick = {
                        val bridgeDirty = bridgeUrl.trim() != settings.protocolBridgeUrl.trim() ||
                            whatsappToken.trim() != settings.whatsappSessionToken.trim() ||
                            telegramToken.trim() != settings.telegramSessionToken.trim() ||
                            messengerToken.trim() != settings.messengerSessionToken.trim()
                        if (bridgeDirty) {
                            onSaveProtocolBridgeConfig(
                                bridgeUrl,
                                whatsappToken,
                                telegramToken,
                                messengerToken,
                                settings.protocolBridgeEnabled
                            )
                        }
                        onSaveSettings(apiKey, proxyIp, proxyPort, systemPrompt, modelName)
                    },
                    interactionSource = saveInteraction,
                    shape = MaterialTheme.shapes.medium,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NeonCyan,
                        contentColor = CyberVoid
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .scale(saveScale)
                        .testTag("save_settings_button")
                ) {
                    Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.action_save_settings),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Device Control Bridges
            CyberStaggeredReveal(delayMillis = 230) {
                CyberPanel(
                    accentColor = CyberBorder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "HARDWARE & SYSTEM BRIDGES",
                        style = MaterialTheme.typography.titleSmall,
                        color = CyberTextSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onRequestShizuku,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("settings_shizuku_button")
                        ) {
                            Text(
                                text = if (uiState.shizukuState.isReady) "Shizuku OK" else "Link Shizuku",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        OutlinedButton(
                            onClick = onOpenAccessibility,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("settings_accessibility_button")
                        ) {
                            Text(
                                text = if (uiState.isAccessibilityEnabled) "Access OK" else "Accessibility",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        OutlinedButton(
                            onClick = onOpenOverlay,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("settings_overlay_button")
                        ) {
                            Text(
                                text = if (uiState.isOverlayGranted) "Overlay OK" else "Overlay",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (uiState.isNotificationListenerEnabled) {
                            AcidEmerald.copy(alpha = 0.08f)
                        } else {
                            ElectricMagenta.copy(alpha = 0.08f)
                        },
                        border = BorderStroke(
                            1.dp,
                            if (uiState.isNotificationListenerEnabled) {
                                AcidEmerald.copy(alpha = 0.5f)
                            } else {
                                ElectricMagenta.copy(alpha = 0.5f)
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = if (uiState.isNotificationListenerEnabled) {
                                            Icons.Filled.NotificationsActive
                                        } else {
                                            Icons.Filled.NotificationsOff
                                        },
                                        contentDescription = null,
                                        tint = if (uiState.isNotificationListenerEnabled) {
                                            AcidEmerald
                                        } else {
                                            ElectricMagenta
                                        },
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Column {
                                        Text(
                                            text = stringResource(R.string.label_notification_listener),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = if (uiState.isNotificationListenerEnabled) {
                                                AcidEmerald
                                            } else {
                                                ElectricMagenta
                                            }
                                        )
                                        Text(
                                            text = stringResource(R.string.desc_notification_listener),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = CyberTextSecondary
                                        )
                                    }
                                }

                                Text(
                                    text = if (uiState.isNotificationListenerEnabled) "GRANTED" else "DENIED",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (uiState.isNotificationListenerEnabled) {
                                        AcidEmerald
                                    } else {
                                        ElectricMagenta
                                    }
                                )
                            }

                            if (!uiState.isNotificationListenerEnabled) {
                                Button(
                                    onClick = onOpenNotificationListener,
                                    shape = MaterialTheme.shapes.small,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = NeonCyan,
                                        contentColor = CyberVoid
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("notification_listener_button")
                                ) {
                                    Text(
                                        text = stringResource(R.string.action_grant_notification_listener),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            } else {
                                OutlinedButton(
                                    onClick = onOpenNotificationListener,
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("notification_listener_button")
                                ) {
                                    Text(
                                        text = stringResource(R.string.action_manage_notification_listener),
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (settings.safeModeEnabled) {
                            AcidEmerald.copy(alpha = 0.08f)
                        } else {
                            CyberBorder.copy(alpha = 0.25f)
                        },
                        border = BorderStroke(
                            1.dp,
                            if (settings.safeModeEnabled) AcidEmerald.copy(alpha = 0.5f) else CyberBorder
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.label_safe_mode),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (settings.safeModeEnabled) AcidEmerald else CyberTextPrimary
                                )
                                Text(
                                    text = stringResource(R.string.desc_safe_mode),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CyberTextSecondary
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Switch(
                                checked = settings.safeModeEnabled,
                                onCheckedChange = onToggleSafeMode,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = CyberVoid,
                                    checkedTrackColor = AcidEmerald,
                                    uncheckedThumbColor = CyberTextSecondary,
                                    uncheckedTrackColor = CyberBorder
                                ),
                                modifier = Modifier.testTag("safe_mode_switch")
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedButton(
                        onClick = {
                            calendarPermissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.READ_CALENDAR,
                                    Manifest.permission.WRITE_CALENDAR
                                )
                            )
                        },
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("calendar_permission_button")
                    ) {
                        Text(
                            text = if (hasCalendarPermission) {
                                "Calendar Skill OK"
                            } else {
                                stringResource(R.string.action_grant_calendar)
                            },
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }

            // Headless Protocol Bridge & Encrypted Session Tokens
            CyberStaggeredReveal(delayMillis = 260) {
                CyberPanel(
                    accentColor = if (settings.protocolBridgeEnabled) NeonCyan.copy(alpha = 0.65f) else CyberBorder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.label_protocol_bridge),
                                style = MaterialTheme.typography.titleSmall,
                                color = if (settings.protocolBridgeEnabled) NeonCyan else CyberTextPrimary
                            )
                            Text(
                                text = stringResource(R.string.desc_protocol_bridge),
                                style = MaterialTheme.typography.bodySmall,
                                color = CyberTextSecondary
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Switch(
                            checked = settings.protocolBridgeEnabled,
                            onCheckedChange = onToggleProtocolBridge,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = CyberVoid,
                                checkedTrackColor = NeonCyan,
                                uncheckedThumbColor = CyberTextSecondary,
                                uncheckedTrackColor = CyberBorder
                            ),
                            modifier = Modifier.testTag("protocol_bridge_switch")
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = bridgeUrl,
                        onValueChange = { bridgeUrl = it },
                        label = { Text(stringResource(R.string.label_protocol_bridge_url)) },
                        placeholder = { Text(AgentSettings.DEFAULT_PROTOCOL_BRIDGE_URL, color = CyberTextMuted) },
                        singleLine = true,
                        colors = fieldColors,
                        textStyle = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("protocol_bridge_url_input")
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = whatsappToken,
                        onValueChange = { whatsappToken = it },
                        label = { Text(stringResource(R.string.label_whatsapp_token)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        colors = fieldColors,
                        textStyle = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("whatsapp_token_input")
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = telegramToken,
                        onValueChange = { telegramToken = it },
                        label = { Text(stringResource(R.string.label_telegram_token)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        colors = fieldColors,
                        textStyle = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("telegram_token_input")
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = messengerToken,
                        onValueChange = { messengerToken = it },
                        label = { Text(stringResource(R.string.label_messenger_token)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        colors = fieldColors,
                        textStyle = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("messenger_token_input")
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedButton(
                        onClick = {
                            onSaveProtocolBridgeConfig(
                                bridgeUrl,
                                whatsappToken,
                                telegramToken,
                                messengerToken,
                                settings.protocolBridgeEnabled
                            )
                        },
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("save_protocol_bridge_button")
                    ) {
                        Text(
                            text = stringResource(R.string.action_save_protocol_bridge),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
