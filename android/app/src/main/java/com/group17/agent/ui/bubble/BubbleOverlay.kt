package com.group17.agent.ui.bubble

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.group17.agent.ui.BubbleState
import kotlinx.coroutines.delay

/** Everything the user can do in the bubble. */
interface BubbleActions {
    fun onRestingTap()
    fun onRestingLongPress()
    fun onHide()
    fun onOrbTap()
    fun onKeyboard()
    fun onEdit()
    fun onDraftChange(text: String)
    fun onRun(text: String)
    fun onDismiss()
    fun onOpenApp()
    fun onStop()
    fun onShowSteps()
    fun onHideSteps()
    fun onApprove()
    fun onDeny()
    fun onResultTap()
}

/**
 * Everything drawn in the bubble's overlay window. Resting: the small living
 * orb at the bottom centre. Expanded: a scrim with the large orb in the same
 * spot and, above it, what the mode needs: the live transcript, the confirm
 * card, a message, or (at the top, clear of the keyboard) the edit card.
 */
@Composable
fun BubbleOverlay(
    mode: BubbleMode,
    transcript: String,
    draft: String,
    message: String,
    messageOpensApp: Boolean,
    level: Float,
    run: BubbleState,
    approvalQuestion: String,
    bottomInsetPx: Int,
    /** The window blurs what's behind it (Android 12+, when the system allows): lighter dim. */
    backdropBlurred: Boolean,
    actions: BubbleActions,
) {
    CompositionLocalProvider(LocalBackdropBlurred provides backdropBlurred) {
        BubbleContent(mode, transcript, draft, message, messageOpensApp, level, run, approvalQuestion,
            bottomInsetPx, backdropBlurred, actions)
    }
}

@Composable
private fun BubbleContent(
    mode: BubbleMode, transcript: String, draft: String, message: String, messageOpensApp: Boolean,
    level: Float, run: BubbleState, approvalQuestion: String, bottomInsetPx: Int,
    backdropBlurred: Boolean, actions: BubbleActions,
) {
    when (mode) {
        BubbleMode.RESTING -> RestingOrb(actions)
        BubbleMode.WORKING, BubbleMode.RESULT -> RunPill(mode, run, actions)
        BubbleMode.STEPS -> StepsSheet(run, backdropBlurred, actions)
        BubbleMode.APPROVAL -> ApprovalScreen(approvalQuestion, bottomInsetPx, actions)
        else -> Expanded(mode, transcript, draft, message, messageOpensApp, level, bottomInsetPx, backdropBlurred, actions)
    }
}

@Composable
private fun RestingOrb(actions: BubbleActions) {
    var pressed by remember { mutableStateOf(false) }
    var touches by remember { mutableIntStateOf(0) }
    val awake = rememberAwake(touches)          // drift a moment, then hold still (battery)
    val scale by animateFloatAsState(
        if (pressed) 0.88f else 1f, spring(dampingRatio = 0.45f, stiffness = 500f), label = "press",
    )
    Box(
        Modifier
            .fillMaxSize()
            .scale(scale)
            .semantics {
                role = Role.Button
                contentDescription = "Agent assistant, tap to speak"
                onClick(label = "Speak a command") { actions.onRestingTap(); true }
                onLongClick(label = "Hide until the app is opened") { actions.onRestingLongPress(); true }
                customActions = listOf(CustomAccessibilityAction("Hide bubble") { actions.onHide(); true })
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = { pressed = true; touches++; tryAwaitRelease(); pressed = false },
                    onTap = { actions.onRestingTap() },
                    onLongPress = { actions.onRestingLongPress() },
                )
            },
    ) {
        LivingOrb(Modifier.fillMaxSize(), energy = if (pressed) 0.7f else 0.35f, moving = awake || pressed)
    }
}

