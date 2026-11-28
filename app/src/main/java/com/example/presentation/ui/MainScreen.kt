package com.example.presentation.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.presentation.ui.screens.DashboardScreen
import com.example.presentation.ui.screens.MemoryScreen
import com.example.presentation.ui.screens.SettingsScreen
import com.example.presentation.ui.theme.CyberObsidian
import com.example.presentation.ui.theme.CyberSlate
import com.example.presentation.ui.theme.CyberTextPrimary
import com.example.presentation.ui.theme.CyberTextSecondary
import com.example.presentation.ui.theme.CyberVoid
import com.example.presentation.ui.theme.NeonCyan
import com.example.presentation.viewmodels.MainViewModel

enum class HiveTab(
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    DASHBOARD(
        labelRes = R.string.tab_dashboard,
        selectedIcon = Icons.Filled.Dashboard,
        unselectedIcon = Icons.Outlined.Dashboard,
        testTag = "nav_tab_dashboard"
    ),
    SETTINGS(
        labelRes = R.string.tab_settings,
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        testTag = "nav_tab_settings"
    ),
    MEMORY(
        labelRes = R.string.tab_memory,
        selectedIcon = Icons.Filled.Memory,
        unselectedIcon = Icons.Outlined.Memory,
        testTag = "nav_tab_memory"
    )
}

@Composable
fun MainScreen(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var activeTab by rememberSaveable { mutableStateOf(HiveTab.DASHBOARD) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.statusBannerMessage) {
        val msg = uiState.statusBannerMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.dismissBanner()
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(CyberVoid)
    ) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            containerColor = CyberVoid,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = {
                SnackbarHost(hostState = snackbarHostState) { data ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.7f)),
                        color = CyberObsidian,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Snackbar(
                            snackbarData = data,
                            containerColor = CyberObsidian,
                            contentColor = CyberTextPrimary,
                            actionColor = NeonCyan
                        )
                    }
                }
            },
            bottomBar = {
                if (!useNavigationRail) {
                    NavigationBar(
                        containerColor = CyberObsidian,
                        tonalElevation = 0.dp
                    ) {
                        HiveTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            val iconScale by animateFloatAsState(
                                targetValue = if (selected) 1.15f else 1f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                    stiffness = Spring.StiffnessMedium
                                ),
                                label = "navIconScale"
                            )
                            NavigationBarItem(
                                selected = selected,
                                onClick = { activeTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes),
                                        modifier = Modifier.scale(iconScale)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(tab.labelRes),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = NeonCyan,
                                    selectedTextColor = NeonCyan,
                                    indicatorColor = CyberSlate,
                                    unselectedIconColor = CyberTextSecondary,
                                    unselectedTextColor = CyberTextSecondary
                                ),
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavigationRail) {
                    NavigationRail(
                        containerColor = CyberObsidian,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        HiveTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            val iconScale by animateFloatAsState(
                                targetValue = if (selected) 1.15f else 1f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                    stiffness = Spring.StiffnessMedium
                                ),
                                label = "railIconScale"
                            )
                            NavigationRailItem(
                                selected = selected,
                                onClick = { activeTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes),
                                        modifier = Modifier.scale(iconScale)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(tab.labelRes),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = NeonCyan,
                                    selectedTextColor = NeonCyan,
                                    indicatorColor = CyberSlate,
                                    unselectedIconColor = CyberTextSecondary,
                                    unselectedTextColor = CyberTextSecondary
                                ),
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    AnimatedContent(
                        targetState = activeTab,
                        transitionSpec = {
                            val forward = targetState.ordinal >= initialState.ordinal
                            val enter = slideInHorizontally(
                                animationSpec = tween(durationMillis = 240),
                                initialOffsetX = { fullWidth -> if (forward) fullWidth / 10 else -fullWidth / 10 }
                            ) + fadeIn(animationSpec = tween(durationMillis = 220))
                            val exit = slideOutHorizontally(
                                animationSpec = tween(durationMillis = 190),
                                targetOffsetX = { fullWidth -> if (forward) -fullWidth / 12 else fullWidth / 12 }
                            ) + fadeOut(animationSpec = tween(durationMillis = 180))
                            enter togetherWith exit
                        },
                        label = "tabTransition"
                    ) { tab ->
                        when (tab) {
                            HiveTab.DASHBOARD -> DashboardScreen(
                                uiState = uiState,
                                onObjectiveChange = viewModel::updateObjectiveInput,
                                onStartOrStopEntity = viewModel::startOrStopEntity,
                                onNavigateToSettings = { activeTab = HiveTab.SETTINGS },
                                onRequestShizuku = viewModel::requestShizukuPermission,
                                onOpenAccessibility = viewModel::openAccessibilitySettings,
                                onOpenOverlay = viewModel::openOverlaySettings,
                                onClearLogs = viewModel::clearLogs,
                                onApproveDraft = viewModel::approveDraft,
                                onDismissDraft = viewModel::dismissDraft,
                                onDismissReplyError = viewModel::dismissReplyError
                            )

                            HiveTab.SETTINGS -> SettingsScreen(
                                uiState = uiState,
                                onSaveSettings = viewModel::saveSettings,
                                onRequestShizuku = viewModel::requestShizukuPermission,
                                onOpenAccessibility = viewModel::openAccessibilitySettings,
                                onOpenOverlay = viewModel::openOverlaySettings,
                                onOpenNotificationListener = viewModel::openNotificationListenerSettings,
                                onToggleSafeMode = viewModel::setSafeModeEnabled,
                                onToggleProtocolBridge = viewModel::setProtocolBridgeEnabled,
                                onSaveProtocolBridgeConfig = viewModel::saveProtocolBridgeConfig,
                                onToggleTts = viewModel::setTtsEnabled,
                                onTestVoice = viewModel::testVoiceFeedback
                            )

                            HiveTab.MEMORY -> MemoryScreen(
                                uiState = uiState,
                                onSendDirective = viewModel::sendDirective,
                                onClearMemory = viewModel::clearMemory
                            )
                        }
                    }
                }
            }
        }
    }
}
