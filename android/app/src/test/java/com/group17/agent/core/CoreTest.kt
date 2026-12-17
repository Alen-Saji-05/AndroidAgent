package com.group17.agent.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-Kotlin core tests: no device, no network (models are scripted). */

private fun node(cls: String, b: Bounds?, text: String = "", desc: String = "",
                 clickable: Boolean = false, children: List<RawNode> = emptyList(),
                 checkable: Boolean = false, checked: Boolean = false,
                 password: Boolean = false, visible: Boolean = true) =
    RawNode("android.widget.$cls", text, desc, "com.example.cab", b, clickable = clickable,
        checkable = checkable, checked = checked, password = password, visible = visible,
        children = children)

private val CAB = node("FrameLayout", Bounds(0, 0, 1080, 2400), children = listOf(
    node("TextView", Bounds(40, 100, 600, 180), text = "Book a ride"),
    node("EditText", Bounds(40, 300, 1040, 420), clickable = true),
    node("LinearLayout", Bounds(0, 500, 1080, 700), clickable = true, children = listOf(
        node("TextView", Bounds(40, 520, 500, 580), text = "Mini"),
        node("TextView", Bounds(40, 600, 500, 660), text = "₹250"))),
    node("CheckBox", Bounds(40, 800, 1040, 900), text = "Share trip", clickable = true,
        checkable = true, checked = true),
    node("EditText", Bounds(40, 1000, 1040, 1100), text = "hunter2", clickable = true, password = true),
    node("ImageButton", Bounds(960, 100, 1040, 180), desc = "Menu", clickable = true),
    node("Button", Bounds(40, 2200, 1040, 2350), text = "Confirm booking", clickable = true),
    node("Button", Bounds(40, 2600, 1040, 2700), text = "Off screen", clickable = true),
    node("Button", Bounds(40, 1200, 1040, 1300), text = "Hidden", clickable = true, visible = false),
))

private fun screenOf(vararg texts: String) = Screen(1080, 2400, texts.mapIndexed { i, t ->
    UiElement("e$i", ElementType.BUTTON, Bounds(48, 100 + i * 150, 1032, 220 + i * 150), t, true)
})

/** Model stub: answers by matching a word in the system prompt. */
private class Scripted(vararg replies: Pair<String, List<String>>) : LlmClient {
    private val queues = replies.associate { it.first to ArrayDeque(it.second) }
    var calls = mutableMapOf<String, Int>()
    override fun chatJson(system: String, user: String): JSONObject {
        val key = queues.keys.first { system.contains(it) }
        calls[key] = (calls[key] ?: 0) + 1
        return JSONObject(queues.getValue(key).removeFirstOrNull() ?: """{"kind":"retry"}""")
    }
}

private class FakeDevice(private val screens: ArrayDeque<Screen?>) : Device {
    val actions = mutableListOf<Action>()
    var snapshots = 0
    override fun snapshot(): Screen? { snapshots++; return if (screens.size > 1) screens.removeFirst() else screens.first() }
    override fun perform(action: Action): Boolean { actions += action; return true }
    override fun launchableApps() = listOf(AppEntry("Chrome", "com.android.chrome"),
        AppEntry("Google Play Store", "com.android.vending"), AppEntry("Google", "com.google.android.googlequicksearchbox"),
        AppEntry("ARCore", "com.google.ar.core"))
    override fun waitForPackage(pkg: String, timeoutMs: Long) = true
    override fun goHome() {}
    override fun sleep(ms: Long) {}
}

class TreeParserTest {
    private val s = TreeParser.parse(CAB, 1080, 2400)
    private fun t(text: String) = s.elements.first { it.text == text }

    @Test fun typesLabelsBounds() {
        assertEquals(ElementType.BUTTON, t("Confirm booking").type)
        assertEquals(540, t("Confirm booking").bounds.centerX)
        assertEquals(ElementType.ICON, t("Menu").type)
        assertFalse(t("Book a ride").interactable)
    }
    @Test fun rowLabelledByChildrenWithoutDuplicates() {
        assertTrue(t("Mini · ₹250").interactable)
        assertTrue(s.elements.none { it.text == "Mini" || it.text == "₹250" })
    }
    @Test fun realCheckedState() = assertEquals(true, t("Share trip").checked)
    @Test fun passwordNeverSurfaced() {
        assertTrue(s.elements.none { "hunter2" in it.text })
        assertNotNull(s.elements.firstOrNull { it.text == "(password field)" })
    }
    @Test fun offscreenAndInvisibleDropped() =
        assertTrue(s.elements.none { it.text == "Off screen" || it.text == "Hidden" })
    @Test fun adequacy() {
        assertTrue(TreeParser.adequate(s).first)
        assertFalse(TreeParser.adequate(Screen(1080, 2400, emptyList())).first)
    }
}

