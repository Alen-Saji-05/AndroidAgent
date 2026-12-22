package com.group17.agent.core

/*
 * Data model shared by the on-device agent. Mirrors the Python schemas
 * (perception/schema.py, planner/schema.py, verifier/schema.py) so the two
 * implementations stay comparable. Pure Kotlin: no Android imports, so the whole
 * core is unit-testable on the JVM.
 */

data class Bounds(val x1: Int, val y1: Int, val x2: Int, val y2: Int) {
    val centerX get() = (x1 + x2) / 2
    val centerY get() = (y1 + y2) / 2
    val width get() = x2 - x1
    val height get() = y2 - y1
    fun contains(x: Int, y: Int) = x in x1 until x2 && y in y1 until y2
    fun inside(o: Bounds) = x1 >= o.x1 && y1 >= o.y1 && x2 <= o.x2 && y2 <= o.y2
}

enum class ElementType(val value: String) {
    BUTTON("button"), TEXT_FIELD("text_field"), TEXT("text"), IMAGE("image"),
    ICON("icon"), CHECKBOX("checkbox"), TOGGLE("toggle"), RADIO("radio"),
    LIST_ITEM("list_item"), TAB("tab"), DROPDOWN("dropdown"), SLIDER("slider"),
    UNKNOWN("unknown"),
}

data class UiElement(
    val id: String,
    val type: ElementType,
    val bounds: Bounds,
    val text: String,
    val interactable: Boolean,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
)

data class Screen(
    val width: Int,
    val height: Int,
    val elements: List<UiElement>,
    val packageName: String = "",
) {
    fun byId(id: String?) = elements.firstOrNull { it.id == id }
}

// ---------------------------------------------------------------- plan

enum class SubgoalStatus { PENDING, ACTIVE, SATISFIED, FAILED, SKIPPED }
enum class PlanStatus { IN_PROGRESS, AWAITING_CONFIRMATION, DONE, BLOCKED }
enum class UpdateKind(val value: String) {
    ADVANCE("advance"), RETRY("retry"), REVISE("revise"), DONE("done"),
    BLOCKED("blocked"), NEEDS_CONFIRMATION("needs_confirmation");

    companion object {
        fun parse(s: String?) = entries.firstOrNull { it.value == s?.trim()?.lowercase() } ?: RETRY
    }
}

data class Subgoal(
    val id: String,
    /** var: a {name} from the scratchpad is filled in with its real value before the step runs. */
    var description: String,
    val successHint: String = "",
    var requiresConfirmation: Boolean = false,
    var status: SubgoalStatus = SubgoalStatus.PENDING,
    var attempts: Int = 0,
    /** Scratchpad name for a value this step shows that a later step needs ("forecast"). */
    val saveAs: String = "",
) {
    /** Shown to the user on the approval step (a contact's name and number). Kept out of the
     *  constructor so it is never copied, printed or put in a prompt (D34). */
    var confirmDetail: String = ""
}

/** [reply] and [doneReply]: what the agent says out loud when the plan is made and
 *  when the task is done (D33). Written by the planner from the goal alone. */
class Plan(val goal: String, var subgoals: MutableList<Subgoal>,
           val reply: String = "", val doneReply: String = "") {
    var cursor = 0
    var status = PlanStatus.IN_PROGRESS
    val active: Subgoal? get() = subgoals.getOrNull(cursor)
}

data class PlanUpdate(val kind: UpdateKind, val reason: String = "",
                      val revised: List<Subgoal>? = null)

// ---------------------------------------------------------------- actions

sealed class Action {
    abstract fun describe(): String

    data class Tap(val x: Int, val y: Int) : Action() {
        override fun describe() = "tap ($x,$y)"
    }
    data class LongPress(val x: Int, val y: Int) : Action() {
        override fun describe() = "long-press ($x,$y)"
    }
    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val ms: Long = 400) : Action() {
        override fun describe() = "swipe ($x1,$y1)->($x2,$y2)"
    }
    /** Set text into the focused field (or the field at x,y). */
    data class TypeText(val text: String, val x: Int, val y: Int) : Action() {
        override fun describe() = "type '${text.take(40)}'"
    }
    object Enter : Action() { override fun describe() = "key ENTER" }
    object Back : Action() { override fun describe() = "key BACK" }
    data class Launch(val packageName: String) : Action() {
        override fun describe() = "launch app $packageName"
    }
    data class Wait(val ms: Long) : Action() {
        override fun describe() = "wait ${ms / 1000.0}s"
    }
}

data class GroundResult(val actions: List<Action> = emptyList(), val done: Boolean = false,
                        val reason: String = "")

// ---------------------------------------------------------------- verifier

enum class Verdict(val value: String) {
    SUCCESS("success"), PROGRESS("progress"), NO_EFFECT("no_effect"),
    FAILED("failed"), UNCERTAIN("uncertain");

    val moved get() = this == SUCCESS || this == PROGRESS

    companion object {
        fun parse(s: String?) = entries.firstOrNull { it.value == s?.trim()?.lowercase() }
    }
}

data class Observation(
    val changed: Boolean,
    val appeared: List<String> = emptyList(),
    val disappeared: List<String> = emptyList(),
    val hintHits: List<String> = emptyList(),
    val hintTotal: Int = 0,
    val errorText: List<String> = emptyList(),
) {
    val hintCoverage get() = if (hintTotal == 0) 0.0 else hintHits.size.toDouble() / hintTotal
}

data class VerifierReport(
    val verdict: Verdict,
    val reason: String = "",
    val confidence: Double = 0.5,
    val observation: Observation? = null,
    val source: String = "heuristic",
) {
    fun summary(): String {
        val parts = mutableListOf("${verdict.value} (${"%.1f".format(confidence)}, $source)")
        if (reason.isNotBlank()) parts += reason
        observation?.let { o ->
            if (o.hintTotal > 0) parts += "success_hint words visible ${o.hintHits.size}/${o.hintTotal}"
            if (o.errorText.isNotEmpty()) parts += "error text: " + o.errorText.take(2).joinToString("; ")
        }
        return parts.joinToString(" — ")
    }
}

// ---------------------------------------------------------------- run log

/** One loop iteration, for the on-screen log and replay. */
data class StepRecord(
    val step: Int,
    val subgoalId: String,
    val subgoal: String,
    val action: String?,
    val update: String,
    val note: String = "",
    val verdict: String = "",
)

/** An installed, launchable app: label as the user sees it, and its package. */
data class AppEntry(val label: String, val packageName: String)
