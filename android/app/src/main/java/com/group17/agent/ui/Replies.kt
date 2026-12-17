package com.group17.agent.ui

/*
 * What the agent says out loud (D33), in the manner of a voice assistant: it
 * says back what it is about to do ("Sure, searching for pizza in Chrome."),
 * asks in plain words before a sensitive step, and says how it went ("Here are
 * the pizza results.", "Sorry, I got stuck trying to …").
 *
 * The planner writes the opening and closing lines from the user's goal alone
 * (Plan.reply / doneReply); everything else is fixed wording here. Pure Kotlin,
 * so the wording is unit-tested on the JVM; Speaker turns it into speech.
 *
 * Replies are output only. Nothing here or in Speaker listens for an answer:
 * an approval is still a tap (D15, D23), and no line invites a spoken "yes".
 * Step descriptions can carry text from another app's screen (D16), so they are
 * spoken inside a fixed frame and cut short.
 */
object Replies {

    private const val STEP_MAX = 120

    /** The line to speak for the change [prev] -> [next], or null to stay quiet. */
    fun forChange(prev: BubbleState, next: BubbleState): String? {
        // The plan is made: say back what is about to happen.
        if (next.running && prev.reply == null && next.reply != null) {
            return next.reply.ifBlank { acknowledge(next.goal) }
        }
        if (next.phase == prev.phase) return null
        return when {
            // PC runs have no plan on the phone: acknowledge at once. On-phone
            // runs wait the second or two for the planner's own line.
            next.phase == BubblePhase.WORKING && prev.phase != BubblePhase.APPROVAL ->
                if (next.onPc) acknowledge(next.goal) else null
            next.phase == BubblePhase.APPROVAL -> approval(next.approvalQuestion, next.onPc)
            next.phase == BubblePhase.DONE -> next.lastResult?.let(::finished)
            else -> null
        }
    }

    /** Speech must stop when the mic opens, or the recogniser hears the agent. */
    fun hushFor(next: BubbleState) = next.phase == BubblePhase.LISTENING

    fun acknowledge(goal: String) = pick(goal, "Sure, on it.", "Okay, working on it.", "Got it, one moment.")

    fun approval(question: String?, onPc: Boolean): String {
        val step = clause(question)
        val ask = if (step.isEmpty()) "This next step needs your okay."
                  else "Before I $step, I need your okay."
        return ask + if (onPc) " Approve it on the PC." else " Tap Approve to go ahead, or Deny to stop."
    }

    fun finished(run: RunSummary): String = when (run.stopped) {
        "done" -> run.doneReply?.takeIf { it.isNotBlank() }
            ?: pick(run.goal, "Done.", "All done.", "Okay, that's done.")
        "denied" -> "Okay, I won't do that."
        "cancelled" -> "Okay, I've stopped."
        "blocked" -> clause(run.steps.lastOrNull()?.subgoal).let {
            if (it.isEmpty()) "Sorry, I got stuck and couldn't finish that."
            else "Sorry, I couldn't finish that. I got stuck trying to $it."
        }
        "max_steps" -> "Sorry, that was taking too long, so I've stopped."
        "unreadable" -> "Sorry, I can't read this screen, so I've stopped."
        else -> sorry(run.reason)
    }

    /** A run could not start (no keys, service off, already busy). */
    fun cantStart(error: String): String =
        if ("already running" in error) "I'm still working on the last one."
        else "Sorry, I can't do that yet. $error"

    /** An error, said like an apology. The raw detail of an unknown error is not read out. */
    fun sorry(reason: String?): String {
        val r = reason?.trim().orEmpty()
        return if (r.isEmpty() || r.startsWith("Something went wrong")) "Sorry, something went wrong."
               else "Sorry, ${lowerFirst(r)}"
    }

    /** A step description as a clause after "Before I" / "trying to": "Pay ₹200" -> "pay ₹200". */
    private fun clause(s: String?) = lowerFirst(s?.trim()?.trimEnd('.')?.take(STEP_MAX).orEmpty())

    /** Lower-case the first letter of a capitalised word; leave all-caps like "OTP" alone.
     *  Only how it reads: speech sounds the same either way. */
    private fun lowerFirst(s: String) =
        if (s.length > 1 && s[0].isUpperCase() && s[1].isLowerCase()) s[0].lowercaseChar() + s.substring(1) else s

    /** Vary the wording a little, the same way for the same goal. */
    private fun pick(seed: String, vararg lines: String) = lines[Math.floorMod(seed.hashCode(), lines.size)]
}