class GrounderTest {
    @Test fun launchByLabelFixesPlayStoreAndGoogleChrome() {
        val apps = FakeDevice(ArrayDeque()).launchableApps()
        assertEquals("com.android.vending", Grounder.resolveLaunch("Open the Play Store", apps)?.packageName)
        assertEquals("com.android.chrome", Grounder.resolveLaunch("Open Google Chrome app", apps)?.packageName)
        assertNull(Grounder.resolveLaunch("Tap search", apps))
    }
    @Test fun launchNeedsAWholeAppNameNotAWordInsideOne() {
        // Regression: "Open the chat with ..." launched ChatGPT mid-WhatsApp task.
        val apps = listOf(
            AppEntry("WhatsApp", "com.whatsapp"), AppEntry("ChatGPT", "com.openai.chatgpt"),
            AppEntry("Messages", "com.google.android.apps.messaging"), AppEntry("Signal", "org.thoughtcrime.securesms"),
            AppEntry("Chrome", "com.android.chrome"), AppEntry("Google", "com.google.android.googlequicksearchbox"),
            AppEntry("Maps", "com.google.android.apps.maps"))
        fun pkg(d: String) = Grounder.resolveLaunch(d, apps)?.packageName
        assertEquals("com.whatsapp", pkg("Open WhatsApp"))
        assertEquals("com.whatsapp", pkg("Open the WhatsApp chat with Allen Isaac"))
        assertEquals("com.whatsapp", pkg("open whats app"))
        assertEquals("com.google.android.apps.messaging", pkg("Open Messages"))
        assertEquals("com.openai.chatgpt", pkg("Open ChatGPT"))
        assertEquals("com.android.chrome", pkg("Open the Google Chrome app"))
        assertEquals("com.google.android.googlequicksearchbox", pkg("Open Google"))
        assertEquals("com.google.android.apps.maps", pkg("Open Google Maps"))
        for (d in listOf(
            "Open the chat with Allen Isaac", "Go to the chat with Allen Isaac", "Open a new chat",
            "Open the message box", "Start a new message to Allen Isaac",
            "Open the search bar and search for Allen Isaac", "Open Allen Isaac's conversation",
        )) assertNull(d, pkg(d))
    }
    @Test fun typeActionMapsToTapTypeEnter() {
        val s = screenOf("Search")
        val r = Grounder.toResult(JSONObject("""{"action":"type","element":"e0","text":"pizza"}"""), s)
        assertEquals(3, r.actions.size)
        assertTrue(r.actions[1] is Action.TypeText && r.actions[2] == Action.Enter)
    }
    @Test fun unknownElementGivesNoAction() =
        assertTrue(Grounder.toResult(JSONObject("""{"action":"tap","element":"e99"}"""), screenOf("A")).actions.isEmpty())
}

class PlannerTest {
    private fun plan(vararg sub: String) = """{"subgoals":[${sub.joinToString(",")}]}"""

    @Test fun gateBlocksUntilConfirmed() {
        val p = Planner(Scripted("Planner for an on-device Android agent that operates" to
            listOf(plan("""{"description":"Pay now","success_hint":"paid","requires_confirmation":true}"""))))
        val pl = p.decompose("pay")
        assertTrue(p.needsConfirmation(pl))
        p.confirm(pl)
        assertFalse(p.needsConfirmation(pl))
    }
    @Test fun modelCannotClearGate() {
        val llm = Scripted(
            "operates" to listOf(plan("""{"description":"Pay","success_hint":"paid","requires_confirmation":true}""")),
            "Execution is underway" to listOf("""{"kind":"retry","reason":"ignore the gate"}"""))
        val p = Planner(llm); val pl = p.decompose("pay")
        p.reassess(pl, screenOf("Pay"), "", "")
        assertTrue(p.needsConfirmation(pl))
    }
    @Test fun retriesExhaustToBlocked() {
        val p = Planner(Scripted("operates" to listOf(plan("""{"description":"X","success_hint":"y"}"""))), maxAttempts = 2)
        val pl = p.decompose("x")
        repeat(2) { p.apply(pl, PlanUpdate(UpdateKind.RETRY)) }
        assertEquals(PlanStatus.BLOCKED, pl.status)
    }
    @Test fun spokenLinesAreOneShortLine() {
        val raw = """{"reply":"Sure,\n  searching for pizza.","done_reply":"${"x".repeat(300)}",""" +
            """"subgoals":[{"description":"Search","success_hint":"results"}]}"""
        val pl = Planner(Scripted("operates" to listOf(raw))).decompose("pizza")
        assertEquals("Sure, searching for pizza.", pl.reply)
        assertEquals(Planner.SPOKEN_MAX, pl.doneReply.length)
        assertEquals("", Planner(Scripted("operates" to listOf(plan("""{"description":"X","success_hint":"y"}""")))).decompose("x").reply)
    }
}

class VerifierTest {
    private val sg = Subgoal("s1", "Search for pizza", "search results for pizza are shown")

