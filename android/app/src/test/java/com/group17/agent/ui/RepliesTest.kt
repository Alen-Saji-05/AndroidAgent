package com.group17.agent.ui

import com.group17.agent.core.StepRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RepliesTest {

    private val resting = BubbleState()
    private val working = BubbleState(phase = BubblePhase.WORKING, goal = "search pizza in chrome")
    private val planned = working.copy(reply = "Sure, searching for pizza in Chrome.",
        doneReply = "Here are the pizza results.")

    private fun done(stopped: String, reason: String? = null, doneReply: String? = null,
                     steps: List<StepRecord> = emptyList()) = working.copy(
        phase = BubblePhase.DONE,
        lastResult = RunSummary(working.goal, stopped, steps, reason, doneReply),
    )

    @Test fun phoneRunWaitsForThePlannersLine() {
        assertNull(Replies.forChange(resting, working))
        assertEquals("Sure, searching for pizza in Chrome.", Replies.forChange(working, planned))
    }

    @Test fun blankPlannerLineFallsBackToAnAcknowledgement() {
        val line = Replies.forChange(working, working.copy(reply = ""))
        assertEquals(Replies.acknowledge(working.goal), line)
    }

    @Test fun pcRunAcknowledgesAtOnce() {
        val pc = working.copy(onPc = true)
        assertEquals(Replies.acknowledge(pc.goal), Replies.forChange(resting, pc))
    }

    @Test fun backToWorkingAfterApprovalIsQuiet() {
        val approval = planned.copy(phase = BubblePhase.APPROVAL, approvalQuestion = "Pay ₹200")
        assertNull(Replies.forChange(approval, planned))
    }

    @Test fun samePhaseIsQuiet() = assertNull(Replies.forChange(planned, planned.copy(status = "Step 2")))

    @Test fun approvalAsksInPlainWordsAndSaysWhereToAnswer() {
        val line = Replies.forChange(planned, planned.copy(phase = BubblePhase.APPROVAL, approvalQuestion = "Pay ₹200 for the order."))
        assertEquals("Before I pay ₹200 for the order, I need your okay. Tap Approve to go ahead, or Deny to stop.", line)
        assertEquals("Before I submit the OTP, I need your okay. Approve it on the PC.",
            Replies.approval("Submit the OTP", onPc = true))
        assertEquals("Before I OTP check, I need your okay. Approve it on the PC.",
            Replies.approval("OTP check", onPc = true))
        assertEquals("This next step needs your okay. Approve it on the PC.", Replies.approval(null, onPc = true))
    }

    @Test fun approvalStepIsCutShort() {
        assertTrue(Replies.approval("x".repeat(500), onPc = false).length < 200)
    }

    @Test fun successSaysThePlannersDoneLine() {
        assertEquals("Here are the pizza results.", Replies.forChange(planned, done("done", doneReply = "Here are the pizza results.")))
        assertTrue(Replies.forChange(planned, done("done"))!! in listOf("Done.", "All done.", "Okay, that's done."))
    }

    @Test fun failuresApologise() {
        assertEquals("Okay, I've stopped.", Replies.forChange(planned, done("cancelled")))
        assertEquals("Okay, I won't do that.", Replies.forChange(planned, done("denied")))
        assertEquals("Sorry, the model is busy right now. Try again in a minute.",
            Replies.forChange(planned, done("error", "The model is busy right now. Try again in a minute.")))
        assertEquals("Sorry, something went wrong.", Replies.forChange(planned, done("error", "Something went wrong: boom")))
        assertEquals("Sorry, something went wrong.", Replies.forChange(planned, done("error")))
        val stuck = done("blocked", steps = listOf(StepRecord(3, "s2", "Tap the search bar", null, "blocked")))
        assertEquals("Sorry, I couldn't finish that. I got stuck trying to tap the search bar.", Replies.forChange(planned, stuck))
    }

    @Test fun cantStart() {
        assertEquals("I'm still working on the last one.", Replies.cantStart("A task is already running."))
        assertEquals("Sorry, I can't do that yet. Add your Groq API key in Settings.",
            Replies.cantStart("Add your Groq API key in Settings."))
    }

    @Test fun listeningHushes() {
        assertTrue(Replies.hushFor(resting.copy(phase = BubblePhase.LISTENING)))
        assertNull(Replies.forChange(resting, resting.copy(phase = BubblePhase.LISTENING)))
    }
}
