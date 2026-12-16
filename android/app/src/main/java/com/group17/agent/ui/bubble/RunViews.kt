package com.group17.agent.ui.bubble

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.group17.agent.ui.BubbleState
import com.group17.agent.ui.components.StepCard
import com.group17.agent.ui.components.stoppedLabel
import kotlinx.coroutines.delay

// Text here (goal, status, steps, the approval question) comes from the
// planner and other apps' screens: untrusted (D16). Plain Text only.

/**
 * The run pill at the bottom: the orb, what the agent is doing, and Stop.
 * After the run it shows the result for a few seconds (tap to dismiss).
 */
@Composable
fun RunPill(mode: BubbleMode, run: BubbleState, actions: BubbleActions) {
    val result = run.lastResult.takeIf { mode == BubbleMode.RESULT }
    // Floats over a live, unblurred app: the denser glass keeps the text readable.
    GlassPane(
        shape = CircleShape,
        density = GlassDensity.Dense,
        modifier = Modifier.fillMaxSize().padding(4.dp),
    ) {
        Row(
            Modifier.fillMaxSize().padding(start = 6.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                // Moves while the agent works; holds still on the result.
                LivingOrb(Modifier.fillMaxSize(), energy = if (result == null) 0.65f else 0.25f, moving = result == null)
                if (result != null) {
                    Icon(
                        if (result.succeeded) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = androidx.compose.ui.graphics.Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() }, indication = null,
                        onClickLabel = if (result == null) "Show steps" else "Dismiss",
                        onClick = { if (result == null) actions.onShowSteps() else actions.onResultTap() },
                    )
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.Center,
            ) {
                if (result == null) {
                    Text(
                        "Working on it · step ${run.steps.size + 1}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        run.status.removePrefix(stepPrefix(run.status)).ifBlank { run.goal },
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(
                        stoppedLabel(result.stopped),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (result.succeeded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                    Text(
                        result.reason ?: result.goal,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (result == null) {
                FilledTonalIconButton(
                    onClick = actions::onStop,
                    modifier = Modifier.size(48.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                    ),
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = "Stop the task")
                }
            }
        }
    }
}

/** "Step 3: Tap the search bar" -> "Step 3: " (the pill shows the number separately). */
private fun stepPrefix(status: String): String =
    Regex("^Step \\d+: ").find(status)?.value ?: ""

/** The run's steps so far, in a card above the pill area. The agent keeps working underneath. */
@Composable
fun StepsSheet(run: BubbleState, blurred: Boolean, actions: BubbleActions) {
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.6f).dp
    val list = rememberLazyListState()
    LaunchedEffect(run.steps.size) { if (run.steps.isNotEmpty()) list.animateScrollToItem(run.steps.size - 1) }
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = if (blurred) 0.18f else 0.4f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null,
                onClickLabel = "Hide steps", onClick = actions::onHideSteps,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        GlassPane(
            shape = MaterialTheme.shapes.extraLarge,
            modifier = Modifier
                .padding(16.dp)
                .padding(bottom = 72.dp)
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "“${run.goal}”",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f).semantics { heading() },
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(onClick = actions::onHideSteps) {
                        Icon(Icons.Rounded.ExpandMore, contentDescription = "Hide steps")
                    }
                }
                if (run.status.isNotBlank()) {
                    Text(
                        run.status, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                LazyColumn(
                    state = list,
                    modifier = Modifier.heightIn(max = maxHeight),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    items(run.steps.size) { i -> StepCard(run.steps[i]) }
                }
                FilledTonalButton(onClick = actions::onStop, modifier = Modifier.align(Alignment.End)) {
                    Icon(Icons.Rounded.Stop, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Stop task")
                }
            }
        }
    }
}

/**
 * The confirmation gate's UI (D15): a still, warning-coloured orb and a card
 * with Deny (left) and Approve (right). Nothing here answers on its own: no
 * timeout-to-approve, no default button, scrim taps and Back do nothing, and
 * Approve is disarmed for a moment after the card appears so a tap that was
 * already on its way can't land on it.
 */
@Composable
fun ApprovalScreen(question: String, bottomInsetPx: Int, actions: BubbleActions) {
    var armed by remember(question) { mutableStateOf(false) }
    LaunchedEffect(question) { delay(BubbleController.APPROVE_ARM_MS); armed = true }

    val reduceMotion = rememberReduceMotion()
    var grown by remember { mutableStateOf(reduceMotion) }
    LaunchedEffect(Unit) { grown = true }
    val orb by animateDpAsState(
        if (grown) 140.dp else BubbleController.RESTING_ORB_DP.dp,
        if (reduceMotion) snap() else spring(dampingRatio = 0.7f, stiffness = 300f), label = "orb",
    )
    val restCenterFromBottom = with(LocalDensity.current) { bottomInsetPx.toDp() } +
        (BubbleController.WINDOW_DP / 2).dp
    val orbBottom = (restCenterFromBottom - orb / 2).coerceAtLeast(0.dp)

    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f))
            // Swallow taps: the scrim is not a way to answer.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(bottom = orbBottom),
        ) {
            // Glass with a warning edge. The backdrop is dimmed but deliberately
            // not blurred: the user should see what the agent is about to act on.
            GlassPane(
                shape = MaterialTheme.shapes.extraLarge,
                edge = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Assertive },
            ) {
                Column(
                    Modifier.padding(24.dp).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        Icons.Rounded.WarningAmber, contentDescription = null,
                        tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(32.dp),
                    )
                    Text(
                        "Approve this step?",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(question, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                    Text(
                        "The agent wants to do this next. Nothing happens unless you approve.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = actions::onDeny) { Text("Deny") }
                        Button(
                            onClick = actions::onApprove,
                            enabled = armed,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                        ) { Text("Approve") }
                    }
                }
            }
            Spacer(Modifier.size(12.dp))
            Box(Modifier.size(orb).semantics { contentDescription = "Approval needed" }) {
                LivingOrb(Modifier.fillMaxSize(), warning = true)   // warning colours, motion frozen
            }
        }
    }
}
