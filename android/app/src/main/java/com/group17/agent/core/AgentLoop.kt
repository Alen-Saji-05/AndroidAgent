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
}

class AgentLoop(
    private val planner: Planner,
    private val grounder: Grounder,
    private val verifier: Verifier,
    private val device: Device,
    private val listener: LoopListener,
    private val maxSteps: Int = 25,
) {
    companion object {
        const val FAST_ADVANCE_CONFIDENCE = 0.8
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

    private fun record(r: StepRecord) { steps += r; listener.onStep(r) }

    private fun end(plan: Plan?, why: String) = RunResult(plan, steps.toList(), why, timings.toMap())

    fun run(goal: String): RunResult {
        listener.onStatus("Planning…")
        val plan = try { timed("plan") { planner.decompose(goal) } }
                   catch (e: Exception) { listener.onStatus("Planning failed: ${e.message}"); return end(null, "error") }
        listener.onPlan(plan)
        val apps by lazy { device.launchableApps() }
        val launched = HashSet<String>()
        var lastAction = ""
        var screen: Screen? = null           // post-action screen, reused next step (D25)

        device.goHome()                      // start from the launcher, not from our own app
        device.sleep(SETTLE_FINAL_MS)

        for (step in 1..maxSteps) {
            if (cancelled) return end(plan, "cancelled")
            when (plan.status) {
                PlanStatus.DONE -> return end(plan, "done")
                PlanStatus.BLOCKED -> return end(plan, "blocked")
                else -> {}
            }
            val active = plan.active ?: return end(plan, "done")
            listener.onStatus("Step $step: ${active.description}")

            // --- confirmation gate (D15): nothing runs until the USER approves ---
            if (planner.needsConfirmation(plan)) {
                screen = null
                if (!listener.confirm(active)) {
                    record(StepRecord(step, active.id, active.description, null, "denied",
                        "user declined confirmation"))
                    return end(plan, "denied")
                }
                planner.confirm(plan)
            }

            // --- "open <app>": launcher intent, once per subgoal (D20, D22) ---
            val launch = Grounder.resolveLaunch(active.description, apps)
            if (launch != null && active.id !in launched) {
                launched += active.id
                screen = null
                device.perform(launch)
                device.waitForPackage(launch.packageName, 4000)
                device.sleep(500)
                planner.advance(plan, "app launched")
                lastAction = launch.describe()
                record(StepRecord(step, active.id, active.description, lastAction, "advance", "app launched"))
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

            val ground = try { timed("ground") { grounder.ground(active, before, lastAction) } }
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
            if (report.verdict == Verdict.SUCCESS && report.source == "llm"
                && report.confidence >= FAST_ADVANCE_CONFIDENCE) {
                planner.advance(plan, "verifier: ${report.reason}")     // D24 fast advance
                record(StepRecord(step, active.id, active.description, performed, "advance",
                    report.summary(), report.verdict.value))
                continue
            }
            val u = try { timed("reassess") { planner.reassess(plan, after, performed, report.summary()) } }
                    catch (e: Exception) { listener.onStatus("Planner error: ${e.message}"); return end(plan, "error") }
            val moved = report.verdict.moved ||
                (report.verdict == Verdict.UNCERTAIN && report.observation?.changed == true)
            if (u.kind == UpdateKind.RETRY && plan.active === active && moved) active.attempts = 0
            record(StepRecord(step, active.id, active.description, performed, u.kind.value,
                report.summary(), report.verdict.value))
        }
        return end(plan, "max_steps")
    }
}
