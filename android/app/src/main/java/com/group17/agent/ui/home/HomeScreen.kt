package com.group17.agent.ui.home

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.group17.agent.WakeStatus
import com.group17.agent.core.StepRecord
import com.group17.agent.ui.BubblePhase
import com.group17.agent.ui.BubbleState
import com.group17.agent.ui.RunSummary
import com.group17.agent.ui.components.OrbButton
import com.group17.agent.ui.components.RunHeaderCard
import com.group17.agent.ui.components.StatusChip
import com.group17.agent.ui.components.StepCard
import com.group17.agent.ui.components.stoppedLabel
import com.group17.agent.ui.theme.AgentTheme

private val SUGGESTIONS = listOf(
    "Open Chrome and search for pizza",
    "Get directions to the airport in Maps",
    "Set an alarm for 7 am",
)

/** Everything the home screen can ask for. Stateless: the screen only reports taps. */
data class HomeActions(
    val onCommandChange: (String) -> Unit = {},
    val onMic: () -> Unit = {},
    val onSend: () -> Unit = {},
    val onStop: () -> Unit = {},
    val onSuggestion: (String) -> Unit = {},
    val onCheckConnection: () -> Unit = {},
    val onOpenAccessibility: () -> Unit = {},
    val onRequestMic: () -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val onBubbleToggle: (Boolean) -> Unit = {},
    val onOpenAssistantSettings: () -> Unit = {},
    val onWakeWordToggle: (Boolean) -> Unit = {},
    val onMessageShown: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(state: HomeUiState, actions: HomeActions) {
    val snackbar = remember { SnackbarHostState() }
    val l = state.local
    val run = state.run
    var openRun by remember { mutableStateOf<RunSummary?>(null) }

    LaunchedEffect(l.message) {
        l.message?.let { snackbar.showSnackbar(it); actions.onMessageShown() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Agent") },
                actions = {
                    IconButton(onClick = actions.onOpenSettings) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).imePadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "status") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    StatusChip(l.connection, onClick = {
                        if (l.connection == Connection.SERVICE_OFF) actions.onOpenAccessibility()
                        else actions.onCheckConnection()
                    })
                }
            }

            // Setup checklist: only the steps still to do.
            if (l.connection == Connection.SERVICE_OFF) item(key = "setup-a11y") {
                SetupCard(
                    icon = Icons.Rounded.Accessibility,
                    title = "Turn on the Agent service",
                    body = "The agent reads the screen and taps for you through an accessibility " +
                        "service. It acts only when you give it a command.",
                    action = "Open settings", onAction = actions.onOpenAccessibility,
                )
            }
            if (!l.micGranted) item(key = "setup-mic") {
                SetupCard(
                    icon = Icons.Rounded.Mic,
                    title = "Allow the microphone",
                    body = "To speak commands. Speech is recognised on the phone. You can always type instead.",
                    action = "Allow", onAction = actions.onRequestMic,
                )
            }
            if (l.keysMissing) item(key = "setup-keys") {
                SetupCard(
                    icon = Icons.Rounded.Key,
                    title = "Add your API keys",
                    body = "The planner and grounder need a Gemini key and a Groq key.",
                    action = "Open settings", onAction = actions.onOpenSettings,
                )
            }

            if (l.connection == Connection.READY_ON_DEVICE) {
                item(key = "bubble") { BubbleToggleCard(l.bubbleEnabled, actions.onBubbleToggle) }
                item(key = "assistant") { AssistantCard(l.isAssistant, actions.onOpenAssistantSettings) }
                item(key = "wake") {
                    WakeWordCard(l.wakeWordEnabled, state.wake, actions.onWakeWordToggle)
                }
            }

            item(key = "orb") {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    OrbButton(
                        listening = l.listening,
                        level = l.level,
                        enabled = !run.running,
                        onClick = { if (l.micGranted) actions.onMic() else actions.onRequestMic() },
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        l.hint,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }

            item(key = "command") {
                OutlinedTextField(
                    value = l.command,
                    onValueChange = actions.onCommandChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Command") },
                    placeholder = { Text("Say or type what to do") },
                    enabled = !run.running,
                    singleLine = false,
                    maxLines = 4,
                    shape = MaterialTheme.shapes.large,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (state.canSend) actions.onSend() }),
                    trailingIcon = {
                        IconButton(onClick = actions.onSend, enabled = state.canSend) {
                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Run command")
                        }
                    },
                )
            }

            if (run.goal.isNotEmpty() && (run.running || run.lastResult != null)) {
                item(key = "run-header") {
                    RunHeaderCard(
                        goal = run.goal, status = run.status, running = run.running,
                        result = run.lastResult.takeIf { !run.running },
                    )
                }
                if (run.phase == BubblePhase.APPROVAL && run.approvalQuestion != null) item(key = "approval") {
                    ApprovalNotice(run.approvalQuestion, run.onPc)
                }
                items(run.steps.size, key = { "step-$it" }) { i -> StepCard(run.steps[i]) }
                if (run.running && !run.onPc) item(key = "stop") {
                    OutlinedButton(onClick = actions.onStop, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.StopCircle, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Stop")
                    }
                }
            } else {
                item(key = "suggestions") { Suggestions(enabled = !run.running, onPick = actions.onSuggestion) }
            }

            val recent = if (!run.running && run.lastResult != null) run.history.drop(1) else run.history
            if (recent.isNotEmpty()) {
                item(key = "recent-title") {
                    Text(
                        "Recent", style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 8.dp).semantics { heading() },
                    )
                }
                items(recent.size, key = { "recent-$it" }) { i ->
                    RecentRun(recent[i], onClick = { openRun = recent[i] })
                }
            }
        }
    }

    openRun?.let { r ->
        ModalBottomSheet(onDismissRequest = { openRun = null }) {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item { RunHeaderCard(goal = r.goal, status = "", running = false, result = r) }
                items(r.steps) { StepCard(it) }
            }
        }
    }
}

