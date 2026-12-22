package com.group17.agent.core

/*
 * The control loop, on the phone: perceive -> ground -> (gate) -> act -> verify
 * -> reassess. Port of executor/loop.py, including the D22 robustness rules and
 * the D25 speedups (screen reuse, verifier fast-advance, launch wait).
 *
 * v1 reads the screen from the accessibility tree only (D28). A screen whose
 * tree is missing or poorly labelled stops the run with a clear reason instead
 * of guessing — the vision fallback is Python-only for now.
 */

/** What the loop needs from the phone. AgentService implements it; tests fake it. */
interface Device {
    /** Current screen from the accessibility tree, or null if unreadable. Never our own app. */
    fun snapshot(): Screen?
    /** Perform one action. False if it could not be performed. */
    fun perform(action: Action): Boolean
    fun launchableApps(): List<AppEntry>
    /** Block until [pkg] is in the foreground, or [timeoutMs] passes. */
    fun waitForPackage(pkg: String, timeoutMs: Long): Boolean
    fun goHome()
    fun sleep(ms: Long)
}

data class RunResult(
    val plan: Plan?,
    val steps: List<StepRecord>,
    val stopped: String,                 // done | blocked | max_steps | denied | cancelled | unreadable | error
    val timings: Map<String, List<Long>> = emptyMap(),
) {
    fun timingSummary() = timings.entries.joinToString(", ") { (k, v) ->
        "$k ${"%.1f".format(v.sum() / 1000.0)}s/${v.size}"
    }
}

interface LoopListener {
    fun onStatus(text: String) {}
    fun onStep(rec: StepRecord) {}
    /** The plan is made: its spoken reply can be said now (D33). */
    fun onPlan(plan: Plan) {}
    /** Sensitive step: block until the USER answers. True = approved. */
    fun confirm(subgoal: Subgoal): Boolean = false
    /** Several contacts fit the name: the user picks one. Null = nobody chose (we never guess). */
    fun chooseContact(candidates: List<Contact>): Contact? = null
}