@Composable
private fun Expanded(
    mode: BubbleMode,
    transcript: String,
    draft: String,
    message: String,
    messageOpensApp: Boolean,
    level: Float,
    bottomInsetPx: Int,
    blurred: Boolean,
    actions: BubbleActions,
) {
    val reduceMotion = rememberReduceMotion()
    var grown by remember { mutableStateOf(reduceMotion) }
    LaunchedEffect(Unit) { grown = true }

    // The orb grows from its resting size, centred on the same spot.
    val orb by animateDpAsState(
        if (grown) BubbleController.EXPANDED_ORB_DP.dp else BubbleController.RESTING_ORB_DP.dp,
        if (reduceMotion) snap() else spring(dampingRatio = 0.55f, stiffness = 260f), label = "orb",
    )
    val restCenterFromBottom = with(LocalDensity.current) { bottomInsetPx.toDp() } +
        (BubbleController.WINDOW_DP / 2).dp
    val orbBottom = (restCenterFromBottom - orb / 2).coerceAtLeast(0.dp)
    val energy = when (mode) {
        BubbleMode.LISTENING -> 0.55f + 0.45f * level
        BubbleMode.CONFIRM -> 0.45f
        else -> 0.3f
    }

    Box(
        Modifier
            .fillMaxSize()
            // Siri-style frosted backdrop: blurred by the window, lightly dimmed.
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = if (blurred) 0.22f else 0.55f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null,
                onClickLabel = "Close", onClick = actions::onDismiss,
            ),
    ) {
        if (mode == BubbleMode.EDITING) {
            EditCard(draft, actions, Modifier.align(Alignment.TopCenter).padding(top = 56.dp))
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = orbBottom),
        ) {
            AnimatedContent(
                targetState = mode,
                transitionSpec = {
                    if (reduceMotion) EnterTransition.None togetherWith ExitTransition.None
                    else (fadeIn() + slideInVertically { it / 4 } + scaleIn(initialScale = 0.94f)) togetherWith fadeOut()
                },
                label = "content",
            ) { m ->
                when (m) {
                    BubbleMode.LISTENING -> ListeningText(transcript)
                    BubbleMode.CONFIRM -> ConfirmCard(transcript, actions)
                    BubbleMode.MESSAGE -> MessageCard(message, messageOpensApp, actions)
                    else -> Spacer(Modifier.size(0.dp))
                }
            }
            // While typing, the edit card at the top is the whole UI: the keyboard
            // would otherwise push the orb up into the middle of the screen.
            if (mode != BubbleMode.EDITING) {
                Spacer(Modifier.size(12.dp))
                OrbRow(mode, orb, energy, actions)
            }
        }
    }
}

/** The large orb, with the keyboard shortcut beside it (balanced by a spacer). Not shown while editing. */
@Composable
private fun OrbRow(mode: BubbleMode, orb: Dp, energy: Float, actions: BubbleActions) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val side = 48.dp
        IconButton(onClick = actions::onKeyboard, modifier = Modifier.size(side).glass(CircleShape)) {
            Icon(Icons.Rounded.Keyboard, contentDescription = "Type a command")
        }
        Box(
            Modifier
                .size(orb)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null,
                    onClickLabel = if (mode == BubbleMode.LISTENING) "Stop listening" else "Speak again",
                    role = Role.Button, onClick = actions::onOrbTap,
                )
                .semantics {
                    contentDescription = if (mode == BubbleMode.LISTENING) "Listening" else "Agent assistant"
                },
        ) {
            LivingOrb(Modifier.fillMaxSize(), energy = energy)
        }
        Spacer(Modifier.size(side))
    }
}

/** Siri-style live transcript, floating over the scrim. The user's own words. */
@Composable
private fun ListeningText(transcript: String) {
    Text(
        transcript.ifBlank { "Listening…" },
        style = MaterialTheme.typography.headlineSmall,
        color = Color.White.copy(alpha = if (transcript.isBlank()) 0.7f else 1f),
        textAlign = TextAlign.Center,
        modifier = Modifier
            .padding(horizontal = 32.dp)
            .widthIn(max = 520.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun BubbleCard(content: @Composable () -> Unit) {
    GlassPane(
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
        ) { content() }
    }
}

/** Voice is input, never approval (D23): the heard command runs only on a tap of Run. */
@Composable
private fun ConfirmCard(transcript: String, actions: BubbleActions) = BubbleCard {
    Text(
        "Run this?",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        "“$transcript”",
        style = MaterialTheme.typography.titleLarge,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = actions::onEdit) {
            Icon(Icons.Rounded.Edit, contentDescription = null)
            Spacer(Modifier.size(8.dp))
            Text("Edit")
        }
        Button(onClick = { actions.onRun(transcript) }) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
            Spacer(Modifier.size(8.dp))
            Text("Run")
        }
    }
}

@Composable
private fun MessageCard(message: String, opensApp: Boolean, actions: BubbleActions) = BubbleCard {
    Text(
        message,
        style = MaterialTheme.typography.bodyLarge,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = actions::onDismiss) { Text("Close") }
        if (opensApp) {
            Button(onClick = actions::onOpenApp) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text("Open Agent")
            }
        }
    }
}

/** At the top of the screen, so the keyboard never covers it. */
@Composable
private fun EditCard(draft: String, actions: BubbleActions, modifier: Modifier) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        delay(150)                      // let the window become focusable first
        focus.requestFocus()
        keyboard?.show()
    }
    Box(modifier) {
        BubbleCard {
            OutlinedTextField(
                value = draft,
                onValueChange = actions::onDraftChange,
                label = { Text("Command") },
                placeholder = { Text("What should I do?") },
                maxLines = 4,
                shape = MaterialTheme.shapes.large,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (draft.isNotBlank()) actions.onRun(draft) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = actions::onDismiss) { Text("Cancel") }
                Button(onClick = { actions.onRun(draft) }, enabled = draft.isNotBlank()) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text("Run")
                }
            }
        }
    }
}
