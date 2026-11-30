package com.drdisagree.teledrive.presentation.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable

@Composable
actual fun systemDarkTheme(): Boolean = isSystemInDarkTheme()

/** iOS has no system palette like Material You; the app's own scheme is used. */
@Composable
internal actual fun platformColorScheme(darkTheme: Boolean, dynamicColor: Boolean): ColorScheme? = null

/** The status bar style follows the hosting view controller, which reads the system appearance. */
@Composable
internal actual fun PlatformThemeSideEffects(darkTheme: Boolean) = Unit
