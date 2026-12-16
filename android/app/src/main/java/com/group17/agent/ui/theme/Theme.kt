package com.group17.agent.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/**
 * The orb's gradient palette. Derived from the active color scheme so it follows
 * the wallpaper on Android 12+; [warning] is used while an approval is pending.
 */
@Immutable
data class OrbColors(
    val calm: List<Color>,
    val warning: List<Color>,
)

fun orbColorsFor(scheme: ColorScheme) = OrbColors(
    calm = listOf(scheme.primary, scheme.tertiary, scheme.secondary),
    warning = listOf(scheme.error, scheme.errorContainer, scheme.error),
)

val LocalOrbColors = staticCompositionLocalOf { orbColorsFor(LightColors) }

/**
 * App theme: Material 3, light/dark, dynamic color on Android 12+ with the
 * indigo seed scheme as the fallback.
 */
@Composable
fun AgentTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val scheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val ctx = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalOrbColors provides orbColorsFor(scheme)) {
        MaterialTheme(
            colorScheme = scheme,
            typography = AgentTypography,
            shapes = AgentShapes,
            content = content,
        )
    }
}
