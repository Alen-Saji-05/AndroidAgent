package com.group17.agent.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.clickable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.group17.agent.ui.theme.LocalOrbColors

/**
 * The in-app mic, drawn as the assistant orb: a layered radial gradient that
 * breathes slowly while idle and swells with the voice level while listening.
 * (The full morphing orb for the floating bubble comes with phase 4; this
 * shares its palette so the two read as the same character.)
 */
@Composable
fun OrbButton(
    listening: Boolean,
    level: Float,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 128.dp,
) {
    val colors = LocalOrbColors.current.calm
    val breathe = rememberInfiniteTransition(label = "breathe")
    val idle by breathe.animateFloat(
        initialValue = 0.97f, targetValue = 1.03f,
        animationSpec = infiniteRepeatable(tween(2400), RepeatMode.Reverse), label = "idle",
    )
    val voice by animateFloatAsState(
        targetValue = if (listening) 1.04f + level * 0.18f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 300f), label = "voice",
    )
    val scale = if (listening) voice else if (enabled) idle else 1f
    val alpha = if (enabled) 1f else 0.38f

    Box(
        modifier = modifier
            .size(size)
            .scale(scale)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics {
                role = Role.Button
                contentDescription = if (listening) "Stop listening" else "Speak a command"
                stateDescription = if (listening) "Listening" else "Idle"
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.matchParentSize()) {
            val r = this.size.minDimension / 2
            drawCircle(Brush.radialGradient(
                listOf(colors[0].copy(alpha = alpha), colors[2].copy(alpha = alpha)),
                center = center, radius = r,
            ))
            drawCircle(Brush.radialGradient(
                listOf(colors[1].copy(alpha = 0.75f * alpha), Color.Transparent),
                center = Offset(center.x - r * 0.3f, center.y - r * 0.35f), radius = r * 0.9f,
            ))
            drawCircle(Brush.radialGradient(
                listOf(Color.White.copy(alpha = 0.35f * alpha), Color.Transparent),
                center = Offset(center.x - r * 0.25f, center.y - r * 0.45f), radius = r * 0.45f,
            ))
        }
        Icon(
            imageVector = if (listening) Icons.Rounded.Stop else Icons.Rounded.Mic,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimary.copy(alpha = alpha),
            modifier = Modifier.size(size * 0.32f),
        )
    }
}
