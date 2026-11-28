package com.example.presentation.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.models.LocalSlmStatus
import com.example.domain.models.PendingReplyDraft
import com.example.presentation.ui.components.CyberGridBackdrop
import com.example.presentation.ui.components.CyberPanel
import com.example.presentation.ui.components.CyberStaggeredReveal
import com.example.presentation.ui.components.NeuralWaveform
import com.example.presentation.ui.components.StatusNodeCard
import com.example.presentation.ui.components.TelemetryLogRow
import com.example.presentation.ui.theme.AcidEmerald
import com.example.presentation.ui.theme.CyberBorder
import com.example.presentation.ui.theme.CyberObsidian
import com.example.presentation.ui.theme.CyberTextMuted
import com.example.presentation.ui.theme.CyberTextPrimary
import com.example.presentation.ui.theme.CyberTextSecondary
import com.example.presentation.ui.theme.CyberVoid
import com.example.presentation.ui.theme.DangerCrimson
import com.example.presentation.ui.theme.JetBrainsMonoFontFamily
import com.example.presentation.ui.theme.NeonCyan
import com.example.presentation.viewmodels.MainUiState

@Composable
fun DashboardScreen(
    uiState: MainUiState,
    onObjectiveChange: (String) -> Unit,
    onStartOrStopEntity: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onRequestShizuku: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenOverlay: () -> Unit,
    onClearLogs: () -> Unit,
    onApproveDraft: (PendingReplyDraft) -> Unit = {},
    onDismissDraft: (PendingReplyDraft) -> Unit = {},
    onDismissReplyError: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val logListState = rememberLazyListState()

    LaunchedEffect(uiState.logs.size) {
        if (uiState.logs.isNotEmpty()) {
            logListState.animateScrollToItem(uiState.logs.lastIndex)
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "entityPulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.42f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )
    val sweepProgress by pulseTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "heroSweep"
    )
    val emptyIconScale by pulseTransition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400),
            repeatMode = RepeatMode.Reverse
        ),
        label = "emptyHubScale"
    )

    val ctaInteraction = remember { MutableInteractionSource() }
    val ctaPressed by ctaInteraction.collectIsPressedAsState()
    val ctaScale by animateFloatAsState(
        targetValue = if (ctaPressed) 0.97f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "ctaScale"
    )

    val ctaColor by animateColorAsState(
        targetValue = if (uiState.isEntityRunning) DangerCrimson else NeonCyan,
        animationSpec = tween(durationMillis = 260),
        label = "ctaColor"
    )

    val slmLabel = when (uiState.localSlmStatus) {
        LocalSlmStatus.MEDIAPIPE_READY -> "SLM:MEDIAPIPE"
        LocalSlmStatus.FALLBACK_RULE_ENGINE -> "SLM:FAST-LOCAL"
        LocalSlmStatus.ERROR -> "SLM:ERR"
        LocalSlmStatus.UNINITIALIZED -> "SLM:BOOT"
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        val isCompactHeight = maxHeight < 580.dp

        CyberGridBackdrop()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .then(
                    if (isCompactHeight) Modifier.verticalScroll(rememberScrollState())
                    else Modifier
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Animated Hero Header Card
            CyberStaggeredReveal(delayMillis = 0) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = CyberObsidian,
                    border = BorderStroke(
                        1.dp,
                        if (uiState.isEntityRunning) NeonCyan.copy(alpha = pulseAlpha) else CyberBorder
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        Image(
                            painter = painterResource(id = R.drawable.img_hive_banner),
                            contentDescription = "The Hive Mind neural matrix banner",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .matchParentSize()
                                .alpha(if (uiState.isEntityRunning) 0.42f else 0.30f)
                        )
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(
                                    Brush.horizontalGradient(
                                        colors = listOf(
                                            CyberVoid.copy(alpha = 0.92f),
                                            CyberObsidian.copy(alpha = 0.72f),
                                            CyberVoid.copy(alpha = 0.88f)
                                        )
                                    )
                                )
                        )

                        Canvas(modifier = Modifier.matchParentSize()) {
                            val beamX = size.width * sweepProgress
                            drawLine(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        NeonCyan.copy(alpha = if (uiState.isEntityRunning) 0.38f else 0.16f),
                                        Color.Transparent
                                    ),
                                    startX = beamX - 70.dp.toPx(),
                                    endX = beamX + 70.dp.toPx()
                                ),
                                start = Offset(beamX, 0f),
                                end = Offset(beamX, size.height),
                                strokeWidth = 3.dp.toPx()
                            )
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Text(
                                            text = "THE HIVE MIND",
                                            style = MaterialTheme.typography.headlineSmall,
                                            color = NeonCyan
                                        )
                                        NeuralWaveform(
                                            isActive = uiState.isEntityRunning,
                                            color = if (uiState.isEntityRunning) AcidEmerald else NeonCyan
                                        )
                                    }
                                    val earsTag = if (uiState.isNotificationListenerEnabled) {
                                        "EARS:LIVE (${uiState.incomingMessages.size})"
                                    } else {
                                        "EARS:OFF"
                                    }
                                    Text(
                                        text = if (uiState.settings.hasValidProxy) {
                                            "PROXY ${uiState.settings.proxyIp}:${uiState.settings.proxyPort} // $slmLabel // $earsTag"
                                        } else {
                                            "HYBRID $slmLabel // $earsTag // ${uiState.settings.modelName}"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CyberTextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = if (uiState.isEntityRunning) {
                                        AcidEmerald.copy(alpha = 0.16f)
                                    } else {
                                        CyberVoid.copy(alpha = 0.8f)
                                    },
                                    border = BorderStroke(
                                        1.dp,
                                        if (uiState.isEntityRunning) AcidEmerald else CyberBorder
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (uiState.isEntityRunning) {
                                                        AcidEmerald.copy(alpha = pulseAlpha)
                                                    } else {
                                                        CyberTextMuted
                                                    }
                                                )
                                        )
                                        AnimatedContent(
                                            targetState = uiState.currentStatus,
                                            transitionSpec = {
                                                fadeIn(tween(180)) togetherWith fadeOut(tween(150))
                                            },
                                            label = "statusPillText"
                                        ) { statusLabel ->
                                            Text(
                                                text = statusLabel,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (uiState.isEntityRunning) AcidEmerald else CyberTextSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2x2 Hardware & Neural Node Indicators
            CyberStaggeredReveal(delayMillis = 50) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        StatusNodeCard(
                            label = stringResource(R.string.status_api),
                            valueText = if (uiState.isApiConfigured) "KEY LINKED" else "NO API KEY",
                            isActive = uiState.isApiConfigured,
                            icon = if (uiState.isApiConfigured) Icons.Filled.CloudDone else Icons.Filled.CloudOff,
                            tag = "status_api_node",
                            onClick = onNavigateToSettings,
                            modifier = Modifier.weight(1f)
                        )
                        StatusNodeCard(
                            label = stringResource(R.string.status_shizuku),
                            valueText = uiState.shizukuState.statusDetail,
                            isActive = uiState.shizukuState.isReady,
                            icon = Icons.Filled.Terminal,
                            tag = "status_shizuku_node",
                            onClick = onRequestShizuku,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        StatusNodeCard(
                            label = stringResource(R.string.status_accessibility),
                            valueText = if (uiState.isAccessibilityEnabled) "BRIDGE ACTIVE" else "TAP TO ENABLE",
                            isActive = uiState.isAccessibilityEnabled,
                            icon = Icons.Filled.AccessibilityNew,
                            tag = "status_accessibility_node",
                            onClick = onOpenAccessibility,
                            modifier = Modifier.weight(1f)
                        )
                        StatusNodeCard(
                            label = stringResource(R.string.status_overlay),
                            valueText = if (uiState.isOverlayGranted) "PERMITTED" else "TAP TO GRANT",
                            isActive = uiState.isOverlayGranted,
                            icon = Icons.Filled.Layers,
                            tag = "status_overlay_node",
                            onClick = onOpenOverlay,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Objective & START ENTITY Control Deck
            CyberStaggeredReveal(delayMillis = 100) {
                CyberPanel(
                    accentColor = if (uiState.isEntityRunning) {
                        NeonCyan.copy(alpha = pulseAlpha)
                    } else {
                        CyberBorder
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = uiState.objectiveInput,
                        onValueChange = onObjectiveChange,
                        placeholder = {
                            Text(
                                text = stringResource(R.string.hint_objective),
                                style = MaterialTheme.typography.bodyMedium,
                                color = CyberTextMuted
                            )
                        },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = NeonCyan,
                            unfocusedBorderColor = CyberBorder,
                            focusedTextColor = CyberTextPrimary,
                            unfocusedTextColor = CyberTextPrimary,
                            cursorColor = NeonCyan
                        ),
                        textStyle = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("objective_input")
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Button(
                        onClick = onStartOrStopEntity,
                        interactionSource = ctaInteraction,
                        shape = MaterialTheme.shapes.medium,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ctaColor,
                            contentColor = if (uiState.isEntityRunning) Color.White else CyberVoid
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .scale(ctaScale)
                            .testTag("start_entity_button")
                    ) {
                        AnimatedContent(
                            targetState = uiState.isEntityRunning,
                            transitionSpec = {
                                fadeIn(tween(200)) togetherWith fadeOut(tween(150))
                            },
                            label = "startStopContent"
                        ) { running ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = if (running) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (running) {
                                        stringResource(R.string.action_stop_entity)
                                    } else {
                                        stringResource(R.string.action_start_entity)
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            // Safe Mode Pending Digital Twin Reply Approval Card
            val activeDraft = uiState.pendingDrafts.lastOrNull()
            if (activeDraft != null) {
                CyberPanel(
                    accentColor = AcidEmerald.copy(alpha = 0.7f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pending_draft_card")
                ) {
                    Text(
                        text = "SAFE MODE DRAFT // ${activeDraft.sender} @ ${activeDraft.appDisplayName} (${activeDraft.route})",
                        style = MaterialTheme.typography.titleSmall,
                        color = AcidEmerald,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Incoming: \"${activeDraft.originalMessage}\"",
                        style = MaterialTheme.typography.bodySmall,
                        color = CyberTextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Reply: \"${activeDraft.draftedReply}\"",
                        style = MaterialTheme.typography.bodyMedium,
                        color = CyberTextPrimary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { onApproveDraft(activeDraft) },
                            shape = MaterialTheme.shapes.small,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AcidEmerald,
                                contentColor = CyberVoid
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("approve_draft_button")
                        ) {
                            Text(
                                text = stringResource(R.string.action_approve_send),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        OutlinedButton(
                            onClick = { onDismissDraft(activeDraft) },
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("dismiss_draft_button")
                        ) {
                            Text(
                                text = stringResource(R.string.action_dismiss_draft),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }

            // Clear Reply Injection Error Feedback Card (prevents silent fail/crash)
            val replyError = uiState.lastReplyError
            if (!replyError.isNullOrBlank()) {
                CyberPanel(
                    accentColor = DangerCrimson.copy(alpha = 0.85f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("reply_error_banner")
                ) {
                    Text(
                        text = "REPLY INJECTION ERROR",
                        style = MaterialTheme.typography.titleSmall,
                        color = DangerCrimson
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = replyError,
                        style = MaterialTheme.typography.bodySmall,
                        color = CyberTextPrimary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onOpenAccessibility,
                            shape = MaterialTheme.shapes.small,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = DangerCrimson,
                                contentColor = Color.White
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("reply_error_accessibility_button")
                        ) {
                            Text(
                                text = stringResource(R.string.action_open_accessibility_short),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                        OutlinedButton(
                            onClick = onDismissReplyError,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("reply_error_dismiss_button")
                        ) {
                            Text(
                                text = stringResource(R.string.action_dismiss_draft),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }

            // Live Telemetry Logs Terminal
            CyberStaggeredReveal(
                delayMillis = 150,
                modifier = if (isCompactHeight) {
                    Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                }
            ) {
                CyberPanel(
                    accentColor = CyberBorder,
                    modifier = Modifier.fillMaxSize()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(NeonCyan.copy(alpha = pulseAlpha))
                            )
                            Text(
                                text = "LIVE TELEMETRY LOGS (${uiState.logs.size})",
                                style = MaterialTheme.typography.titleSmall,
                                color = NeonCyan
                            )
                        }

                        IconButton(
                            onClick = onClearLogs,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("clear_logs_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteSweep,
                                contentDescription = stringResource(R.string.action_clear_logs),
                                tint = CyberTextSecondary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(CyberVoid.copy(alpha = 0.94f), MaterialTheme.shapes.small)
                            .border(1.dp, CyberBorder.copy(alpha = 0.7f), MaterialTheme.shapes.small)
                            .padding(10.dp)
                    ) {
                        if (uiState.logs.isEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Hub,
                                    contentDescription = null,
                                    tint = CyberTextMuted,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .scale(emptyIconScale)
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = stringResource(R.string.empty_logs),
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CyberTextMuted
                                )
                            }
                        } else {
                            LazyColumn(
                                state = logListState,
                                contentPadding = PaddingValues(bottom = 6.dp),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("telemetry_log_list")
                            ) {
                                items(
                                    items = uiState.logs,
                                    key = { it.id }
                                ) { entry ->
                                    TelemetryLogRow(
                                        entry = entry,
                                        modifier = Modifier.animateItem(
                                            fadeInSpec = tween(200),
                                            placementSpec = spring(stiffness = Spring.StiffnessMediumLow)
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
