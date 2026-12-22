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

class WalkthroughTest {
    private val planOne = """{"subgoals":[{"description":"Tap Search","success_hint":"results shown"}]}"""
    private val noModel = object : LlmClient {
        var calls = 0
        override fun chatJson(system: String, user: String): JSONObject { calls++; throw RuntimeException("no model") }
    }

    private fun loop(llm: LlmClient, dev: FakeDevice, store: WalkthroughStore?, confirm: Boolean = false) = AgentLoop(
        Planner(llm), Grounder(llm), LlmVerifier(llm), dev,
        object : LoopListener { override fun confirm(subgoal: Subgoal) = confirm },
        walkthroughs = store)

    private fun twoScreens() = FakeDevice(ArrayDeque(listOf(screenOf("Search", "Home"), screenOf("Results", "Home"))))

    private fun recordOnce(store: WalkthroughStore) {
        val llm = Scripted(
            "operates" to listOf(planOne),
            "Executor" to listOf("""{"action":"tap","element":"e0"}"""),
            "Verifier" to listOf("""{"verdict":"success","confidence":0.9,"reason":"results"}"""))
        assertEquals("done", loop(llm, twoScreens(), store).run("Search").stopped)
    }

    @Test fun keyIgnoresCaseAndPunctuation() {
        assertEquals("open chrome and search pizza", Walkthroughs.key("  Open Chrome, and search: PIZZA! "))
    }

    @Test fun aFinishedRunIsSavedAndReplayedWithoutAnyModelCall() {
        val store = MemoryWalkthroughStore()
        val llm = Scripted(
            "operates" to listOf(planOne),
            "Executor" to listOf("""{"action":"tap","element":"e0"}"""),
            "Verifier" to listOf("""{"verdict":"success","confidence":0.9,"reason":"results"}"""))
        val first = loop(llm, twoScreens(), store).run("Search")
        assertEquals("done", first.stopped)
        assertEquals(1, store.count())

        val dev = twoScreens()
        val second = loop(noModel, dev, store).run("search!")      // same command, other punctuation
        assertEquals("done", second.stopped)
        assertEquals(0, noModel.calls)
        assertEquals(listOf<Action>(Action.Tap(540, 160)), dev.actions)
        assertEquals("replayed from memory", second.steps.single().note)
    }

    @Test fun aChangedScreenHandsBackToTheNormalLoopAndCountsAFailure() {
        val store = MemoryWalkthroughStore()
        recordOnce(store)
        val dev = FakeDevice(ArrayDeque(listOf(screenOf("Totally", "Different", "Screen"))))
        val r = loop(noModel, dev, store).run("search")
        assertEquals("error", r.stopped)                 // the planner (no model here) took over
        assertTrue(dev.actions.isEmpty())                // and nothing was tapped blind
        assertEquals(1, store.load("search")!!.fails)
    }

    @Test fun twoFailuresRetireAWalkthrough() {
        val store = MemoryWalkthroughStore()
        recordOnce(store)
        store.save("search", store.load("search")!!.copy(fails = Walkthroughs.FAIL_LIMIT))
        val dev = twoScreens()
        loop(noModel, dev, store).run("search")
        assertTrue(dev.actions.isEmpty())                // not replayed any more
    }

    @Test fun replayNeverCrossesASensitiveStep() {
        val store = MemoryWalkthroughStore()
        val a = ReplayAct("tap", "button", "Search")
        store.save("search", Walkthrough("search", listOf(
            ReplayStep("Open the app", "", emptyList(), listOf(ReplayAct("launch", arg = "com.example.cab"))),
            ReplayStep("Send it", "", listOf("button:search", "button:home"), listOf(a), boundary = true)),
            "", listOf("button:results", "button:home")))
        val dev = twoScreens()
        val r = loop(noModel, dev, store).run("search")
        assertEquals("error", r.stopped)
        assertEquals(listOf<Action>(Action.Launch("com.example.cab")), dev.actions)   // up to, not across
        assertEquals(0, store.load("search")!!.fails)                                // expected stop, not a failure
    }

    @Test fun aRunThatStartsSensitiveIsNeverSaved() {
        val store = MemoryWalkthroughStore()
        val llm = Scripted(
            "operates" to listOf(
                """{"subgoals":[{"description":"Pay now","success_hint":"paid","requires_confirmation":true}]}"""),
            "Executor" to listOf("""{"action":"tap","element":"e0"}"""),
            "Verifier" to listOf("""{"verdict":"success","confidence":0.9,"reason":"paid"}"""))
        val r = loop(llm, twoScreens(), store, confirm = true).run("pay")
        assertEquals("done", r.stopped)
        assertEquals(0, store.count())
    }

