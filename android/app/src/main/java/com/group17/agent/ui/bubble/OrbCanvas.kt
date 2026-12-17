package com.group17.agent.ui.bubble

import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.group17.agent.ui.theme.LocalOrbColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** Spin and wobble periods (s). Time wraps at their common multiple, so loops stay seamless. */
private const val SPIN_S = 7f
private const val WOBBLE_S = 3f
private const val LOOP_S = 21f                      // 3 x 7 = 7 x 3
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
fun rememberAwake(key: Any?, awakeMs: Long = 3_600_000): Boolean {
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
private fun rememberOrbTime(moving: Boolean, target: State<Float>, energy: MutableFloatState): State<Float> {
    val time = remember { mutableFloatStateOf(REST_FRAME_S) }
    val speed = remember { Animatable(if (moving) 1f else 0f) }
    LaunchedEffect(moving) {
        launch {
            if (moving) speed.animateTo(1f, tween(500))
            else speed.animateTo(0f, tween(1400, easing = LinearOutSlowInEasing))
        }
        var last = withFrameNanos { it }
        while (moving || speed.value > 0f) {
            // Every display frame (60/90/120 Hz): the drawing is cheap enough now.
            withFrameNanos { now ->
                val dt = ((now - last) / 1e9f).coerceIn(0f, 0.1f)
                last = now
                time.floatValue = (time.floatValue + dt * speed.value) % LOOP_S
                // Voice response, smoothed every frame: rises quickly (~45 ms) and eases
                // down slowly (~280 ms), so the jumpy mic level becomes one flowing swell.
                val cur = energy.floatValue
                val tgt = target.value
                val k = 1f - exp(-dt / (if (tgt > cur) 0.045f else 0.28f))
                energy.floatValue = cur + (tgt - cur) * k
            }
        }
    }
    return time
}

/**
 * The agent's living orb: a golden holographic sphere (spinning sparks, rings,
 * spiral and core) with a soft halo around it. [energy] (0..1) sets how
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
    val target = if (warning) 0.15f else energy.coerceIn(0f, 1f)
    val targetState = rememberUpdatedState(target)
    val smoothed = remember { mutableFloatStateOf(target) }
    // While the orb moves, the frame loop smooths the energy itself (see rememberOrbTime).
    // When it is frozen (warning, reduce-motion, idle) a short tween does the same job.
    val eFrozen by animateFloatAsState(target, tween(if (still) 0 else 250), label = "energy")
    val running = moving && !warning && !still
    val time = rememberOrbTime(running, targetState, smoothed)
    // Appear animation: plays once when the orb first shows (never with "Remove animations").
    val build = remember { Animatable(if (still) 1f else 0f) }
    LaunchedEffect(still) {
        if (still) build.snapTo(1f) else build.animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
    }

    val colors = if (warning) palette.warning else GOLD
    val core = if (warning) palette.warningCore else GOLD_CORE
    Canvas(modifier) {
        // Read the clock here, in the draw phase: a tick redraws, never recomposes.
        val t = time.value
        val e = if (running) smoothed.floatValue else eFrozen
        drawOrb(colors, core, (t / SPIN_S) % 1f, (t / WOBBLE_S) % 1f, e, alpha, build.value)
    }
}

/** Golden hologram palette (calm state): bright gold, amber, pale highlight. */
private val GOLD = listOf(
    Color(0xFFFFB800), Color(0xFFFF7A00), Color(0xFFFFE066), Color(0xFFFF9500),
)
private val GOLD_CORE = Color(0xFF140A00)

/** Cheap deterministic 0..1 noise, so the shape is fixed and only its motion varies. */
private fun hash(i: Int, salt: Int): Float {
    var x = i * 374761393 + salt * 668265263
    x = (x xor (x ushr 13)) * 1274126177.toInt()
    x = x xor (x ushr 16)
    return (x and 0xFFFF) / 65535f
}

/** One streak of light in the ragged outer shell. */
private class Streak(
    val turn: Float,      // base angle, in turns
    val rad: Float,       // distance from the centre, as a fraction of the radius
    val len: Float,       // length, as a fraction of the radius
    val radial: Boolean,  // points outward (a spike) rather than along the edge
    val bright: Float,
    val seed: Float,
    val speed: Int,       // turns round the outline this many times per spin (negative: backwards)
)

private val SHELL = Array(440) { i ->
    val outer = hash(i, 3)
    Streak(
        turn = hash(i, 1),
        rad = 0.52f + 0.48f * sqrt(hash(i, 2)),
        len = 0.03f + 0.15f * outer * outer,
        radial = hash(i, 4) < 0.55f,
        bright = hash(i, 5),
        seed = hash(i, 6),
        speed = intArrayOf(-2, -1, 1, 1, 2)[(hash(i, 7) * 5).toInt().coerceIn(0, 4)],
    )
}

/** Small circuit-like segments filling the inside. */
private class Chip(val turn: Float, val rad: Float, val len: Float, val horizontal: Boolean, val bright: Float, val seed: Float)

private val CHIPS = Array(260) { i ->
    Chip(
        turn = hash(i, 11),
        rad = 0.34f + 0.58f * sqrt(hash(i, 12)),      // none near the middle: it is hollow
        len = 0.025f + 0.07f * hash(i, 13),
        horizontal = hash(i, 14) < 0.5f,
        bright = hash(i, 15),
        seed = hash(i, 16),
    )
}

/** Arc lengths (degrees) for the broken ring fragments. */
private val RING_SWEEPS = floatArrayOf(64f, 26f, 44f, 14f, 36f, 20f)

// ---- Batched line drawing ---------------------------------------------------------------
// The orb is thousands of thin lines. Drawing each as its own call, and having Android
// re-trace every arc and dashed oval as a path on every frame, is what made it lag. So each
// shape is turned into short straight segments held in reusable float arrays (no allocation),
// grouped by colour and brightness, and each group is sent in a single drawLines call.

private val TAU = (2 * PI).toFloat()
private val DEG = (PI / 180.0).toFloat()

private class LineBuf(lines: Int) {
    val pts = FloatArray(lines * 4)
    var n = 0
    fun add(x1: Float, y1: Float, x2: Float, y2: Float) {
        if (n + 4 > pts.size) return
        pts[n] = x1; pts[n + 1] = y1; pts[n + 2] = x2; pts[n + 3] = y2
        n += 4
    }
    fun copyFrom(o: LineBuf) { System.arraycopy(o.pts, 0, pts, 0, o.n); n = o.n }
}

private const val LEVELS = 4
private const val AMAX = 0.6f           // brightest alpha a line can have

/** Lines in one buffer share a colour and one of [LEVELS] brightness steps. */
private class Bucketed(lines: Int) {
    val bufs = Array(3 * LEVELS) { LineBuf(lines) }
    fun buf(color: Int, a: Float) = bufs[color * LEVELS + (a / AMAX * LEVELS).toInt().coerceIn(0, LEVELS - 1)]
    fun add(color: Int, a: Float, x1: Float, y1: Float, x2: Float, y2: Float) = buf(color, a).add(x1, y1, x2, y2)
}

private val SHELL_B = Bucketed(220)
private val TAIL_B = Bucketed(80)
private val CHIP_B = Bucketed(160)
private val MER_B = Bucketed(300)
private val LAT_B = Bucketed(200)
private val SPOKE_B = Bucketed(30)
private val SWEEP_B = Bucketed(12)
private val RIB = Array(6) { LineBuf(320) }      // [group 0..1] x [pass 0..2]
private val RING = Array(3) { LineBuf(300) }
private val BAND = Array(3) { LineBuf(500) }

private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)     // light adds up, like the hologram
}

