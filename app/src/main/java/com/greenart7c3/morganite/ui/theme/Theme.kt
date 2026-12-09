package com.greenart7c3.morganite.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class MorganiteExtendedColors(
    val statusActive: Color,
    val statusActiveContainer: Color,
    val statusTor: Color,
    val statusTorContainer: Color,
    val statusWarning: Color,
    val statusWarningContainer: Color,
    val uploadsBar: Color,
    val cacheBar: Color,
    val terminalBackground: Color,
    val logInfo: Color,
    val logDebug: Color,
    val logWarn: Color,
    val logError: Color,
)

private val DarkExtendedColors = MorganiteExtendedColors(
    statusActive = StatusActiveDark,
    statusActiveContainer = StatusActiveContainerDark,
    statusTor = MorganiteVioletDark,
    statusTorContainer = MorganiteVioletContainerDark,
    statusWarning = StatusWarningDark,
    statusWarningContainer = StatusWarningContainerDark,
    uploadsBar = MorganiteRoseDark,
    cacheBar = MorganitePeachDark,
    terminalBackground = MorganiteSurfaceContainerLowestDark,
    logInfo = LogInfoDark,
    logDebug = LogDebugDark,
    logWarn = StatusWarningDark,
    logError = MorganiteErrorDark,
)

private val LightExtendedColors = MorganiteExtendedColors(
    statusActive = StatusActiveLight,
    statusActiveContainer = StatusActiveContainerLight,
    statusTor = MorganiteVioletLight,
    statusTorContainer = MorganiteVioletContainerLight,
    statusWarning = StatusWarningLight,
    statusWarningContainer = StatusWarningContainerLight,
    uploadsBar = MorganiteRoseLight,
    cacheBar = Color(0xFFE89B72),
    terminalBackground = MorganiteSurfaceContainerLowLight,
    logInfo = LogInfoLight,
    logDebug = LogDebugLight,
    logWarn = StatusWarningLight,
    logError = MorganiteErrorLight,
)

val LocalMorganiteColors = staticCompositionLocalOf { DarkExtendedColors }

private val DarkColorScheme = darkColorScheme(
    primary = MorganiteRoseDark,
    onPrimary = MorganiteOnRoseDark,
    primaryContainer = MorganiteRoseContainerDark,
    onPrimaryContainer = MorganiteOnRoseContainerDark,
    secondary = MorganitePeachDark,
    onSecondary = MorganiteOnPeachDark,
    secondaryContainer = MorganitePeachContainerDark,
    onSecondaryContainer = MorganiteOnPeachContainerDark,
    tertiary = MorganiteVioletDark,
    onTertiary = MorganiteOnVioletDark,
    tertiaryContainer = MorganiteVioletContainerDark,
    onTertiaryContainer = MorganiteOnVioletContainerDark,
    background = MorganiteBackgroundDark,
    onBackground = MorganiteOnSurfaceDark,
    surface = MorganiteSurfaceDark,
    onSurface = MorganiteOnSurfaceDark,
    surfaceVariant = MorganiteSurfaceContainerHighDark,
    onSurfaceVariant = MorganiteOnSurfaceVariantDark,
    surfaceContainerLowest = MorganiteSurfaceContainerLowestDark,
    surfaceContainerLow = MorganiteSurfaceContainerLowDark,
    surfaceContainer = MorganiteSurfaceContainerDark,
    surfaceContainerHigh = MorganiteSurfaceContainerHighDark,
    surfaceContainerHighest = MorganiteSurfaceContainerHighestDark,
    outline = MorganiteOutlineDark,
    outlineVariant = MorganiteOutlineVariantDark,
    error = MorganiteErrorDark,
    onError = MorganiteOnErrorDark,
    errorContainer = MorganiteErrorContainerDark,
    onErrorContainer = MorganiteOnErrorContainerDark,
)

private val LightColorScheme = lightColorScheme(
    primary = MorganiteRoseLight,
    onPrimary = MorganiteOnRoseLight,
    primaryContainer = MorganiteRoseContainerLight,
    onPrimaryContainer = MorganiteOnRoseContainerLight,
    secondary = MorganitePeachLight,
    onSecondary = MorganiteOnPeachLight,
    secondaryContainer = MorganitePeachContainerLight,
    onSecondaryContainer = MorganiteOnPeachContainerLight,
    tertiary = MorganiteVioletLight,
    onTertiary = MorganiteOnVioletLight,
    tertiaryContainer = MorganiteVioletContainerLight,
    onTertiaryContainer = MorganiteOnVioletContainerLight,
    background = MorganiteBackgroundLight,
    onBackground = MorganiteOnSurfaceLight,
    surface = MorganiteSurfaceLight,
    onSurface = MorganiteOnSurfaceLight,
    surfaceVariant = MorganiteSurfaceContainerHighLight,
    onSurfaceVariant = MorganiteOnSurfaceVariantLight,
    surfaceContainerLowest = MorganiteSurfaceContainerLowestLight,
    surfaceContainerLow = MorganiteSurfaceContainerLowLight,
    surfaceContainer = MorganiteSurfaceContainerLight,
    surfaceContainerHigh = MorganiteSurfaceContainerHighLight,
    surfaceContainerHighest = MorganiteSurfaceContainerHighestLight,
    outline = MorganiteOutlineLight,
    outlineVariant = MorganiteOutlineVariantLight,
    error = MorganiteErrorLight,
    onError = MorganiteOnErrorLight,
    errorContainer = MorganiteErrorContainerLight,
    onErrorContainer = MorganiteOnErrorContainerLight,
)

@Composable
fun MorganiteTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val extendedColors = if (darkTheme) DarkExtendedColors else LightExtendedColors

    CompositionLocalProvider(LocalMorganiteColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content,
        )
    }
}
