package com.group17.agent.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.automirrored.rounded.TrendingFlat
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.group17.agent.core.StepRecord
import com.group17.agent.ui.RunSummary

// Step text comes from the planner and other apps' screens: untrusted (D16).
// Everything here renders it as plain Text, never as links or markup.

private data class Outcome(val label: String, val icon: ImageVector, val tone: Tone)
private enum class Tone { GOOD, NEUTRAL, BAD, WARN }

private fun outcomeOf(rec: StepRecord): Outcome = when {
    rec.update == "denied" -> Outcome("Denied", Icons.Rounded.Block, Tone.BAD)
    rec.update == "needs_confirmation" -> Outcome("Needs approval", Icons.Rounded.WarningAmber, Tone.WARN)
    rec.verdict == "success" || rec.update == "done" -> Outcome("Done", Icons.Rounded.CheckCircle, Tone.GOOD)
    rec.verdict == "progress" || rec.update == "advance" -> Outcome("Progress", Icons.AutoMirrored.Rounded.TrendingFlat, Tone.GOOD)
    rec.verdict == "failed" || rec.update == "blocked" -> Outcome("Failed", Icons.Rounded.ErrorOutline, Tone.BAD)
    rec.verdict == "no_effect" || rec.update == "retry" -> Outcome("Retrying", Icons.Rounded.Refresh, Tone.NEUTRAL)
    else -> Outcome("Unclear", Icons.AutoMirrored.Rounded.HelpOutline, Tone.NEUTRAL)
}

@Composable
private fun toneColors(tone: Tone): Pair<Color, Color> = with(MaterialTheme.colorScheme) {
    when (tone) {
        Tone.GOOD -> primaryContainer to onPrimaryContainer
        Tone.NEUTRAL -> surfaceVariant to onSurfaceVariant
        Tone.BAD -> errorContainer to onErrorContainer
        Tone.WARN -> tertiaryContainer to onTertiaryContainer
    }
}

/** One step of a run: number, subgoal, the action taken, and the verifier's outcome. */
@Composable
fun StepCard(rec: StepRecord, modifier: Modifier = Modifier) {
    val outcome = outcomeOf(rec)
    val (bg, fg) = toneColors(outcome.tone)
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            Box(
                Modifier.size(32.dp).background(bg, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text("${rec.step}", style = MaterialTheme.typography.labelLarge, color = fg)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(rec.subgoal, style = MaterialTheme.typography.titleSmall)
                rec.action?.let {
                    Text(
                        it, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (rec.note.isNotBlank()) {
                    Text(
                        rec.note, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Row(
                Modifier.background(bg, MaterialTheme.shapes.small).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(outcome.icon, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
                Text(outcome.label, style = MaterialTheme.typography.labelSmall, color = fg)
            }
        }
    }
}

/** Human wording for RunResult.stopped. */
fun stoppedLabel(stopped: String): String = when (stopped) {
    "done" -> "Task complete"
    "blocked" -> "Couldn't finish: the agent got stuck"
    "max_steps" -> "Stopped: too many steps"
    "denied" -> "Stopped: you denied a step"
    "cancelled" -> "Stopped by you"
    "unreadable" -> "Stopped: couldn't read the screen"
    "ambiguous" -> "Stopped: more than one contact fits that name"
    "error" -> "Stopped: something went wrong"
    else -> "Finished: $stopped"
}

/** The header of the current run: the goal plus a live status or the final result. */
@Composable
fun RunHeaderCard(
    goal: String,
    status: String,
    running: Boolean,
    result: RunSummary?,
    modifier: Modifier = Modifier,
) {
    val done = !running && result != null
    val container = when {
        !done -> MaterialTheme.colorScheme.secondaryContainer
        result!!.succeeded -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.errorContainer
    }
    val content = when {
        !done -> MaterialTheme.colorScheme.onSecondaryContainer
        result!!.succeeded -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onErrorContainer
    }
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("“$goal”", style = MaterialTheme.typography.titleMedium)
            if (running) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                if (status.isNotBlank()) {
                    Text(
                        status, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            } else if (result != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (result.succeeded) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stoppedLabel(result.stopped), style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                result.reason?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}