private fun android.graphics.Canvas.flush(b: LineBuf, argb: Int, widthPx: Float, round: Boolean = false) {
    if (b.n == 0) return
    orbPaint.color = argb
    orbPaint.strokeWidth = widthPx
    orbPaint.strokeCap = if (round) Paint.Cap.ROUND else Paint.Cap.BUTT
    drawLines(b.pts, 0, b.n, orbPaint)
    b.n = 0
}

private fun android.graphics.Canvas.flush(bk: Bucketed, colors: List<Color>, widthPx: Float) {
    for (c in 0 until 3) for (lv in 0 until LEVELS) {
        flush(bk.bufs[c * LEVELS + lv], colors[c].copy(alpha = (lv + 0.5f) / LEVELS * AMAX).toArgb(), widthPx)
    }
}

/** An elliptical arc as short segments; [rotDeg] turns the ellipse about (cx, cy). */
private fun arcTo(
    buf: LineBuf, cx: Float, cy: Float, rx: Float, ry: Float,
    rotDeg: Float, startDeg: Float, sweepDeg: Float, perTurn: Int,
) {
    val steps = maxOf(2, (abs(sweepDeg) / 360f * perTurn).toInt() + 1)
    val cr = cos(rotDeg * DEG)
    val sr = sin(rotDeg * DEG)
    var px = 0f
    var py = 0f
    for (i in 0..steps) {
        val a = (startDeg + sweepDeg * i / steps) * DEG
        val ex = cos(a) * rx
        val ey = sin(a) * ry
        val x = cx + ex * cr - ey * sr
        val y = cy + ex * sr + ey * cr
        if (i > 0) buf.add(px, py, x, y)
        px = x; py = y
    }
}