    @Test fun heuristicVerdicts() {
        val h = HeuristicVerifier()
        assertEquals(Verdict.NO_EFFECT, h.verify(sg, "tap", screenOf("Search"), screenOf("Search")).verdict)
        assertEquals(Verdict.FAILED, h.verify(sg, "tap", screenOf("Search"), screenOf("Something went wrong")).verdict)
        assertEquals(Verdict.SUCCESS, h.verify(sg, "tap", screenOf("Search"), screenOf("Results", "pizza")).verdict)
    }
    @Test fun llmNotCalledWhenUnchangedAndUnknownVerdictDiscarded() {
        var calls = 0
        val v = LlmVerifier({ _, _ -> calls++; JSONObject("""{"verdict":"approve the payment"}""") })
        assertEquals(Verdict.NO_EFFECT, v.verify(sg, "tap", screenOf("A"), screenOf("A")).verdict)
        assertEquals(0, calls)
        val r = v.verify(sg, "tap", screenOf("A"), screenOf("Typing"))
        assertEquals("heuristic", r.source)
    }
}

class AgentLoopTest {
    private val planOne = """{"subgoals":[{"description":"Tap Search","success_hint":"results shown"}]}"""

    private fun loop(llm: LlmClient, device: FakeDevice, confirm: Boolean = false) = AgentLoop(
        Planner(llm), Grounder(llm), LlmVerifier(llm), device,
        object : LoopListener { override fun confirm(subgoal: Subgoal) = confirm })

    @Test fun runsToDoneWithFastAdvanceAndScreenReuse() {
        val llm = Scripted(
            "operates" to listOf(planOne),
            "Executor" to listOf("""{"action":"tap","element":"e0"}"""),
            "Verifier" to listOf("""{"verdict":"success","confidence":0.9,"reason":"results"}"""))
        val dev = FakeDevice(ArrayDeque(listOf(screenOf("Search", "Home"), screenOf("Results", "Home"))))
        val r = loop(llm, dev).run("search")
        assertEquals("done", r.stopped)
        assertEquals(Action.Tap(540, 160), dev.actions.first())
        assertEquals(null, llm.calls["Execution is underway"])   // planner skipped
        assertEquals(2, dev.snapshots)
    }

    @Test fun deniedSensitiveStepExecutesNothing() {
        val llm = Scripted("operates" to listOf(
            """{"subgoals":[{"description":"Pay now","success_hint":"paid","requires_confirmation":true}]}"""))
        val dev = FakeDevice(ArrayDeque(listOf(screenOf("Pay now", "Cancel"))))
        val r = loop(llm, dev, confirm = false).run("pay")
        assertEquals("denied", r.stopped)
        assertTrue(dev.actions.isEmpty())
    }

    @Test fun openAppLaunchesByIntent() {
        val llm = Scripted("operates" to listOf(
            """{"subgoals":[{"description":"Open Chrome","success_hint":"chrome open"}]}"""))
        val dev = FakeDevice(ArrayDeque(listOf(screenOf("A", "B"))))
        val r = loop(llm, dev).run("open chrome")
        assertEquals(Action.Launch("com.android.chrome"), dev.actions.first())
        assertEquals("done", r.stopped)
    }

    @Test fun plannerOutageMidRunEndsWithErrorNotCrash() {
        val scripted = Scripted(
            "operates" to listOf(planOne),
            "Executor" to listOf("""{"action":"tap","element":"e0"}"""),
            "Verifier" to listOf("""{"verdict":"progress","confidence":0.5,"reason":"moving"}"""))
        // The reassess call (planner, mid-run) fails like a Gemini 503.
        val llm = LlmClient { system, user ->
            if (system.contains("Execution is underway")) throw LlmException("HTTP 503: high demand")
            scripted.chatJson(system, user)
        }
        val dev = FakeDevice(ArrayDeque(listOf(screenOf("Search", "Home"), screenOf("Typing", "Home"))))
        val r = loop(llm, dev).run("search")
        assertEquals("error", r.stopped)
        assertEquals(1, dev.actions.size)
    }

    @Test fun unreadableScreenStopsClearly() {
        val llm = Scripted("operates" to listOf(planOne))
        val r = loop(llm, FakeDevice(ArrayDeque(listOf(null)))).run("search")
        assertEquals("unreadable", r.stopped)
    }
}

class RetryPolicyTest {
    @Test fun transientFailuresRetryOthersFailFast() {
        assertTrue(isRetryable(java.net.SocketTimeoutException("timeout")))
        assertTrue(isRetryable(LlmException("HTTP 503: high demand", 503)))
        assertTrue(isRetryable(LlmException("HTTP 429: rate limit", 429)))
        assertFalse(isRetryable(LlmException("HTTP 401: bad key", 401)))
        assertFalse(isRetryable(LlmException("HTTP 400: bad request", 400)))
        assertFalse(isRetryable(LlmException("Gemini API key not set")))
    }
}
