package com.bletalk.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val DarkColorScheme = darkColorScheme(
    primary = Blue500,
    onPrimary = Grey100,
    primaryContainer = Blue700,
    secondary = Green500,
    onSecondary = Grey100,
    secondaryContainer = Green700,
    tertiary = Orange500,
    background = DarkBackground,
    surface = DarkSurface,
    surfaceVariant = DarkCard,
    onBackground = Grey100,
    onSurface = Grey100,
    onSurfaceVariant = Grey300,
    error = Red500
)

@Composable
fun BleTalkTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColorScheme,
        typography = Typography,
        content = content
    )
}