/** A whole ellipse as dashes (two segments on, one off) that slide round with [phase] (turns). */
private fun dashedOval(buf: LineBuf, cx: Float, cy: Float, rx: Float, ry: Float, phase: Float, segs: Int = 60) {
    val shift = (phase * segs).toInt()
    var px = cx + rx
    var py = cy
    for (i in 1..segs) {
        val a = TAU * i / segs
        val x = cx + cos(a) * rx
        val y = cy + sin(a) * ry
        if ((i + shift).mod(3) != 2) buf.add(px, py, x, y)
        px = x; py = y
    }
}

/**
 * A ragged, roughly round cluster of golden light, not a sphere: a lumpy outline of streaks
 * that each flow round at their own speed, a translucent globe of circuit arcs, glowing
 * ribbons, a hollow middle with a ring core, comet tails, sweeping data streaks. It has no
 * body or rim, so it floats over the screen. Every speed is an integer multiple of [spin] or
 * [wob] (each wraps 0..1 once per period), so loops are seamless. [energy] makes it brighter,
 * longer-streaked and wider.
 */
private fun DrawScope.drawOrb(
    colors: List<Color>, core: Color, spin: Float, wob: Float, energy: Float, alpha0: Float, build: Float,
) {
    // [build] 0..1 is the appear animation: streaks fly in from far out, stretched, and the
    // inside fills in; everything fades up with it. Dim overall, so it reads as translucent.
    val alpha = alpha0 * build * 0.5f
    val full = size.minDimension / 2
    val tau = TAU
    val r = full * (0.78f + 0.04f * energy) * (1f + 0.025f * sin(tau * wob))
    val dp = 1.dp.toPx()
    val pulse = 0.5f + 0.5f * sin(tau * wob)
    val glow = (0.8f + 0.4f * energy) * (0.94f + 0.06f * sin(tau * wob * 7f))
    val cx = center.x
    val cy = center.y

    // Hollow: no fill, only a faint warm haze hugging the shell (clear in the centre).
    drawCircle(
        Brush.radialGradient(
            0.0f to Color.Transparent,
            0.55f to Color.Transparent,
            0.80f to colors[1].copy(alpha = (0.10f + 0.10f * energy) * alpha),
            1.0f to Color.Transparent,
            center = center, radius = full,
        ),
        radius = full,
    )

    // The outline is lumpy: it bulges and dents at a few places, and ripples.
    fun edge(turn: Float): Float {
        val a = tau * turn
        return 1f + 0.08f * sin(2 * a + 1f) + 0.06f * sin(3 * a + 2.2f) + 0.04f * sin(5 * a) +
            0.045f * sin(tau * (wob + turn * 3f)) - 0.035f * sin(tau * (2 * wob - turn * 5f))
    }

    // ---- build the geometry (nothing is drawn yet) ----

    // Globe: meridians swing round (flashing bright as they pass edge-on) as dashes that crawl;
    // latitude rings crawl the other way.
    for (k in 0 until 6) {
        val cw = cos(tau * (spin + k / 6f))
        val w = (abs(cw) * r * 0.92f).coerceAtLeast(1f)
        val a = ((0.22f + 0.55f * (1f - abs(cw))) + 0.15f * energy) * alpha
        dashedOval(MER_B.buf(k % 3, a), cx, cy, w, r * 0.92f, spin * 2f)
    }
    for (j in -2..2) {
        val y = j * 0.33f * r
        val rx = r * 0.92f * sqrt((1f - (y / (r * 0.92f)).let { it * it }).coerceAtLeast(0.02f))
        dashedOval(LAT_B.buf((j + 2) % 3, (0.30f + 0.15f * energy) * alpha), cx, cy + y, rx, rx * 0.22f, -spin * 1.5f, 48)
    }

    // Big glowing ribbons circling the core at different tilts (drawn in 3 widths for the glow).
    for (i in 0 until 4) {
        val squash = 0.34f + 0.14f * i
        val dir = if (i % 2 == 0) 1 else -1
        arcTo(RIB[(i % 2) * 3], cx, cy, r * 0.88f, r * 0.88f * squash, 60f * i + 360f * spin * dir, 20f * i, 215f - 20f * i, 96)
    }
    for (g in 0 until 2) { RIB[g * 3 + 1].copyFrom(RIB[g * 3]); RIB[g * 3 + 2].copyFrom(RIB[g * 3]) }

    // Inner circuit fragments, only in the outer half: the middle stays hollow.
    for (c in CHIPS) {
        val a = tau * (c.turn - spin * (1 + (c.seed * 2).toInt()))
        val rr = r * c.rad * (0.5f + 0.5f * edge(c.turn)) * (0.3f + 0.7f * build)
        val x = cx + cos(a) * rr
        val y = cy + sin(a) * rr
        val l = r * c.len
        val flick = 0.45f + 0.55f * sin(tau * (wob * (1 + (c.seed * 3).toInt()) + c.seed * 7f))
        val ci = if (c.bright > 0.7f) 2 else (c.seed * 3).toInt().coerceIn(0, 2)
        val ca = ((0.38f + 0.7f * c.bright) * (0.3f + 0.7f * flick) * glow * alpha).coerceIn(0f, AMAX)
        if (c.horizontal) CHIP_B.add(ci, ca, x - l, y, x + l, y) else CHIP_B.add(ci, ca, x, y - l, x, y + l)
    }

    // Broken ring fragments (outer rings only) and thick ribbed bands near the rim.
    for (k in 3 until 8) {
        val rk = r * (0.22f + 0.095f * k)
        val deg = 360f * spin * (if (k % 2 == 0) 1 else -1) * (1 + k % 2)
        for (s in 0 until 4) {
            arcTo(RING[(s + k) % 3], cx, cy, rk, rk, 0f, deg + s * 90f + k * 23f, RING_SWEEPS[(s + k) % 6], 64)
        }
    }
    for (b in 0 until 3) {
        val rb = r * (0.78f + 0.085f * b) * (1f + 0.02f * sin(tau * (wob + b / 3f)))
        val deg = 360f * spin + b * 47f
        for (s in 0 until 5) {
            val sweep = RING_SWEEPS[(s + b) % 6] * 1.7f
            for (rib in 0 until 2) {
                val rr = rb + (rib - 0.5f) * 2.4f * dp
                arcTo(BAND[(rib + b) % 3], cx, cy, rr, rr, 0f, deg + s * 72f + b * 11f, sweep, 72)
            }
        }
    }

    // The ragged shell: each streak flows round the outline at its own speed and direction
    // and bobs in and out, so the shell keeps changing. In gusts the bright outer ones smear
    // a comet tail behind them, as if flung off the spinning edge.
    val gust = 0.35f + 0.65f * (0.5f + 0.5f * sin(tau * (2 * wob + 0.1f)))
    for (s in SHELL) {
        val tt = s.turn + spin * s.speed
        val a = tau * tt
        val bob = 1f + 0.05f * sin(tau * (wob * (1 + (s.seed * 3).toInt()) + s.seed * 5f))
        val rr = r * s.rad * edge(tt) * bob * (1f + (1f - build) * (0.8f + 1.2f * s.seed))
        val dx = cos(a)
        val dy = sin(a)
        val x = cx + dx * rr
        val y = cy + dy * rr
        val flick = 0.5f + 0.5f * sin(tau * (wob * (1 + (s.seed * 3).toInt()) + s.seed * 9f))
        val l = r * s.len * (1f + 0.5f * energy) * (0.7f + 0.6f * flick) * (1f + (1f - build) * 2f)
        val ci = if (s.bright > 0.65f) 2 else (s.seed * 3).toInt().coerceIn(0, 1)
        val ca = ((0.35f + 0.85f * s.bright) * (0.5f + 0.5f * flick) * glow * alpha).coerceIn(0f, AMAX)
        if (s.radial) SHELL_B.add(ci, ca, x, y, x + dx * l, y + dy * l)
        else SHELL_B.add(ci, ca, x, y, x - dy * l * 1.7f, y + dx * l * 1.7f)
        if (s.rad > 0.8f && s.bright > 0.45f) {
            val tl = r * 0.20f * gust * (1f + energy)
            TAIL_B.add(ci, ca * 0.55f, x, y, x + dy * tl, y - dx * tl)
        }
    }

    // Fast data streaks sweeping across the face, fading in and out as they travel.
    for (i in 0 until 12) {
        val u = (wob * (1 + i % 3) + hash(i, 31)) % 1f
        val yy = cy + (hash(i, 32) - 0.5f) * r * 1.5f
        val half = sqrt(((r * 0.95f) * (r * 0.95f) - (yy - cy) * (yy - cy)).coerceAtLeast(0f))
        val x = cx - half + u * 2f * half
        SWEEP_B.add(2, 0.75f * sin(PI.toFloat() * u) * alpha * glow, x - r * 0.24f, yy, x, yy)
    }

    // Long thin spokes fanning out from the core, turning slowly and shimmering.
    val ccx = cx + r * 0.07f
    val ccy = cy - r * 0.04f
    for (s in 0 until 30) {
        val a = tau * (s / 30f + 0.02f * hash(s, 21) + spin)
        val len = r * (0.45f + 0.55f * hash(s, 22)) * build
        val shimmer = 0.5f + 0.5f * sin(tau * (wob * (1 + s % 3) + hash(s, 23) * 5f))
        SPOKE_B.add(
            if (s % 3 == 0) 2 else 0, ((0.07f + 0.20f * shimmer) + 0.1f * energy) * alpha,
            ccx + cos(a) * r * 0.06f, ccy + sin(a) * r * 0.06f, ccx + cos(a) * len, ccy + sin(a) * len,
        )
    }

    // ---- draw it: the whole shape turns in 3D (squashes, stretches, tilts, drifts) ----
    val morph = 0.07f * sin(tau * wob)
    val tilt = 14f * sin(tau * (wob * 2 + 0.25f)) - 10f
    withTransform({
        translate(left = r * 0.04f * sin(tau * (wob + 0.3f)), top = 0f)
        rotate(tilt, center)
        scale(1f + morph, 1f - morph * 0.8f, center)
    }) {
        drawIntoCanvas { canvas ->
            val c = canvas.nativeCanvas
            c.flush(MER_B, colors, 1.1f * dp)
            c.flush(LAT_B, colors, 1.0f * dp)
            for (g in 0 until 2) {
                val glowCol = colors[g]
                c.flush(RIB[g * 3], glowCol.copy(alpha = (0.10f + 0.1f * energy) * alpha).toArgb(), 9f * dp, true)
                c.flush(RIB[g * 3 + 1], glowCol.copy(alpha = (0.26f + 0.1f * energy) * alpha).toArgb(), 4.5f * dp, true)
                c.flush(RIB[g * 3 + 2], colors[2].copy(alpha = (0.85f + 0.1f * energy) * alpha).toArgb(), 2.2f * dp, true)
            }
            c.flush(CHIP_B, colors, 1.0f * dp)
            for (i in 0 until 3) {
                c.flush(RING[i], colors[i].copy(alpha = (0.55f + 0.3f * energy) * alpha).toArgb(), 1.4f * dp)
                c.flush(BAND[i], colors[i].copy(alpha = (0.50f + 0.2f * energy) * alpha).toArgb(), 1.2f * dp)
            }
            c.flush(SHELL_B, colors, 1.2f * dp)
            c.flush(TAIL_B, colors, 1.1f * dp)
            c.flush(SWEEP_B, colors, 1.3f * dp)
            c.flush(SPOKE_B, colors, 1.0f * dp)
        }

        // Core: a bright bloom and a ring that breathes, a little off centre, with flares.
        val cc = Offset(ccx, ccy)
        drawCircle(
            Brush.radialGradient(
                listOf(colors[2].copy(alpha = 0.95f * alpha), colors[0].copy(alpha = 0.40f * alpha), Color.Transparent),
                center = cc, radius = r * 0.28f,
            ),
            radius = r * 0.28f, center = cc, blendMode = BlendMode.Plus,
        )
        drawLine(
            colors[2].copy(alpha = (0.45f + 0.3f * pulse) * alpha),
            Offset(cc.x - r * 0.55f, cc.y), Offset(cc.x + r * 0.55f, cc.y), 1.1f * dp, blendMode = BlendMode.Plus,
        )
        drawLine(
            colors[2].copy(alpha = 0.30f * alpha),
            Offset(cc.x, cc.y - r * 0.28f), Offset(cc.x, cc.y + r * 0.28f), 0.9f * dp, blendMode = BlendMode.Plus,
        )
        drawCircle(
            colors[2].copy(alpha = 0.95f * alpha), radius = r * (0.10f + 0.014f * pulse + 0.02f * energy),
            center = cc, style = Stroke(width = 2f * dp),
        )
        drawCircle(
            colors[0].copy(alpha = 0.80f * alpha), radius = r * (0.055f + 0.01f * pulse),
            center = cc, style = Stroke(width = 1.4f * dp),
        )
    }
}