@Composable
private fun SetupCard(icon: ImageVector, title: String, body: String, action: String, onAction: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FilledTonalButton(onClick = onAction, modifier = Modifier.align(Alignment.End)) { Text(action) }
        }
    }
}

@Composable
private fun BubbleToggleCard(enabled: Boolean, onToggle: (Boolean) -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            leadingContent = { Icon(Icons.Rounded.BubbleChart, contentDescription = null) },
            headlineContent = { Text("Always show the orb") },
            supportingContent = {
                Text(
                    if (enabled) "The orb stays at the bottom of the screen, over any app. Tap it to talk; " +
                        "long-press to hide it until you open this app again."
                    else "Off: the orb appears only when you call it (long-press the power button or say " +
                        "\u201CHey Agent\u201D) and while a task runs, then goes away."
                )
            },
            trailingContent = { Switch(checked = enabled, onCheckedChange = onToggle) },
            modifier = Modifier.toggleable(value = enabled, role = Role.Switch, onValueChange = onToggle),
        )
    }
}

/**
 * Summon the bubble like a phone assistant (D31). A choice, not a setup step:
 * it replaces the phone's current assistant (Google's, Gemini) for the gesture.
 */
@Composable
private fun AssistantCard(isAssistant: Boolean, onOpen: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            leadingContent = { Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null) },
            headlineContent = { Text("Call it like an assistant") },
            supportingContent = {
                Text(
                    if (isAssistant) "On. Long-press the power button (or swipe up from a bottom corner) to " +
                        "call the bubble over any app."
                    else "Make Agent your digital assistant, then long-press the power button to call the " +
                        "bubble over any app. It replaces your current assistant for that gesture."
                )
            },
            trailingContent = {
                TextButton(onClick = onOpen) { Text(if (isAssistant) "Change" else "Set up") }
            },
        )
    }
}

/**
 * The optional "Hey Agent" wake word (D32). Off by default; the cost (the mic
 * stays on while the phone is unlocked) is stated before it is switched on.
 */
