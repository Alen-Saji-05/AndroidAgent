package com.group17.agent.ui.bubble

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.group17.agent.ui.BubbleState
import com.group17.agent.ui.components.stoppedLabel

/**
 * Everything drawn in the bubble's overlay window. Resting: the small living
 * orb at the bottom centre. Expanded: a scrim, the orb growing in place, and a
 * card above it. Voice, the command card, run progress and approval move into
 * the bubble in phases 4–5.
 */
@Composable
fun BubbleOverlay(
    expanded: Boolean,
    state: BubbleState,
    bottomInsetPx: Int,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onHide: () -> Unit,
    onCollapse: () -> Unit,
    onOpenApp: () -> Unit,
) {
    if (!expanded) RestingOrb(onTap, onLongPress, onHide)
    else ExpandedPanel(state, bottomInsetPx, onCollapse, onOpenApp)
}

@Composable
private fun RestingOrb(onTap: () -> Unit, onLongPress: () -> Unit, onHide: () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (pressed) 0.88f else 1f, spring(dampingRatio = 0.45f, stiffness = 500f), label = "press",
    )
    Box(
        Modifier
            .fillMaxSize()
            .scale(scale)
            .semantics {
                role = Role.Button
                contentDescription = "Agent assistant"
                onClick(label = "Open") { onTap(); true }
                onLongClick(label = "Hide until the app is opened") { onLongPress(); true }
                customActions = listOf(CustomAccessibilityAction("Hide bubble") { onHide(); true })
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = { pressed = true; tryAwaitRelease(); pressed = false },
                    onTap = { onTap() },
                    onLongPress = { onLongPress() },
                )
            },
    ) {
        LivingOrb(Modifier.fillMaxSize(), energy = if (pressed) 0.7f else 0.35f)
    }
}

@Composable
private fun ExpandedPanel(
    state: BubbleState,
    bottomInsetPx: Int,
    onCollapse: () -> Unit,
    onOpenApp: () -> Unit,
) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }

    // The orb grows from its resting size, centred on the same spot.
    val orb by animateDpAsState(
        if (shown) BubbleController.EXPANDED_ORB_DP.dp else BubbleController.RESTING_ORB_DP.dp,
        spring(dampingRatio = 0.55f, stiffness = 260f), label = "orb",
    )
    val restCenterFromBottom = with(LocalDensity.current) { bottomInsetPx.toDp() } +
        (BubbleController.WINDOW_DP / 2).dp
    val orbBottom = (restCenterFromBottom - orb / 2).coerceAtLeast(0.dp)

    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null,
                onClickLabel = "Close", onClick = onCollapse,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(bottom = orbBottom),
        ) {
            AnimatedVisibility(
                visible = shown,
                enter = fadeIn() + slideInVertically { it / 4 } + scaleIn(initialScale = 0.92f),
                exit = fadeOut(),
            ) {
                ElevatedCard(
                    shape = MaterialTheme.shapes.extraLarge,
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .widthIn(max = 480.dp)
                        .fillMaxWidth()
                        // Swallow taps on the card so they don't reach the scrim.
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
                ) {
                    Column(
                        Modifier.padding(24.dp).fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            "How can I help?",
                            style = MaterialTheme.typography.headlineSmall,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            "Talking to the bubble is coming next. For now, open Agent to give a command.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        state.lastResult?.let { last ->
                            // Goal and reason are plain text: untrusted (D16).
                            Text(
                                "Last: “${last.goal}” · ${stoppedLabel(last.stopped)}",
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            last.reason?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton(onClick = onCollapse) { Text("Close") }
                            Button(onClick = onOpenApp) {
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null)
                                Spacer(Modifier.size(8.dp))
                                Text("Open Agent")
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.size(12.dp))
            Box(
                Modifier
                    .size(orb)
                    .semantics { contentDescription = "Agent assistant, open" },
            ) {
                LivingOrb(Modifier.fillMaxSize(), energy = 0.85f)
            }
        }
    }
}
