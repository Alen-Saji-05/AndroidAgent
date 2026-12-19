package com.group17.agent.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Contacts (D34): matching, ambiguity, aliases, and the loop's approval guarantee. */

private val BOOK = ContactBook(
    listOf(
        Contact("Rahul Kumar", listOf("+919876543210")),
        Contact("Rahul Menon", listOf("+919811122233")),
        Contact("Mother", listOf("+919800000001", "+919800000002")),
        Contact("Anita Sharma", listOf("+911234567890")),
        Contact("José Álvarez", listOf("+34600111222")),
    ),
    aliases = mapOf("mom" to "Mother"),
)

class ContactMatchingTest {
    @Test fun intentGate() {
        assertTrue(hasContactIntent("call Anita"))
        assertTrue(hasContactIntent("text Rahul I'm late"))
        assertFalse(hasContactIntent("open chrome and search pizza"))
        assertEquals(ResolutionKind.NONE, BOOK.resolve("search for anita sharma on chrome").kind)
    }

    @Test fun fullNameIsExact() {
        val r = BOOK.resolve("call Rahul Kumar")
        assertEquals(ResolutionKind.ONE, r.kind)
        assertEquals("Rahul Kumar", r.contact?.name)
    }

    @Test fun sharedFirstNameIsAmbiguous() {
        val r = BOOK.resolve("message Rahul hello")
        assertEquals(ResolutionKind.AMBIGUOUS, r.kind)
        assertEquals(setOf("Rahul Kumar", "Rahul Menon"), r.contacts.map { it.name }.toSet())
    }

    @Test fun uniqueFirstNameIsFine() =
        assertEquals("Anita Sharma", BOOK.resolve("call Anita").contact?.name)

    @Test fun aliasesAreOnlyTheUsers() {
        assertEquals("Mother", BOOK.resolve("call mom").contact?.name)
        assertEquals("Mother", BOOK.resolve("call my mother").contact?.name)
        assertEquals(ResolutionKind.NONE, ContactBook(BOOK.contacts).resolve("call mom").kind)
    }

    @Test fun misheardNameAndAccents() {
        assertEquals("Anita Sharma", BOOK.resolve("call Anitha").contact?.name)
        assertEquals("José Álvarez", BOOK.resolve("call Jose").contact?.name)
    }

    @Test fun unknownNameMatchesNothing() =
        assertEquals(ResolutionKind.NONE, BOOK.resolve("call Zachary").kind)

    @Test fun duplicateRowsMerge() {
        val b = ContactBook(listOf(Contact("Anita", listOf("1")), Contact("anita", listOf("2")),
            Contact("Anita", listOf("1"))))
        assertEquals(1, b.size)
        assertEquals(listOf("1", "2"), b.contacts.first().numbers)
    }

    @Test fun shownIsNameAndNumbers() =
        assertEquals("Mother · +919800000001 / +919800000002", BOOK.resolve("call mother").contact?.shown())

    @Test fun reachingSteps() {
        assertTrue(isReachingStep("Tap the Call button"))
        assertTrue(isReachingStep("Send the message"))
        assertFalse(isReachingStep("Open the Phone app"))
        assertFalse(isReachingStep("Type the text"))
    }
}

private class CallDevice : Device {
    val actions = mutableListOf<Action>()
    private val screen = Screen(1080, 2400, listOf(
        UiElement("e0", ElementType.BUTTON, Bounds(48, 100, 1032, 220), "Call", true)))
    override fun snapshot(): Screen? = screen
    override fun perform(action: Action): Boolean { actions += action; return true }
    override fun launchableApps() = emptyList<AppEntry>()
    override fun waitForPackage(pkg: String, timeoutMs: Long) = true
    override fun goHome() {}
    override fun sleep(ms: Long) {}
}

class ContactLoopTest {
    /** A planner that plans one un-flagged step (the model did NOT mark it sensitive),
     *  and records every prompt it was sent. */
    private class Recorder : LlmClient {
        val prompts = mutableListOf<String>()
        override fun chatJson(system: String, user: String): JSONObject {
            prompts += user
            return if (system.contains("operates"))
                JSONObject("""{"subgoals":[{"id":"s0","description":"Tap the Call button","success_hint":"ringing"}]}""")
            else JSONObject("""{"action":"tap","element":"e0"}""")
        }
    }

    private class Listener(var approve: Boolean = false, var pick: Contact? = null) : LoopListener {
        val asked = mutableListOf<Pair<String, String>>()
        var offered: List<Contact> = emptyList()
        override fun confirm(subgoal: Subgoal): Boolean {
            asked += subgoal.description to subgoal.confirmDetail
            return approve
        }
        override fun chooseContact(candidates: List<Contact>): Contact? { offered = candidates; return pick }
    }

    private fun loop(llm: LlmClient, l: LoopListener, dev: Device = CallDevice(), book: ContactBook? = BOOK) =
        AgentLoop(Planner(llm), Grounder(llm), HeuristicVerifier(), dev, l, contacts = { book })

    @Test fun plannerGetsTheNameNeverTheNumber() {
        val llm = Recorder()
        loop(llm, Listener()).run("call Anita")
        assertTrue(llm.prompts.first().contains("Anita Sharma"))
        assertTrue(llm.prompts.none { "1234567890" in it })
    }

    @Test fun callStepIsGatedEvenIfTheModelDidNotFlagIt() {
        val dev = CallDevice()
        val l = Listener(approve = false)
        val r = loop(Recorder(), l, dev).run("call Anita")
        assertEquals("denied", r.stopped)
        assertEquals(listOf("Tap the Call button" to "Anita Sharma · +911234567890"), l.asked)
        assertTrue(dev.actions.isEmpty())
    }

    @Test fun approvedCallIsAskedOnce() {
        val l = Listener(approve = true)
        loop(Recorder(), l).run("call Anita")
        assertEquals(1, l.asked.size)
    }

    @Test fun ambiguousStopsUnlessTheUserChooses() {
        val llm = Recorder()
        val none = Listener(approve = true, pick = null)
        val r = loop(llm, none).run("message Rahul hi")
        assertEquals("ambiguous", r.stopped)
        assertNull(r.plan)
        assertTrue(llm.prompts.isEmpty())                       // nothing was sent to a model
        assertEquals(2, none.offered.size)

        val llm2 = Recorder()
        loop(llm2, Listener(approve = true, pick = BOOK.contacts.first { it.name == "Rahul Menon" })).run("message Rahul hi")
        assertTrue(llm2.prompts.first().contains("Rahul Menon"))
    }

    @Test fun contactsOffMeansNoChange() {
        val l = Listener(approve = true)
        val r = loop(Recorder(), l, book = null).run("call Anita")
        // Not gated and not denied: the run gets past the approval point untouched. (The
        // sparse fake screen then stops it as unreadable, which is beside the point here.)
        assertTrue(l.asked.isEmpty())
        assertTrue(r.stopped != "denied" && r.stopped != "ambiguous")
    }
}