    @Test fun textTheCommandDidNotContainIsNotReplayed() {
        val screen = screenOf("Message")
        val type = listOf<Action>(Action.Tap(540, 160), Action.TypeText("weather details", 540, 160), Action.Enter)
        val (acts, dynamic) = Walkthroughs.toActs(type, screen, "send the weather to isaac")!!
        assertTrue(dynamic)
        assertEquals("type", acts[1].kind)
        val typed = listOf<Action>(Action.TypeText("pizza", 540, 160))
        assertFalse(Walkthroughs.toActs(typed, screen, "search pizza")!!.second)
    }

    @Test fun jsonRoundTrip() {
        val w = Walkthrough("search", listOf(ReplayStep("Tap Search", "com.x", listOf("button:search"),
            listOf(ReplayAct("tap", "button", "Search"), ReplayAct("wait", arg = "500")), boundary = true)),
            "com.x", listOf("button:results"), "On it", "Done", 5L, 1)
        assertEquals(w, Walkthrough.fromJson(JSONObject(w.toJson().toString())))
    }

    @Test fun anAmbiguousLabelIsNotGuessed() {
        val s = screenOf("Mini", "Mini")
        assertNull(Walkthroughs.resolve(ReplayAct("tap", "button", "Mini"), s))
    }

    // ---- templates: one saved run serves every command of the same shape ----

    private fun waRun(goal: String) = Walkthrough(goal, listOf(
        ReplayStep("Open WhatsApp", "", emptyList(), listOf(ReplayAct("launch", arg = "com.whatsapp"))),
        ReplayStep("Search for Alan Isaac", "com.whatsapp", listOf("button:search", "button:chats"),
            listOf(ReplayAct("tap", "button", "Search"), ReplayAct("type", "text_field", "", "Alan Isaac"),
                ReplayAct("enter"))),
        ReplayStep("Type the message", "com.whatsapp", listOf("text_field:", "button:alan isaac"),
            listOf(ReplayAct("type", "text_field", "", "hi"))),
        ReplayStep("Send it", "com.whatsapp", listOf("button:send"), listOf(ReplayAct("tap", "button", "Send")),
            boundary = true)),
        "com.whatsapp", listOf("button:send"))

    @Test fun anotherMessageToAnotherPersonFitsTheSameTemplate() {
        val (w, anchors) = Walkthroughs.instantiate(waRun("send hi to Alan Isaac on WhatsApp"),
            "send Tomorrow to Abdul on WhatsApp")!!
        assertTrue(anchors >= 4)
        val typed = w.steps.flatMap { it.acts }.filter { it.kind == "type" }.map { it.text }
        assertEquals(listOf("Abdul", "Tomorrow"), typed)
        assertEquals("Search for Abdul", w.steps[1].subgoal)
        assertTrue(w.steps[3].boundary)                      // the send step is still a stop
    }

    @Test fun aDifferentShapeIsNotATemplate() {
        assertNull(Walkthroughs.instantiate(waRun("send hi to Alan Isaac on WhatsApp"), "open chrome"))
        assertNull(Walkthroughs.instantiate(waRun("send hi to Alan Isaac on WhatsApp"),
            "send hi to Alan Isaac on WhatsApp and also call him"))     // a word added: not the same
    }

    @Test fun aSlotNobodyTypedOrTappedIsRefused() {
        // "hi" -> "bye" and the saved run typed "hello", so the new text would never be typed
        val w = waRun("send hi to Alan Isaac on WhatsApp").let { r ->
            r.copy(steps = r.steps.map { st -> st.copy(acts = st.acts.map {
                if (it.text == "hi") it.copy(text = "hello") else it }) })
        }
        assertNull(Walkthroughs.instantiate(w, "send bye to Alan Isaac on WhatsApp"))
    }

    @Test fun findPrefersTheSameCommandThenTheClosestShape() {
        val store = MemoryWalkthroughStore()
        store.save("a", waRun("send hi to Alan Isaac on WhatsApp"))
        val f = Walkthroughs.find(store, "send ok to Bob on whatsapp")!!
        assertEquals("a", f.key)
        assertEquals("send ok to Bob on whatsapp", f.instance.goal)
        assertEquals(f.original, store.load("a"))                // the saved copy is not changed
    }
}

class MultiAppTest {
    @Test fun plannerReadsSaveAs() {
        val llm = Scripted("operates" to listOf("""{"subgoals":[{"description":"Open Weather","success_hint":"x"},
            {"description":"Read the forecast","success_hint":"x","save_as":"Forecast"},
            {"description":"Type {forecast} in the message box","success_hint":"x"}]}"""))
        val plan = Planner(llm).decompose("send the weather to Alan Shaji on WhatsApp")
        assertEquals("forecast", plan.subgoals[1].saveAs)
    }

    @Test fun scratchpadFillsTheValueFromEarlierScreens() {
        val llm = Scripted("copy one value" to listOf("""{"value":"Kochi 29°C, mostly clear"}"""))
        val plan = Plan("send the weather", mutableListOf(
            Subgoal("s0", "Read the forecast", saveAs = "forecast"),
            Subgoal("s1", "Type {forecast} in the message box")))
        val pad = Scratchpad(llm)
        pad.fill(plan.subgoals[1], plan, listOf("Kochi | 29°C | Mostly clear"))
        assertEquals("Type Kochi 29°C, mostly clear in the message box", plan.subgoals[1].description)
        assertEquals("Kochi 29°C, mostly clear", pad.get("forecast"))
    }

