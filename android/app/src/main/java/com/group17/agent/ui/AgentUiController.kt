package com.group17.agent.ui

import com.group17.agent.core.RunResult
import com.group17.agent.core.StepRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What the bubble is doing; each phase has its own look (docs/android-redesign-prompt.md). */
enum class BubblePhase { RESTING, LISTENING, CONFIRM, WORKING, APPROVAL, DONE }

/** One finished run, for the home screen's recent-runs list (in memory only). */
data class RunSummary(
    val goal: String,
    val stopped: String,
    val steps: List<StepRecord>,
    /** Why it stopped, in user words, when it failed with an error. */
    val reason: String? = null,
    /** What to say if it succeeded, written by the planner (D33). */
    val doneReply: String? = null,
) {
    val succeeded get() = stopped == "done"
}

/**
 * Everything the UI shows, in one immutable snapshot. Text in [steps],
 * [status] and [approvalQuestion] can come from other apps' screens and is
 * untrusted (D16): render it as plain text only.
 */
data class BubbleState(
    val phase: BubblePhase = BubblePhase.RESTING,
    val goal: String = "",
    val transcript: String = "",
    val status: String = "",
    val steps: List<StepRecord> = emptyList(),
    val approvalQuestion: String? = null,
    /** The planner's spoken acknowledgement (D33): null until the plan is made,
     *  blank if the planner wrote none. */
    val reply: String? = null,
    val doneReply: String? = null,
    /** PC mode (dev harness): the run is on the PC, and so is its approval (D23). */
    val onPc: Boolean = false,
    val lastResult: RunSummary? = null,
    val history: List<RunSummary> = emptyList(),
) {
    val running get() = phase == BubblePhase.WORKING || phase == BubblePhase.APPROVAL
}

/**
 * Single source of truth for the agent UI: the bubble overlay and the home
 * screen both observe [state]. Callers are the existing run plumbing
 * (AgentRunner, AgentService); this only mirrors events, it decides nothing.
 * In particular it never answers an approval: AgentService's gate does, on a
 * user tap (D15).
 *
 * Safe to call from any thread.
 */
object AgentUiController {

    private const val HISTORY_LIMIT = 20

    private val _state = MutableStateFlow(BubbleState())
    val state: StateFlow<BubbleState> = _state.asStateFlow()

    // ------------------------------------------------------------ voice input

    fun listeningStarted() = _state.update {
        if (it.running) it else it.copy(phase = BubblePhase.LISTENING, transcript = "")
    }

    fun transcript(text: String) = _state.update { it.copy(transcript = text) }

    /** Recognised speech is shown for the user to check before anything runs (D23). */
    fun commandHeard(text: String) = _state.update {
        if (it.running) it else it.copy(phase = BubblePhase.CONFIRM, transcript = text)
    }

    fun inputCancelled() = _state.update {
        if (it.running) it else it.copy(phase = BubblePhase.RESTING, transcript = "")
    }

    // ------------------------------------------------------------------- runs

    fun runStarted(goal: String, onPc: Boolean = false) = _state.update {
        it.copy(
            phase = BubblePhase.WORKING, goal = goal, transcript = "",
            status = "", steps = emptyList(), approvalQuestion = null, onPc = onPc,
            reply = null, doneReply = null,
        )
    }

    /** The plan is made: what to say now and when done (D33). */
    fun planned(reply: String, doneReply: String) = _state.update {
        if (it.running) it.copy(reply = reply, doneReply = doneReply) else it
    }

    /**
     * PC mode: mirror a polled /status snapshot. A pending confirmation is shown
     * for information only; it is answered on the PC, never from the phone.
     */
    fun pcSnapshot(steps: List<StepRecord>, awaiting: String?) = _state.update {
        if (!it.onPc || !it.running) it
        else it.copy(
            steps = steps,
            phase = if (awaiting != null) BubblePhase.APPROVAL else BubblePhase.WORKING,
            approvalQuestion = awaiting,
        )
    }

    fun status(text: String) = _state.update { it.copy(status = text) }

    fun step(rec: StepRecord) = _state.update { it.copy(steps = it.steps + rec) }

    fun approvalRequested(question: String) = _state.update {
        it.copy(phase = BubblePhase.APPROVAL, approvalQuestion = question)
    }

    fun approvalCleared() = _state.update {
        if (it.phase == BubblePhase.APPROVAL) it.copy(phase = BubblePhase.WORKING, approvalQuestion = null)
        else it.copy(approvalQuestion = null)
    }

    fun runFinished(result: RunResult, reason: String? = null) =
        runFinished(result.stopped, result.steps, reason)

    fun runFinished(
        stopped: String, steps: List<StepRecord>, reason: String? = null, doneReply: String? = null,
    ) = _state.update {
        val summary = RunSummary(it.goal, stopped, steps, reason, doneReply ?: it.doneReply)
        it.copy(
            phase = BubblePhase.DONE, approvalQuestion = null, lastResult = summary, steps = steps,
            history = (listOf(summary) + it.history).take(HISTORY_LIMIT),
        )
    }

    /** Back to the resting orb (after the done state has been shown). */
    fun collapse() = _state.update {
        if (it.running) it else it.copy(phase = BubblePhase.RESTING, transcript = "")
    }
}