@Composable
private fun WakeWordCard(enabled: Boolean, status: WakeStatus, onToggle: (Boolean) -> Unit) {
    val error = status.state == WakeStatus.State.ERROR
    val text = when {
        error -> status.detail
        enabled && status.state != WakeStatus.State.OFF -> status.detail +
            if (status.state == WakeStatus.State.LISTENING) ". Paused while locked or busy." else ""
        else -> "Hands-free: say \u201CHey Agent\u201D to call the bubble. Works offline after a one-time " +
            "40 MB download. The mic stays on while the phone is unlocked (some battery); paused when " +
            "locked. Commands still need a tap of Run."
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            leadingContent = { Icon(Icons.Rounded.RecordVoiceOver, contentDescription = null) },
            headlineContent = { Text("\u201CHey Agent\u201D") },
            supportingContent = {
                Text(
                    text,
                    color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            },
            trailingContent = {
                Switch(
                    checked = enabled && !error,
                    onCheckedChange = onToggle,
                    modifier = Modifier.semantics { contentDescription = "Listen for Hey Agent" },
                )
            },
        )
    }
}

/** Shown on the home screen while a step waits for approval; the answer is given elsewhere. */
@Composable
private fun ApprovalNotice(question: String, onPc: Boolean) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive },
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Rounded.WarningAmber, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Approval needed", style = MaterialTheme.typography.titleMedium)
                Text(question, style = MaterialTheme.typography.bodyMedium)   // plain text: untrusted (D16)
                Text(
                    if (onPc) "Approve or deny it on the PC." else "Approve or deny it in the bubble at the bottom of the screen.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Suggestions(enabled: Boolean, onPick: (String) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Try", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SUGGESTIONS.forEach { s ->
                SuggestionChip(onClick = { onPick(s) }, label = { Text(s) }, enabled = enabled)
            }
        }
    }
}

@Composable
private fun RecentRun(run: RunSummary, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            leadingContent = {
                Icon(
                    if (run.succeeded) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                    contentDescription = if (run.succeeded) "Succeeded" else "Did not finish",
                    tint = if (run.succeeded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            },
            headlineContent = { Text(run.goal, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text("${stoppedLabel(run.stopped)} · ${run.steps.size} steps") },
            trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) },
        )
    }
}

// ------------------------------------------------------------------ previews

private val sampleSteps = listOf(
    StepRecord(1, "s1", "Open Chrome", "launch com.android.chrome", "advance", verdict = "success"),
    StepRecord(2, "s2", "Tap the search bar", "tap (540, 210)", "advance", verdict = "progress"),
    StepRecord(3, "s3", "Type 'pizza' and search", "type 'pizza'", "retry", verdict = "no_effect"),
)

private val idleState = HomeUiState(
    HomeLocal(connection = Connection.READY_ON_DEVICE, micGranted = true),
    BubbleState(history = listOf(RunSummary("Set an alarm for 7 am", "done", sampleSteps.take(2)))),
)

private val runningState = HomeUiState(
    HomeLocal(connection = Connection.READY_ON_DEVICE, micGranted = true, hint = DEFAULT_HINT),
    BubbleState(
        phase = BubblePhase.WORKING, goal = "Open Chrome and search for pizza",
        status = "Typing 'pizza'…", steps = sampleSteps,
    ),
)

private val setupState = HomeUiState(
    HomeLocal(connection = Connection.SERVICE_OFF, micGranted = false, keysMissing = true),
    BubbleState(),
)

@Preview(name = "Idle · light", showBackground = true)
@Composable
private fun PreviewIdle() = AgentTheme(dynamicColor = false) { HomeScreen(idleState, HomeActions()) }

@Preview(name = "Running · dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun PreviewRunning() = AgentTheme(darkTheme = true, dynamicColor = false) { HomeScreen(runningState, HomeActions()) }

@Preview(name = "Setup · large font", showBackground = true, fontScale = 1.5f)
@Composable
private fun PreviewSetup() = AgentTheme(dynamicColor = false) { HomeScreen(setupState, HomeActions()) }
