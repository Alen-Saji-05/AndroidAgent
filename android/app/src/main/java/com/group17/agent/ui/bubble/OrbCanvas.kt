package com.group17.agent.ui.bubble

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

/** Spin and wobble periods (s). Time wraps at their common multiple, so loops stay seamless. */
private const val SPIN_S = 11f
private const val WOBBLE_S = 4.2f
private const val LOOP_S = 231f                     // 21 x 11 = 55 x 4.2
/** A pleasant still frame (blobs spread, not stacked) for the first draw and reduce-motion. */
private const val REST_FRAME_S = 3.3f

/** True when the user turned animations off ("Remove animations": animator scale 0). */
@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}

/**
 * True for [awakeMs] after first composition and whenever [key] changes, then
 * false: lets an idle orb drift for a moment and then hold still, so a
 * resting bubble doesn't redraw at the display's full rate over every app.
 */
@Composable
fun rememberAwake(key: Any?, awakeMs: Long = 6000): Boolean {
    var awake by remember { mutableStateOf(true) }
    LaunchedEffect(key) { awake = true; delay(awakeMs); awake = false }
    return awake
}

/**
 * The orb's clock, in seconds. While [moving] it advances with the frame
 * clock; when [moving] turns false it glides to a stop and the frame loop
 * ends, so a still orb costs no frames at all. It resumes from where it
 * stopped, so motion never jumps.
 */
@Composable
private fun rememberOrbTime(moving: Boolean): State<Float> {
    val time = remember { mutableFloatStateOf(REST_FRAME_S) }
    val speed = remember { Animatable(if (moving) 1f else 0f) }
    LaunchedEffect(moving) {
        launch {
            if (moving) speed.animateTo(1f, tween(500))
            else speed.animateTo(0f, tween(1400, easing = LinearOutSlowInEasing))
        }
        var last = withFrameNanos { it }
        while (moving || speed.value > 0f) {
            withFrameNanos { now ->
                time.floatValue = (time.floatValue + (now - last) / 1e9f * speed.value) % LOOP_S
                last = now
            }
        }
    }
    return time
}

/**
 * The agent's living orb: luminous color blobs drift and swirl inside a sphere,
 * blending additively, with a soft halo around it. [energy] (0..1) sets how
 * lively it is: calm while resting, swelling when expanded or hearing a voice.
 * [moving] says whether it drifts at all; callers stop it when nothing is
 * happening. [warning] swaps to the warning palette and freezes the motion:
 * a decision is needed (design principle 3).
 *
 * The canvas reserves the outer ~22% of its size for the halo, so give it the
 * full touch area and the sphere sits in the middle.
 *
 * With "Remove animations" on it never moves: a still frame.
 */
@Composable
fun LivingOrb(
    modifier: Modifier = Modifier,
    energy: Float = 0.4f,
    warning: Boolean = false,
    alpha: Float = 1f,
    moving: Boolean = true,
) {
    val palette = LocalOrbColors.current
    val still = rememberReduceMotion()
    val e by animateFloatAsState(
        targetValue = if (warning) 0.15f else energy.coerceIn(0f, 1f),
        animationSpec = if (still) tween(0) else spring(dampingRatio = 0.6f, stiffness = 120f),
        label = "energy",
    )
    val time = rememberOrbTime(moving && !warning && !still)

    val colors = if (warning) palette.warning else palette.calm
    val core = if (warning) palette.warningCore else palette.core
    Canvas(modifier) {
        // Read the clock here, in the draw phase: a tick redraws, never recomposes.
        val t = time.value
        drawOrb(colors, core, (t / SPIN_S) % 1f, (t / WOBBLE_S) % 1f, e, alpha)
    }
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
        // Glass body: a translucent tint, so the colour floats inside clear glass.
        drawCircle(core.copy(alpha = 0.55f * alpha), radius = r)
        BLOBS.forEachIndexed { i, b ->
            val angle = tau * (spin * b.speed + b.phase)
            val w = sin(tau * (wob * b.wobble + b.phase))
            val reach = r * (0.22f + 0.22f * energy + 0.07f * w)
            val c = Offset(center.x + cos(angle) * reach, center.y + sin(angle) * reach)
            val br = r * (0.70f + 0.10f * energy * w)
            val col = colors[i % colors.size]
            drawCircle(
                Brush.radialGradient(
                    listOf(col.copy(alpha = 0.88f * alpha), col.copy(alpha = 0.30f * alpha), Color.Transparent),
                    center = c, radius = br,
                ),
                radius = br, center = c, blendMode = BlendMode.Plus,
            )
        }
        // Light refracted through the glass gathers at the bottom (a caustic).
        drawCircle(
            Brush.radialGradient(
                listOf(colors[1].copy(alpha = 0.38f * alpha), Color.Transparent),
                center = Offset(center.x, center.y + r * 0.62f), radius = r * 0.62f,
            ),
            radius = r,
        )
        // Glass thickness: clear in the middle, darker towards the edge.
        drawCircle(
            Brush.radialGradient(
                0.70f to Color.Transparent,
                1.00f to Color.Black.copy(alpha = 0.30f * alpha),
                center = center, radius = r,
            ),
            radius = r,
        )
        // A broad soft sheen and a small sharp specular highlight, top left.
        drawCircle(
            Brush.radialGradient(
                listOf(Color.White.copy(alpha = 0.22f * alpha), Color.Transparent),
                center = Offset(center.x - r * 0.25f, center.y - r * 0.40f), radius = r * 0.55f,
            ),
            radius = r,
        )
        drawCircle(
            Brush.radialGradient(
                listOf(Color.White.copy(alpha = 0.75f * alpha), Color.White.copy(alpha = 0f)),
                center = Offset(center.x - r * 0.38f, center.y - r * 0.50f), radius = r * 0.18f,
            ),
            radius = r * 0.18f, center = Offset(center.x - r * 0.38f, center.y - r * 0.50f),
        )
    }
    // Rim: bright where the light hits (top left), fading round the far side.
    drawCircle(
        Brush.linearGradient(
            listOf(Color.White.copy(alpha = 0.80f * alpha), Color.White.copy(alpha = 0.06f * alpha)),
            start = Offset(center.x - r, center.y - r), end = Offset(center.x + r, center.y + r),
        ),
        radius = r, style = Stroke(width = 1.5.dp.toPx()),
    )
    drawCircle(
        colors[0].copy(alpha = 0.30f * alpha),
        radius = r - 1.5.dp.toPx(), style = Stroke(width = 1.dp.toPx()),
    )
}
