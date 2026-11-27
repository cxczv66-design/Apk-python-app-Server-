package com.example.presentation.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.ChatMessage
import com.example.presentation.ui.components.CyberGridBackdrop
import com.example.presentation.ui.components.CyberStaggeredReveal
import com.example.presentation.ui.components.NeuralWaveform
import com.example.presentation.ui.theme.AcidEmerald
import com.example.presentation.ui.theme.CyberAmber
import com.example.presentation.ui.theme.CyberBorder
import com.example.presentation.ui.theme.CyberObsidian
import com.example.presentation.ui.theme.CyberSlate
import com.example.presentation.ui.theme.CyberTextMuted
import com.example.presentation.ui.theme.CyberTextPrimary
import com.example.presentation.ui.theme.CyberTextSecondary
import com.example.presentation.ui.theme.CyberVoid
import com.example.presentation.ui.theme.DangerCrimson
import com.example.presentation.ui.theme.ElectricMagenta
import com.example.presentation.ui.theme.JetBrainsMonoFontFamily
import com.example.presentation.ui.theme.NeonCyan
import com.example.presentation.viewmodels.MainUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MemoryScreen(
    uiState: MainUiState,
    onSendDirective: (String) -> Unit,
    onClearMemory: () -> Unit,
    modifier: Modifier = Modifier
) {
    var directiveText by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(uiState.messages.size) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    val isThinking = uiState.isEntityRunning ||
        uiState.currentStatus.contains("PROCESSING", ignoreCase = true) ||
        uiState.currentStatus.contains("Reasoning", ignoreCase = true) ||
        uiState.currentStatus.contains("Loading", ignoreCase = true) ||
        uiState.currentStatus.contains("Executing", ignoreCase = true)

    val infiniteTransition = rememberInfiniteTransition(label = "memoryPulse")
    val emptyIconScale by infiniteTransition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500),
            repeatMode = RepeatMode.Reverse
        ),
        label = "emptyMemoryScale"
    )

    val sendInteraction = remember { MutableInteractionSource() }
    val sendPressed by sendInteraction.collectIsPressedAsState()
    val sendScale by animateFloatAsState(
        targetValue = if (sendPressed) 0.92f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "sendScale"
    )
    val sendBgColor by animateColorAsState(
        targetValue = if (directiveText.isNotBlank()) NeonCyan else CyberSlate,
        animationSpec = tween(durationMillis = 200),
        label = "sendBgColor"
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
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CyberStaggeredReveal(delayMillis = 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "NEURAL MEMORY BANKS",
                            style = MaterialTheme.typography.headlineSmall,
                            color = NeonCyan
                        )
                        Text(
                            text = "${uiState.messages.size} stored Room records (20-node context window)",
                            style = MaterialTheme.typography.labelSmall,
                            color = CyberTextSecondary
                        )
                    }

                    IconButton(
                        onClick = onClearMemory,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("clear_memory_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DeleteForever,
                            contentDescription = stringResource(R.string.action_clear_memory),
                            tint = DangerCrimson
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                if (uiState.messages.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Memory,
                            contentDescription = null,
                            tint = CyberTextMuted,
                            modifier = Modifier
                                .size(44.dp)
                                .scale(emptyIconScale)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = stringResource(R.string.empty_memory),
                            style = MaterialTheme.typography.bodyMedium,
                            color = CyberTextMuted
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 8.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("memory_message_list")
                    ) {
                        items(
                            items = uiState.messages,
                            key = { it.id }
                        ) { message ->
                            MemoryMessageCard(
                                message = message,
                                modifier = Modifier.animateItem(
                                    fadeInSpec = tween(220),
                                    placementSpec = spring(
                                        dampingRatio = Spring.DampingRatioLowBouncy,
                                        stiffness = Spring.StiffnessMediumLow
                                    )
                                )
                            )
                        }
                    }
                }
            }

            // Animated Neural Processing Banner
            AnimatedVisibility(
                visible = isThinking,
                enter = expandVertically(tween(200)) + fadeIn(tween(200)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(160))
            ) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = CyberObsidian,
                    border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.65f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        NeuralWaveform(isActive = true, color = NeonCyan)
                        Text(
                            text = uiState.currentStatus,
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = NeonCyan
                        )
                    }
                }
            }

            // Direct Operator Command Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = directiveText,
                    onValueChange = { directiveText = it },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.hint_directive),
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
                    modifier = Modifier
                        .weight(1f)
                        .testTag("memory_directive_input")
                )

                Button(
                    onClick = {
                        val trimmed = directiveText.trim()
                        if (trimmed.isNotEmpty()) {
                            onSendDirective(trimmed)
                            directiveText = ""
                        }
                    },
                    interactionSource = sendInteraction,
                    shape = MaterialTheme.shapes.small,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = sendBgColor,
                        contentColor = if (directiveText.isNotBlank()) CyberVoid else CyberTextSecondary
                    ),
                    modifier = Modifier
                        .height(52.dp)
                        .scale(sendScale)
                        .testTag("send_directive_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = stringResource(R.string.action_send_directive),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MemoryMessageCard(
    message: ChatMessage,
    modifier: Modifier = Modifier
) {
    val formatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    val timeLabel = remember(message.timestamp) { formatter.format(Date(message.timestamp)) }

    val (roleLabel, accentColor, containerColor) = when (message.role.lowercase()) {
        "user" -> Triple("OPERATOR", ElectricMagenta, CyberSlate)
        "assistant" -> Triple("HIVE MIND", NeonCyan, CyberObsidian)
        "tool" -> Triple("TOOL // ${message.toolName ?: "EXEC"}", AcidEmerald, CyberObsidian)
        else -> Triple(message.role.uppercase(), CyberAmber, CyberObsidian)
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = containerColor.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.55f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = roleLabel,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = accentColor
                )
                Text(
                    text = timeLabel,
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = CyberTextMuted
                )
            }

            Text(
                text = message.content,
                style = if (message.role == "tool") {
                    MaterialTheme.typography.bodySmall
                } else {
                    MaterialTheme.typography.bodyMedium
                },
                color = CyberTextPrimary
            )
        }
    }
}