    @Test fun anUnknownOrMissingValueIsNeverTypedAsABrace() {
        val plan = Plan("g", mutableListOf(Subgoal("s0", "Type {price} here")))
        Scratchpad(null).fill(plan.subgoals[0], plan, listOf("text"))
        assertEquals("Type the price shown earlier here", plan.subgoals[0].description)
    }

    @Test fun switchingBackToAnAppLaunchesItDirectly() {
        val apps = listOf(AppEntry("Chrome", "com.android.chrome"), AppEntry("WhatsApp", "com.whatsapp"))
        assertEquals("com.android.chrome", Grounder.resolveLaunch("Switch to Chrome and search", apps)?.packageName)
        assertEquals("com.whatsapp", Grounder.resolveLaunch("Go back to WhatsApp", apps)?.packageName)
    }

    @Test fun aStaleTypedValueBecomesAStopInsteadOfBeingTyped() {
        val w = Walkthrough("send hi to Alan Shaji on WhatsApp", listOf(
            ReplayStep("Search Alan Shaji", "com.whatsapp", listOf("button:search"),
                listOf(ReplayAct("type", "text_field", "", "Alan Shaji"))),
            ReplayStep("Type the forecast", "com.whatsapp", listOf("text_field:"),
                listOf(ReplayAct("type", "text_field", "", "29C clear")))), "com.whatsapp", listOf("x"))
        val (inst, _) = Walkthroughs.instantiate(w, "send hi to Allen Issac on WhatsApp")!!
        assertEquals("Allen Issac", inst.steps[0].acts[0].text)
        assertFalse(inst.steps[0].boundary)
        assertTrue(inst.steps[1].boundary)                    // "29C clear" is not in the new command
    }

    @Test fun oneAppsPartReplaysInsideADifferentTask() {
        val store = MemoryWalkthroughStore()
        val g = Walkthroughs.segmentGoal("com.android.chrome", listOf("Tap Search"))
        store.save(Walkthroughs.segmentKey(g), Walkthrough(g, listOf(
            ReplayStep("Tap Search", "", listOf("button:search", "button:home"), listOf(ReplayAct("tap", "button", "Search")),
                afterSig = listOf("button:results", "button:home"))),
            "com.android.chrome", listOf("button:results", "button:home")))
        val llm = Scripted("operates" to listOf(
            """{"subgoals":[{"description":"Open Chrome","success_hint":"chrome"},{"description":"Tap Search","success_hint":"results"}]}"""))
        val dev = FakeDevice(ArrayDeque(listOf(screenOf("Search", "Home"), screenOf("Results", "Home"))))
        val r = AgentLoop(Planner(llm), Grounder(llm), LlmVerifier(llm), dev, object : LoopListener {},
            walkthroughs = store).run("open chrome and look something up")
        assertEquals("done", r.stopped)
        assertEquals(listOf(Action.Launch("com.android.chrome"), Action.Tap(540, 160)), dev.actions)
        assertNull(llm.calls["Executor"])                     // the Chrome part needed no model
    }

    @Test fun aFinishedRunSavesEachAppsPart() {
        val store = MemoryWalkthroughStore()
        val llm = Scripted(
            "operates" to listOf("""{"subgoals":[{"description":"Open Chrome","success_hint":"chrome"},
                {"description":"Tap Search","success_hint":"results"}]}"""),
            "Executor" to listOf("""{"action":"tap","element":"e0"}"""),
            "Verifier" to listOf("""{"verdict":"success","confidence":0.9,"reason":"results"}"""))
        val dev = FakeDevice(ArrayDeque(listOf(screenOf("Search", "Home"), screenOf("Results", "Home"))))
        val r = AgentLoop(Planner(llm), Grounder(llm), LlmVerifier(llm), dev, object : LoopListener {},
            walkthroughs = store).run("open chrome and look something up")
        assertEquals("done", r.stopped)
        val seg = store.load(Walkthroughs.segmentKey(Walkthroughs.segmentGoal("com.android.chrome", listOf("Tap Search"))))
        assertNotNull(seg)
        assertEquals("tap", seg!!.steps.single().acts.single().kind)
    }
}

class RateLimitTest {
    @Test fun waitsAsLongAsTheProviderAsks() {
        assertEquals(3200L, retryAfterMs(null, "Rate limit reached ... Please try again in 3.2s."))
        assertEquals(850L, retryAfterMs(null, "try again in 850ms"))
        assertEquals(7000L, retryAfterMs("7", ""))
        assertEquals(12000L, retryAfterMs(null, "\"retryDelay\": \"12s\""))
        assertEquals(0L, retryAfterMs(null, "nothing"))
    }
}
