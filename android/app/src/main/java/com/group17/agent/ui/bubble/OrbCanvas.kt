package com.group17.agent.ui.bubble

import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.group17.agent.ui.theme.LocalOrbColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Blob layout: integer speeds keep each loop seamless. */
private class Blob(val speed: Int, val phase: Float, val wobble: Int)

private val BLOBS = listOf(
    Blob(speed = 1, phase = 0.00f, wobble = 2),
    Blob(speed = -1, phase = 0.27f, wobble = 3),
    Blob(speed = 2, phase = 0.55f, wobble = 2),
    Blob(speed = -2, phase = 0.80f, wobble = 3),
)

/**
 * The agent's living orb: luminous color blobs drift and swirl inside a sphere,
 * blending additively, with a soft halo around it. [energy] (0..1) sets how
 * lively it is: calm while resting, swelling when expanded or hearing a voice.
 * [warning] swaps to the warning palette and stills the motion.
 *
 * The canvas reserves the outer ~22% of its size for the halo, so give it the
 * full touch area and the sphere sits in the middle.
 *
 * With "Remove animations" on (animator scale 0) it draws a still frame.
 */
@Composable
fun LivingOrb(
    modifier: Modifier = Modifier,
    energy: Float = 0.4f,
    warning: Boolean = false,
    alpha: Float = 1f,
) {
    val palette = LocalOrbColors.current
    val context = LocalContext.current
    val still = remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val e by animateFloatAsState(
        targetValue = if (warning) 0.15f else energy.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 120f), label = "energy",
    )

    val (spin, wob) = if (still) 0.12f to 0.3f else {
        val inf = rememberInfiniteTransition(label = "orb")
        val s by inf.animateFloat(0f, 1f, infiniteRepeatable(tween(11000, easing = LinearEasing)), label = "spin")
        val w by inf.animateFloat(0f, 1f, infiniteRepeatable(tween(4200, easing = LinearEasing)), label = "wobble")
        s to w
    }

    val colors = if (warning) palette.warning else palette.calm
    val core = if (warning) palette.warningCore else palette.core
    Canvas(modifier) { drawOrb(colors, core, spin, wob, e, alpha) }
}

private fun DrawScope.drawOrb(
    colors: List<Color>, core: Color, spin: Float, wob: Float, energy: Float, alpha: Float,
) {
    val full = size.minDimension / 2
    val r = full * (0.74f + 0.04f * energy)          // sphere radius; the rest is halo
    val tau = (2 * PI).toFloat()

    // Halo: breathes with the wobble, brighter with energy.
    val haloPulse = 0.5f + 0.5f * sin(tau * wob)
    drawCircle(
        Brush.radialGradient(
            0.0f to colors[0].copy(alpha = (0.30f + 0.30f * energy) * alpha),
            0.55f to colors[2].copy(alpha = (0.14f + 0.16f * energy * haloPulse) * alpha),
            1.0f to Color.Transparent,
            center = center, radius = full,
        ),
        radius = full,
    )

    val sphere = Path().apply { addOval(androidx.compose.ui.geometry.Rect(center, r)) }
    clipPath(sphere) {
        drawCircle(core.copy(alpha = alpha), radius = r)
        BLOBS.forEachIndexed { i, b ->
            val angle = tau * (spin * b.speed + b.phase)
            val w = sin(tau * (wob * b.wobble + b.phase))
            val reach = r * (0.22f + 0.22f * energy + 0.07f * w)
            val c = Offset(center.x + cos(angle) * reach, center.y + sin(angle) * reach)
            val br = r * (0.70f + 0.10f * energy * w)
            val col = colors[i % colors.size]
            drawCircle(
                Brush.radialGradient(
                    listOf(col.copy(alpha = 0.95f * alpha), col.copy(alpha = 0.35f * alpha), Color.Transparent),
                    center = c, radius = br,
                ),
                radius = br, center = c, blendMode = BlendMode.Plus,
            )
        }
        // Glassy highlight and a soft inner shade at the bottom.
        drawCircle(
            Brush.radialGradient(
                listOf(Color.White.copy(alpha = 0.32f * alpha), Color.Transparent),
                center = Offset(center.x - r * 0.28f, center.y - r * 0.42f), radius = r * 0.5f,
            ),
            radius = r,
        )
        drawCircle(
            Brush.radialGradient(
                listOf(Color.Transparent, Color.Black.copy(alpha = 0.28f * alpha)),
                center = Offset(center.x, center.y - r * 0.25f), radius = r * 1.25f,
            ),
            radius = r,
        )
    }
    drawCircle(Color.White.copy(alpha = 0.22f * alpha), radius = r, style = Stroke(width = 1.dp.toPx()))
}
