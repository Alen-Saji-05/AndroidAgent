package com.group17.agent.ui.bubble

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.group17.agent.core.StepRecord
import com.group17.agent.ui.BubblePhase
import com.group17.agent.ui.BubbleState
import com.group17.agent.ui.RunSummary
import com.group17.agent.ui.theme.AgentTheme

// Previews of every bubble state, light / dark / large font. Fixed colours
// (dynamicColor = false) so they look the same on every machine.

private object NoActions : BubbleActions {
    override fun onRestingTap() {}
    override fun onRestingLongPress() {}
    override fun onHide() {}
    override fun onOrbTap() {}
    override fun onKeyboard() {}
    override fun onEdit() {}
    override fun onDraftChange(text: String) {}
    override fun onRun(text: String) {}
    override fun onDismiss() {}
    override fun onOpenApp() {}
    override fun onStop() {}
    override fun onShowSteps() {}
    override fun onHideSteps() {}
    override fun onApprove() {}
    override fun onDeny() {}
    override fun onResultTap() {}
}

private val steps = listOf(
    StepRecord(1, "s1", "Open Chrome", "launch com.android.chrome", "next", verdict = "success"),
    StepRecord(2, "s2", "Tap the address/search bar", "tap e3", "same", verdict = "success"),
    StepRecord(3, "s2", "Type pizza and search", "type e3 'pizza'", "done", verdict = "uncertain"),
)

private val working = BubbleState(
    phase = BubblePhase.WORKING, goal = "open chrome and search for pizza",
    status = "Step 3: Type pizza and search", steps = steps,
)

private val finished = working.copy(
    phase = BubblePhase.DONE,
    lastResult = RunSummary("open chrome and search for pizza", "done", steps),
)

@Composable
private fun Themed(dark: Boolean, content: @Composable () -> Unit) =
    AgentTheme(darkTheme = dark, dynamicColor = false, content = content)

@Composable
private fun Overlay(mode: BubbleMode, run: BubbleState = BubbleState(), transcript: String = "") =
    BubbleOverlay(
        mode = mode, transcript = transcript, draft = transcript,
        message = "Didn't catch that. Tap the orb to try again.", messageOpensApp = false,
        level = 0.5f, run = run, approvalQuestion = "Send the email to test@example.com",
        bottomInsetPx = 120, backdropBlurred = false, actions = NoActions,
    )

@Preview(name = "Orb states", showBackground = true, backgroundColor = 0xFF101014)
@Composable
private fun PreviewOrbStates() = Themed(dark = true) {
    Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        LivingOrb(Modifier.size(76.dp), energy = 0.35f, moving = false)    // resting
        LivingOrb(Modifier.size(76.dp), energy = 0.95f)                    // listening, loud
        LivingOrb(Modifier.size(76.dp), energy = 0.65f)                    // working
        LivingOrb(Modifier.size(76.dp), warning = true)                    // approval
    }
}

@Preview(name = "Resting", widthDp = 76, heightDp = 76)
@Composable
private fun PreviewResting() = Themed(dark = true) { Overlay(BubbleMode.RESTING) }

@Preview(name = "Listening", widthDp = 360, heightDp = 640)
@Composable
private fun PreviewListening() = Themed(dark = true) {
    Overlay(BubbleMode.LISTENING, transcript = "open chrome and search for")
}

@Preview(name = "Confirm · light", widthDp = 360, heightDp = 640)
@Composable
private fun PreviewConfirm() = Themed(dark = false) {
    Overlay(BubbleMode.CONFIRM, transcript = "open chrome and search for pizza")
}

@Preview(name = "Confirm · large font", widthDp = 360, heightDp = 640, fontScale = 1.6f)
@Composable
private fun PreviewConfirmLarge() = Themed(dark = true) {
    Overlay(BubbleMode.CONFIRM, transcript = "open chrome and search for pizza")
}

@Preview(name = "Editing", widthDp = 360, heightDp = 640)
@Composable
private fun PreviewEditing() = Themed(dark = true) {
    Overlay(BubbleMode.EDITING, transcript = "open chrome and search for pizza")
}

@Preview(name = "Message", widthDp = 360, heightDp = 640, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun PreviewMessage() = Themed(dark = true) { Overlay(BubbleMode.MESSAGE) }

@Composable
private fun PillFrame(content: @Composable () -> Unit) =
    Box(Modifier.size(width = 380.dp, height = 72.dp).background(MaterialTheme.colorScheme.background)) { content() }

@Preview(name = "Pill · working · dark")
@Composable
private fun PreviewPillWorking() = Themed(dark = true) { PillFrame { Overlay(BubbleMode.WORKING, working) } }

@Preview(name = "Pill · working · light")
@Composable
private fun PreviewPillWorkingLight() = Themed(dark = false) { PillFrame { Overlay(BubbleMode.WORKING, working) } }

@Preview(name = "Pill · working · large font", fontScale = 1.6f)
@Composable
private fun PreviewPillLarge() = Themed(dark = true) { PillFrame { Overlay(BubbleMode.WORKING, working) } }

@Preview(name = "Pill · result")
@Composable
private fun PreviewPillResult() = Themed(dark = true) { PillFrame { Overlay(BubbleMode.RESULT, finished) } }

@Preview(name = "Pill · denied · light")
@Composable
private fun PreviewPillDenied() = Themed(dark = false) {
    PillFrame {
        Overlay(BubbleMode.RESULT, finished.copy(lastResult = RunSummary("send an email", "denied", steps)))
    }
}

@Preview(name = "Steps", widthDp = 360, heightDp = 640)
@Composable
private fun PreviewSteps() = Themed(dark = true) { Overlay(BubbleMode.STEPS, working) }

@Preview(name = "Approval · dark", widthDp = 360, heightDp = 640)
@Composable
private fun PreviewApproval() = Themed(dark = true) { Overlay(BubbleMode.APPROVAL, working) }

@Preview(name = "Approval · light", widthDp = 360, heightDp = 640)
@Composable
private fun PreviewApprovalLight() = Themed(dark = false) { Overlay(BubbleMode.APPROVAL, working) }

@Preview(name = "Approval · large font", widthDp = 360, heightDp = 640, fontScale = 1.6f)
@Composable
private fun PreviewApprovalLarge() = Themed(dark = true) { Overlay(BubbleMode.APPROVAL, working) }
