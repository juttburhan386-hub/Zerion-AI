package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp
import com.example.data.AppTextSize
import com.example.data.AppThemeMode

private val ZerionDarkColorScheme = darkColorScheme(
    primary = ZerionAccent,
    onPrimary = ZerionTextPrimary,
    primaryContainer = ZerionAccentContainer,
    onPrimaryContainer = ZerionAccentBright,
    secondary = ZerionAccentBright,
    onSecondary = ZerionPrimaryBg,
    secondaryContainer = ZerionElevatedSurface,
    onSecondaryContainer = ZerionTextPrimary,
    tertiary = ZerionCyanSpark,
    onTertiary = ZerionPrimaryBg,
    background = ZerionPrimaryBg,
    onBackground = ZerionTextPrimary,
    surface = ZerionSecondarySurface,
    onSurface = ZerionTextPrimary,
    surfaceVariant = ZerionElevatedSurface,
    onSurfaceVariant = ZerionTextMuted,
    surfaceContainerLowest = ZerionPrimaryBg,
    surfaceContainerLow = ZerionSecondarySurface,
    surfaceContainer = ZerionElevatedSurface,
    surfaceContainerHigh = ZerionHighestSurface,
    surfaceContainerHighest = ZerionHighestSurface,
    outline = ZerionBorder,
    outlineVariant = ZerionBorderSubtle,
    error = ZerionError,
    onError = ZerionPrimaryBg,
    errorContainer = ZerionErrorContainer,
    onErrorContainer = ZerionError
)

private val ZerionLightColorScheme = lightColorScheme(
    primary = ZerionLightAccent,
    onPrimary = ZerionLightSurface,
    primaryContainer = ZerionLightAccentContainer,
    onPrimaryContainer = ZerionLightAccent,
    secondary = ZerionAccent,
    onSecondary = ZerionLightSurface,
    secondaryContainer = ZerionLightElevated,
    onSecondaryContainer = ZerionLightTextPrimary,
    tertiary = ZerionLightAccent,
    onTertiary = ZerionLightSurface,
    background = ZerionLightBg,
    onBackground = ZerionLightTextPrimary,
    surface = ZerionLightSurface,
    onSurface = ZerionLightTextPrimary,
    surfaceVariant = ZerionLightElevated,
    onSurfaceVariant = ZerionLightTextMuted,
    surfaceContainerLowest = ZerionLightSurface,
    surfaceContainerLow = ZerionLightBg,
    surfaceContainer = ZerionLightElevated,
    surfaceContainerHigh = ZerionLightBorder,
    surfaceContainerHighest = ZerionLightBorder,
    outline = ZerionLightBorder,
    outlineVariant = ZerionLightElevated,
    error = ZerionLightError,
    onError = ZerionLightSurface,
    errorContainer = ZerionLightErrorContainer,
    onErrorContainer = ZerionLightError
)

private val ZerionShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

val LocalZerionTextScale = staticCompositionLocalOf { 1.0f }
val LocalZerionIsDark = staticCompositionLocalOf { true }

@Composable
fun ZerionTheme(
    themeMode: AppThemeMode = AppThemeMode.DARK,
    textSize: AppTextSize = AppTextSize.NORMAL,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val scaleFactor = when (textSize) {
        AppTextSize.SMALL -> 0.90f
        AppTextSize.NORMAL -> 1.0f
        AppTextSize.LARGE -> 1.14f
    }

    val view = androidx.compose.ui.platform.LocalView.current
    if (!view.isInEditMode) {
        androidx.compose.runtime.SideEffect {
            val window = (view.context as? android.app.Activity)?.window ?: return@SideEffect
            val controller = androidx.core.view.WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !isDark
            controller.isAppearanceLightNavigationBars = !isDark
        }
    }

    CompositionLocalProvider(
        LocalZerionTextScale provides scaleFactor,
        LocalZerionIsDark provides isDark
    ) {
        MaterialTheme(
            colorScheme = if (isDark) ZerionDarkColorScheme else ZerionLightColorScheme,
            typography = buildZerionTypography(scaleFactor),
            shapes = ZerionShapes,
            content = content
        )
    }
}