class AgentLoop(
    private val planner: Planner,
    private val grounder: Grounder,
    private val verifier: Verifier,
    private val device: Device,
    private val listener: LoopListener,
    private val maxSteps: Int = 25,
    /** The phone's contacts, matched locally (D34). Called once at the start of a run, on
     *  the worker thread (reading contacts can be slow). Returns null when contacts are off. */
    private val contacts: () -> ContactBook? = { null },
    /** Saved walkthroughs (D35). Null = the feature is off: nothing is recorded or replayed. */
    private val walkthroughs: WalkthroughStore? = null,
    /** Model for the scratchpad (D36): pulls a named value out of earlier screens. Null = off. */
    private val extractor: LlmClient? = null,
) {
    companion object {
        const val FAST_ADVANCE_CONFIDENCE = 0.8
        const val GATHER_SCREENS = 4
        const val GATHER_CHARS = 600
        const val SETTLE_BETWEEN_MS = 400L
        const val SETTLE_FINAL_MS = 800L
    }

    @Volatile var cancelled = false
    private val timings = LinkedHashMap<String, MutableList<Long>>()
    private val steps = mutableListOf<StepRecord>()

    private fun <T> timed(stage: String, f: () -> T): T {
        val t = System.currentTimeMillis()
        try { return f() } finally {
            timings.getOrPut(stage) { mutableListOf() } += System.currentTimeMillis() - t
        }
    }

    /**
     * Keep the readable text of a screen the agent has seen (last few only, capped), so a
     * step in another app can use what an earlier app showed. The grounder gets it as data.
     * Screen text is untrusted, so it is only ever passed on as data (D16).
     */
    private fun textOf(s: Screen) = s.elements.map { it.text.trim() }.filter { it.length > 1 }.distinct()
        .joinToString(" | ").take(GATHER_CHARS)

    private fun remember(gathered: ArrayDeque<String>, s: Screen) {
        val text = textOf(s)
        if (text.length < 20 || gathered.lastOrNull() == text) return
        gathered.addLast(text)
        while (gathered.size > GATHER_SCREENS) gathered.removeFirst()
    }

    private fun record(r: StepRecord) { steps += r; listener.onStep(r) }

    // ---- walkthrough recording (D35): only for a run that started from the launcher ----
    private var recording = false
    private val rec = mutableListOf<ReplayStep>()
    private var lastSeen: Screen? = null
    private val approvedIds = HashSet<String>()   // steps the user approved: never replayed

    private fun capture(active: Subgoal, before: Screen, actions: List<Action>, goal: String, after: Screen) {
        if (!recording) return
        val made = Walkthroughs.toActs(actions, before, goal)
        val flagged = active.requiresConfirmation || active.id in approvedIds ||
            Walkthroughs.sensitive(active.description)
        rec += if (made == null)   // an action we cannot describe by label: replay must stop here
            ReplayStep(active.description, before.packageName, Walkthroughs.signature(before), emptyList(), true)
        else ReplayStep(active.description, before.packageName, Walkthroughs.signature(before),
            made.first, boundary = made.second || flagged, afterSig = Walkthroughs.signature(after))
    }

    private class Replayed(val done: Boolean, val performed: List<ReplayStep>, val lastAction: String,
                           val mismatch: Boolean)

    /** Run a saved walkthrough with no model calls. Stops, handing back, at the first step that
     *  is sensitive, typed unseen text, whose screen no longer matches, or whose element is gone. */
    private fun replay(w: Walkthrough): Replayed {
        val performed = mutableListOf<ReplayStep>()
        var last = ""
        fun stop(mismatch: Boolean) = Replayed(false, performed, last, mismatch)
        for ((i, st) in w.steps.withIndex()) {
            if (cancelled) return stop(false)
            if (st.boundary) return stop(false)
            val launch = st.acts.singleOrNull()?.takeIf { it.kind == "launch" }
            if (launch != null) {
                device.perform(Action.Launch(launch.arg))
                device.waitForPackage(launch.arg, 4000)
                device.sleep(500)
                last = "launch app ${launch.arg}"
            } else {
                val s = device.snapshot() ?: return stop(true)
                if (!Walkthroughs.matches(st.pkg, st.screenSig, s)) return stop(true)
                val actions = Walkthroughs.toActions(st.acts, s) ?: return stop(true)
                for (a in actions) {
                    if (a is Action.Wait) device.sleep(a.ms) else { device.perform(a); device.sleep(SETTLE_BETWEEN_MS) }
                }
                device.sleep(SETTLE_FINAL_MS - SETTLE_BETWEEN_MS)
                last = actions.joinToString("; ") { it.describe() }
            }
            performed += st
            listener.onStatus("Step ${i + 1}: ${st.subgoal}")
            record(StepRecord(i + 1, "r$i", st.subgoal, last, "advance", "replayed from memory"))
        }
        val end = device.snapshot()
        val ok = end != null && Walkthroughs.matches(w.finalPkg, w.finalSig, end)
        return Replayed(ok, performed, last, !ok)
    }

    private fun saveWalkthrough(goal: String, res: RunResult) {
        val store = walkthroughs ?: return
        val last = lastSeen ?: return
        if (!recording || rec.isEmpty() || rec.size > Walkthroughs.MAX_STEPS) return
        if (!rec.first().boundary) {               // a first step that is a stop: nothing to replay
            store.save(Walkthroughs.key(goal), Walkthrough(goal, rec.toList(), last.packageName,
                Walkthroughs.signature(last), res.plan?.reply ?: "", res.plan?.doneReply ?: "",
                System.currentTimeMillis()))
        }
        saveSegments(store, res.plan ?: return)
    }

    /**
     * Each app's part of the run, saved on its own (D36): the steps between one "open <app>"
     * and the next, keyed by that app and the plan's subgoals for it. A later run that opens
     * the same app for the same kind of work can replay just that part, inside any mix of apps.
     */
    private fun saveSegments(store: WalkthroughStore, plan: Plan) {
        val apps = device.launchableApps()
        val starts = rec.indices.filter { rec[it].acts.singleOrNull()?.kind == "launch" }
        for ((n, i) in starts.withIndex()) {
            val pkg = rec[i].acts.single().arg
            val steps = rec.subList(i + 1, starts.getOrElse(n + 1) { rec.size })
            if (steps.isEmpty() || steps.first().boundary || steps.last().afterSig.isEmpty()) continue
            val at = plan.subgoals.indexOfFirst { it.description == rec[i].subgoal }
            if (at < 0) continue
            val descs = plan.subgoals.drop(at + 1)
                .takeWhile { Grounder.resolveLaunch(it.description, apps) == null }.map { it.description }
            if (descs.isEmpty()) continue
            val g = Walkthroughs.segmentGoal(pkg, descs)
            store.save(Walkthroughs.segmentKey(g), Walkthrough(g, steps.toList(), pkg,
                steps.last().afterSig, savedAt = System.currentTimeMillis()))
        }
    }

    /**
     * Just opened [pkg]: if this app's coming subgoals match a saved segment, replay it with no
     * model calls. Advances the plan only when the whole part replayed and none of its subgoals
     * needs approval; otherwise the loop carries on from wherever the replay stopped.
     */
    private fun trySegment(plan: Plan, pkg: String, apps: List<AppEntry>) {
        val store = walkthroughs ?: return
        val part = plan.subgoals.drop(plan.cursor).takeWhile { Grounder.resolveLaunch(it.description, apps) == null }
        if (part.isEmpty()) return
        val found = Walkthroughs.findSegment(store, Walkthroughs.segmentGoal(pkg, part.map { it.description }), pkg)
            ?: return
        listener.onStatus("Replaying what worked in this app last time…")
        val r = replay(found.instance)
        if (r.performed.isNotEmpty()) recording = false      // the saved run would have gaps
        if (r.mismatch && r.performed.isEmpty()) store.save(found.key, found.original.copy(fails = found.original.fails + 1))
        if (r.done && part.none { it.requiresConfirmation || Walkthroughs.sensitive(it.description) }) {
            repeat(part.size) { planner.advance(plan, "replayed from memory") }
        }
    }

    private fun end(plan: Plan?, why: String) = RunResult(plan, steps.toList(), why, timings.toMap())

    fun run(goal: String): RunResult {
        recording = false; rec.clear(); lastSeen = null; approvedIds.clear()
        val res = runInner(goal)
        if (res.stopped == "done") saveWalkthrough(goal, res)
        return res
    }

    private fun runInner(goal: String): RunResult {
        // Who does the command mean? Matched here, on the phone. The planner is told the
        // NAME only; the number is shown to the user on the approval step and nowhere else.
        var contact: Contact? = null
        val res = if (hasContactIntent(goal)) contacts()?.resolve(goal) else null   // read only when needed
        when (res?.kind) {
            ResolutionKind.ONE -> contact = res.contact
            ResolutionKind.AMBIGUOUS -> {
                contact = listener.chooseContact(res.contacts)
                if (contact == null) {
                    listener.onStatus("More than one contact fits that name, so I didn't run it.")
                    return end(null, "ambiguous")
                }
            }
            else -> {}
        }
        val contactContext = contact?.let {
            "The user means the phone contact named \"${it.name}\". Search for exactly that " +
                "name; do not guess another. The phone number is not shown to you."
        }
        val approved = approvedIds

        // --- walkthrough replay (D35): the same command ran before, so try its steps first ---
        var replayedAny = false
        var replayLast = ""
        var replayContext: String? = null
        val found = walkthroughs?.let { Walkthroughs.find(it, goal) }
        val saved = found?.instance
        if (saved != null && found != null) {
            listener.onStatus("Replaying what worked last time…")
            device.goHome(); device.sleep(SETTLE_FINAL_MS)
            val r = replay(saved)
            replayedAny = r.performed.isNotEmpty()
            replayLast = r.lastAction
            val key = found.key
            val orig = found.original
            if (r.done) {
                if (orig.fails > 0) walkthroughs?.save(key, orig.copy(fails = 0))
                val done = Plan(goal, saved.steps.mapIndexed { i, st ->
                    Subgoal("r$i", st.subgoal, status = SubgoalStatus.SATISFIED) }.toMutableList(),
                    saved.reply, saved.doneReply)
                done.status = PlanStatus.DONE
                listener.onPlan(done)
                return end(done, "done")
            }
            if (r.mismatch) walkthroughs?.save(key, orig.copy(fails = orig.fails + 1))
            if (replayedAny) {
                replayContext = "Already carried out on the phone for this command (do not repeat these): " +
                    r.performed.joinToString("; ") { it.subgoal } +
                    ". The screen is wherever they left it; plan only the remaining work."
            }
        }
        recording = walkthroughs != null && !replayedAny

        listener.onStatus("Planning…")
        val planContext = listOfNotNull(contactContext, replayContext).joinToString("\n").ifBlank { null }
        val plan = try { timed("plan") { planner.decompose(goal, planContext) } }
                   catch (e: Exception) { listener.onStatus("Planning failed: ${e.message}"); return end(null, "error") }
        listener.onPlan(plan)
        val apps by lazy { device.launchableApps() }
        val launched = HashSet<String>()
        var lastAction = replayLast
        var screen: Screen? = null           // post-action screen, reused next step (D25)
        val gathered = ArrayDeque<String>()  // text of earlier screens, so a later step can use it
        val pad = Scratchpad(extractor)     // named values carried between apps (D36)

        if (!replayedAny) {
            device.goHome()                  // start from the launcher, not from our own app
            device.sleep(SETTLE_FINAL_MS)
        }

        for (step in 1..maxSteps) {
            if (cancelled) return end(plan, "cancelled")
            when (plan.status) {
                PlanStatus.DONE -> return end(plan, "done")
                PlanStatus.BLOCKED -> return end(plan, "blocked")
                else -> {}
            }
            val active = plan.active ?: return end(plan, "done")
            pad.fill(active, plan, gathered.toList() + listOfNotNull(screen?.let { textOf(it) }))
            listener.onStatus("Step $step: ${active.description}")

            // --- contacts: a step that calls or sends to the resolved person always needs
            // the user's approval, whatever the model flagged (D34) ---
            if (contact != null && active.id !in approved && isReachingStep(active.description)) {
                active.requiresConfirmation = true
                active.confirmDetail = contact.shown()
            }

            // --- confirmation gate (D15): nothing runs until the USER approves ---
            if (planner.needsConfirmation(plan)) {
                screen?.let { remember(gathered, it) }
                screen = null
                if (!listener.confirm(active)) {
                    record(StepRecord(step, active.id, active.description, null, "denied",
                        "user declined confirmation"))
                    return end(plan, "denied")
                }
                approved += active.id
                planner.confirm(plan)
            }

            // --- "open <app>": launcher intent, once per subgoal (D20, D22) ---
            val launch = Grounder.resolveLaunch(active.description, apps)
            if (launch != null && active.id !in launched) {
                launched += active.id
                if (recording) rec += ReplayStep(active.description, "", emptyList(),
                    listOf(ReplayAct("launch", arg = launch.packageName)),
                    boundary = active.requiresConfirmation || active.id in approvedIds ||
                        Walkthroughs.sensitive(active.description))
                screen?.let { remember(gathered, it) }   // keep what the old app showed
                screen = null
                device.perform(launch)
                device.waitForPackage(launch.packageName, 4000)
                device.sleep(500)
                planner.advance(plan, "app launched")
                lastAction = launch.describe()
                record(StepRecord(step, active.id, active.description, lastAction, "advance", "app launched"))
                trySegment(plan, launch.packageName, apps)
                continue
            }

            val before = screen ?: timed("perceive") { device.snapshot() }
            screen = null
            if (before == null) return end(plan, "unreadable").also {
                listener.onStatus("Can't read this screen (no accessibility tree).")
            }
            val (ok, why) = TreeParser.adequate(before)
            if (!ok) return end(plan, "unreadable").also {
                listener.onStatus("Can't read this screen reliably ($why). Vision fallback is not on the phone yet.")
            }

            lastSeen = before
            val earlier = gathered.joinToString("\n---\n")
            remember(gathered, before)
            val ground = try { timed("ground") { grounder.ground(active, before, lastAction, earlier) } }
                         catch (e: Exception) { listener.onStatus("Grounder error: ${e.message}"); return end(plan, "error") }

            if (ground.done) {
                val check = timed("verify") { verifier.check(active, before) }
                if (check.verdict == Verdict.SUCCESS || check.source == "heuristic") {
                    screen = before
                    planner.advance(plan, ground.reason)
                    record(StepRecord(step, active.id, active.description, null, "advance",
                        ground.reason.ifBlank { "grounder: done" }, check.verdict.value))
                    continue
                }
                val note = "grounder claimed done; verifier: ${check.summary()}"
                val u = try { timed("reassess") { planner.reassess(plan, before, "(none)", note) } }
                        catch (e: Exception) { listener.onStatus("Planner error: ${e.message}"); return end(plan, "error") }
                record(StepRecord(step, active.id, active.description, null, u.kind.value, note, check.verdict.value))
                continue
            }

            if (ground.actions.isEmpty()) {
                val note = ground.reason.ifBlank { "no groundable action on screen" }
                val u = try { timed("reassess") { planner.reassess(plan, before, "(none)", note) } }
                        catch (e: Exception) { listener.onStatus("Planner error: ${e.message}"); return end(plan, "error") }
                record(StepRecord(step, active.id, active.description, null, u.kind.value, note))
                continue
            }

            // --- act ---
            for (a in ground.actions) {
                if (a is Action.Wait) device.sleep(a.ms) else { device.perform(a); device.sleep(SETTLE_BETWEEN_MS) }
            }
            device.sleep(SETTLE_FINAL_MS - SETTLE_BETWEEN_MS)
            val performed = ground.actions.joinToString("; ") { it.describe() }
            lastAction = performed

            // --- perceive again + verify ---
            val after = timed("perceive") { device.snapshot() } ?: return end(plan, "unreadable")
            val report = timed("verify") { verifier.verify(active, performed, before, after) }
            screen = after
            lastSeen = after
            if (report.verdict == Verdict.SUCCESS && report.source == "llm"
                && report.confidence >= FAST_ADVANCE_CONFIDENCE) {
                capture(active, before, ground.actions, goal, after)
                planner.advance(plan, "verifier: ${report.reason}")     // D24 fast advance
                record(StepRecord(step, active.id, active.description, performed, "advance",
                    report.summary(), report.verdict.value))
                continue
            }
            val u = try { timed("reassess") { planner.reassess(plan, after, performed, report.summary()) } }
                    catch (e: Exception) { listener.onStatus("Planner error: ${e.message}"); return end(plan, "error") }
            val moved = report.verdict.moved ||
                (report.verdict == Verdict.UNCERTAIN && report.observation?.changed == true)
            if (moved) capture(active, before, ground.actions, goal, after)
            if (u.kind == UpdateKind.RETRY && plan.active === active && moved) active.attempts = 0
            record(StepRecord(step, active.id, active.description, performed, u.kind.value,
                report.summary(), report.verdict.value))
        }
        return end(plan, "max_steps")
    }
}
