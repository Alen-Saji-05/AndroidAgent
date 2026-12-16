package com.group17.agent.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.group17.agent.ui.bubble.LivingOrb
import com.group17.agent.ui.bubble.rememberAwake

/**
 * The in-app mic, drawn as the agent's living orb (the same character as the
 * floating bubble). It drifts for a moment when shown or touched, then holds
 * still; it moves and swells with the voice level while listening. [size]
 * includes the halo; the sphere is ~3/4 of it.
 */
@Composable
fun OrbButton(
    listening: Boolean,
    level: Float,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 176.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.92f
            listening -> 1f + level * 0.12f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 300f), label = "scale",
    )
    val energy = when {
        !enabled -> 0.1f
        listening -> 0.6f + 0.4f * level
        else -> 0.4f
    }
    val alpha = if (enabled) 1f else 0.38f
    val awake = rememberAwake(pressed)

    Box(
        modifier = modifier
            .size(size)
            .scale(scale)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
            .semantics {
                role = Role.Button
                contentDescription = if (listening) "Stop listening" else "Speak a command"
                stateDescription = if (listening) "Listening" else "Idle"
            },
        contentAlignment = Alignment.Center,
    ) {
        LivingOrb(Modifier.size(size), energy = energy, alpha = alpha, moving = enabled && (listening || awake))
        Icon(
            imageVector = if (listening) Icons.Rounded.Stop else Icons.Rounded.Mic,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.92f * alpha),
            modifier = Modifier.size(size * 0.2f),
        )
    }
}
