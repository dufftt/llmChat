package com.llmchat.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColors = darkColorScheme(
    primary = Color(0xFF7CC4FA),
    onPrimary = Color(0xFF003253),
    primaryContainer = Color(0xFF0E4A73),
    onPrimaryContainer = Color(0xFFD0E9FF),
    secondary = Color(0xFF8CD6B9),
    onSecondary = Color(0xFF003828),
    secondaryContainer = Color(0xFF1A4F3E),
    onSecondaryContainer = Color(0xFFBDF2DC),
    tertiary = Color(0xFFF6C27D),
    background = Color(0xFF0F1419),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF0F1419),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF1C242C),
    onSurfaceVariant = Color(0xFFB4C0CC),
    surfaceContainerLow = Color(0xFF161D24),
    surfaceContainer = Color(0xFF1B232B),
    surfaceContainerHigh = Color(0xFF232D36),
    error = Color(0xFFFF897D),
    outline = Color(0xFF3A4754),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF0B5C96),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD1E8FF),
    onPrimaryContainer = Color(0xFF001E36),
    secondary = Color(0xFF1F6B54),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFB9F0DA),
    onSecondaryContainer = Color(0xFF002116),
    tertiary = Color(0xFF8C5A00),
    background = Color(0xFFF6F8FA),
    onBackground = Color(0xFF161B22),
    surface = Color(0xFFF6F8FA),
    onSurface = Color(0xFF161B22),
    surfaceVariant = Color(0xFFE6ECF2),
    onSurfaceVariant = Color(0xFF475463),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFEEF2F6),
    surfaceContainerHigh = Color(0xFFE4EAF0),
    error = Color(0xFFB3261E),
    outline = Color(0xFFBEC8D2),
)

@Composable
fun LlmChatTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
