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
 * The orb's palette: luminous blobs over a deep core. Deliberately fixed rather
 * than taken from the (possibly monochrome) wallpaper scheme: the orb is the
 * agent's character and should look alive on every phone. [warning] replaces
 * it while an approval is pending.
 */
@Immutable
data class OrbColors(
    val calm: List<Color>,
    val warning: List<Color>,
    val core: Color,
    val warningCore: Color,
)

private val OrbCalm = listOf(
    Color(0xFF5B5BF7),   // indigo
    Color(0xFF35D0FF),   // cyan
    Color(0xFFB15CFF),   // violet
    Color(0xFFFF5FA2),   // pink
)
private val OrbWarning = listOf(
    Color(0xFFFF4D4D),
    Color(0xFFFF8A3D),
    Color(0xFFFFC14D),
    Color(0xFFFF4D7A),
)

@Suppress("UNUSED_PARAMETER")
fun orbColorsFor(scheme: ColorScheme) = OrbColors(
    calm = OrbCalm, warning = OrbWarning,
    core = Color(0xFF110E2C), warningCore = Color(0xFF2A0A0A),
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
