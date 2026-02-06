package com.bletalk.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val DarkColorScheme = darkColorScheme(
    primary = Mint400,
    onPrimary = DarkBg,
    primaryContainer = Mint900,
    onPrimaryContainer = Mint400,
    secondary = Violet400,
    onSecondary = DarkBg,
    secondaryContainer = Violet700,
    tertiary = Sky400,
    background = DarkBg,
    onBackground = Neutral50,
    surface = DarkSurface1,
    onSurface = Neutral50,
    surfaceVariant = DarkSurface2,
    onSurfaceVariant = Neutral200,
    outline = Neutral600,
    outlineVariant = Neutral800,
    error = Rose400,
    onError = DarkBg
)

@Composable
fun BleTalkTheme(content: @Composable () -> Unit) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = DarkBg.toArgb()
            window.navigationBarColor = DarkBg.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false
        }
    }

    MaterialTheme(
        colorScheme = DarkColorScheme,
        typography = Typography,
        content = content
    )
}
