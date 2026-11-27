package com.example.presentation.ui.theme

import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val CyberpunkColorScheme = darkColorScheme(
    primary = NeonCyan,
    onPrimary = CyberVoid,
    primaryContainer = CyberSlate,
    onPrimaryContainer = NeonCyan,
    secondary = ElectricMagenta,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF2D1024),
    onSecondaryContainer = ElectricMagenta,
    tertiary = AcidEmerald,
    onTertiary = CyberVoid,
    tertiaryContainer = Color(0xFF0A291F),
    onTertiaryContainer = AcidEmerald,
    background = CyberVoid,
    onBackground = CyberTextPrimary,
    surface = CyberObsidian,
    onSurface = CyberTextPrimary,
    surfaceVariant = CyberSlate,
    onSurfaceVariant = CyberTextSecondary,
    surfaceContainerLowest = CyberVoid,
    surfaceContainerLow = CyberObsidian,
    surfaceContainer = CyberSlate,
    surfaceContainerHigh = CyberElevated,
    outline = CyberBorder,
    outlineVariant = Color(0xFF1A2540),
    error = DangerCrimson,
    onError = Color.White
)

private val CyberShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp, topEnd = 2.dp, bottomStart = 2.dp),
    medium = CutCornerShape(topStart = 12.dp, bottomEnd = 12.dp, topEnd = 3.dp, bottomStart = 3.dp),
    large = CutCornerShape(topStart = 16.dp, bottomEnd = 16.dp, topEnd = 4.dp, bottomStart = 4.dp),
    extraLarge = RoundedCornerShape(16.dp)
)

@Composable
fun TheHiveMindTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = CyberpunkColorScheme,
        typography = CyberTypography,
        shapes = CyberShapes,
        content = content
    )
}
