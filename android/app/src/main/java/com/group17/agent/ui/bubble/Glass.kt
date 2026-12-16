package com.group17.agent.ui.bubble

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

/**
 * How opaque a glass surface is. Over a blurred backdrop the glass can be
 * thin; floating over a live app (the pill), text needs a denser pane.
 */
enum class GlassDensity(val dark: Float, val light: Float) {
    /** On a really blurred backdrop: cards in full-screen states, where the phone can blur. */
    Thin(0.46f, 0.58f),
    /** On a dimmed but sharp backdrop (no blur on this phone): text behind must not show through. */
    Frosted(0.88f, 0.92f),
    /** Over a live, busy app screen: the run pill. */
    Dense(0.90f, 0.92f),
}

/** Whether the window behind the current glass is really blurred (set by BubbleOverlay). */
val LocalBackdropBlurred = compositionLocalOf { false }

/**
 * Glassmorphic surface: a translucent tint of the theme's surface colour, a
 * soft sheen from the top, and a bright hairline edge that fades towards the
 * bottom right, like light catching a pane of glass.
 *
 * Real blur of what's behind only exists for full-screen states (the window's
 * blur-behind, see BubbleController). Small windows over a live app can't blur
 * their backdrop with public APIs, so there the glass relies on tint and edge.
 * [edge] tints the hairline (the approval card uses the warning colour).
 */
@Composable
fun Modifier.glass(
    shape: Shape,
    density: GlassDensity = GlassDensity.Thin,
    edge: Color? = null,
): Modifier {
    val surface = MaterialTheme.colorScheme.surface
    val dark = surface.luminance() < 0.5f
    val tint = surface.copy(alpha = if (dark) density.dark else density.light)
    val sheen = Brush.verticalGradient(
        0f to Color.White.copy(alpha = if (dark) 0.12f else 0.40f),
        0.5f to Color.White.copy(alpha = if (dark) 0.03f else 0.10f),
        1f to Color.Transparent,
    )
    val hi = edge ?: Color.White
    val rim = Brush.linearGradient(
        listOf(
            hi.copy(alpha = if (edge != null) 0.85f else if (dark) 0.42f else 0.90f),
            hi.copy(alpha = if (edge != null) 0.35f else if (dark) 0.08f else 0.30f),
        ),
        start = Offset.Zero, end = Offset.Infinite,
    )
    return this
        .clip(shape)
        .background(tint)
        .background(sheen)
        .border(1.dp, rim, shape)
}

/** A glass container whose content (text, icons) uses the theme's on-surface colour. */
@Composable
fun GlassPane(
    modifier: Modifier = Modifier,
    shape: Shape,
    /** Null: thin glass on a blurred backdrop, frosted glass on a sharp one. */
    density: GlassDensity? = null,
    edge: Color? = null,
    content: @Composable () -> Unit,
) {
    val d = density ?: if (LocalBackdropBlurred.current) GlassDensity.Thin else GlassDensity.Frosted
    Box(modifier.glass(shape, d, edge)) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) { content() }
    }
}
