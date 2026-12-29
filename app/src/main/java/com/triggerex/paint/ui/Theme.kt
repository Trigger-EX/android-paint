package com.triggerex.paint.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xFF2456A6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD5E2F8),
    onPrimaryContainer = Color(0xFF0D2C5C),
    secondaryContainer = Color(0xFFDDE5F0),
    onSecondaryContainer = Color(0xFF1C2A3D),
    background = Color(0xFFF6F8FB),
    onBackground = Color(0xFF1B2330),
    surface = Color(0xFFF6F8FB),
    onSurface = Color(0xFF1B2330),
    surfaceVariant = Color(0xFFE3E9F1),
    onSurfaceVariant = Color(0xFF465264),
    // The blue-grey desk that Paint has always put its pictures on.
    surfaceDim = Color(0xFFC6D1DF),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFE3E9F1),
    outline = Color(0xFF7A8699),
    outlineVariant = Color(0xFFCBD4E0),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF9DC0F7),
    onPrimary = Color(0xFF0B2A57),
    primaryContainer = Color(0xFF284773),
    onPrimaryContainer = Color(0xFFDCE8FC),
    secondaryContainer = Color(0xFF344155),
    onSecondaryContainer = Color(0xFFDBE4F1),
    background = Color(0xFF181C22),
    onBackground = Color(0xFFE4E9F0),
    surface = Color(0xFF181C22),
    onSurface = Color(0xFFE4E9F0),
    surfaceVariant = Color(0xFF2C333D),
    onSurfaceVariant = Color(0xFFB4BFCE),
    surfaceDim = Color(0xFF323B47),
    surfaceContainer = Color(0xFF222831),
    surfaceContainerHigh = Color(0xFF272E38),
    surfaceContainerHighest = Color(0xFF343C48),
    outline = Color(0xFF8490A1),
    outlineVariant = Color(0xFF3E4855),
)

@Composable
fun PaintTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
