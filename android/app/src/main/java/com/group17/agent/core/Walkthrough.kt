package com.group17.agent.core

import org.json.JSONArray
import org.json.JSONObject

/*
 * Walkthrough replay (D35): a task that finished once is remembered as the steps that
 * worked, and run again for the same command with NO model calls, checking each screen
 * against what was seen before. Anything that does not match, or that is sensitive, or
 * that typed text the command did not contain, hands control back to the normal loop.
 *
 * Pure Kotlin like the rest of the core; the file storage lives in the app module.
 */

/** One concrete action, written down by what it touched (type + label), never by coordinates. */
data class ReplayAct(
    val kind: String,              // tap | type | enter | back | scroll_up | scroll_down | wait | launch
    val elType: String = "",
    val elText: String = "",
    val text: String = "",
    val arg: String = "",          // launch: package; wait: milliseconds
)

/** One loop step: the screen it started on (as a set of element signatures) and what it did. */
data class ReplayStep(
    val subgoal: String,
    val pkg: String,
    val screenSig: List<String>,
    val acts: List<ReplayAct>,
    /** Replay must stop BEFORE this step: it is sensitive, or its text came from the screen. */
    val boundary: Boolean = false,
    /** The screen this step led to; the end check of a per-app segment. */
    val afterSig: List<String> = emptyList(),
)

data class Walkthrough(
    val goal: String,
    val steps: List<ReplayStep>,
    val finalPkg: String,
    val finalSig: List<String>,
    val reply: String = "",
    val doneReply: String = "",
    val savedAt: Long = 0L,
    val fails: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("goal", goal).put("finalPkg", finalPkg).put("finalSig", JSONArray(finalSig))
        .put("reply", reply).put("doneReply", doneReply).put("savedAt", savedAt).put("fails", fails)
        .put("steps", JSONArray(steps.map { s ->
            JSONObject().put("subgoal", s.subgoal).put("pkg", s.pkg)
                .put("sig", JSONArray(s.screenSig)).put("boundary", s.boundary)
                .put("after", JSONArray(s.afterSig))
                .put("acts", JSONArray(s.acts.map { a ->
                    JSONObject().put("kind", a.kind).put("elType", a.elType)
                        .put("elText", a.elText).put("text", a.text).put("arg", a.arg)
                }))
        }))

    companion object {
        fun fromJson(o: JSONObject): Walkthrough {
            fun strs(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }
            val steps = o.getJSONArray("steps").let { arr ->
                (0 until arr.length()).map { i ->
                    val s = arr.getJSONObject(i)
                    val acts = s.getJSONArray("acts").let { aa ->
                        (0 until aa.length()).map { j ->
                            val a = aa.getJSONObject(j)
                            ReplayAct(a.getString("kind"), a.optString("elType"), a.optString("elText"),
                                a.optString("text"), a.optString("arg"))
                        }
                    }
                    ReplayStep(s.getString("subgoal"), s.optString("pkg"), strs(s.optJSONArray("sig")),
                        acts, s.optBoolean("boundary"), strs(s.optJSONArray("after")))
                }
            }
            return Walkthrough(o.getString("goal"), steps, o.optString("finalPkg"),
                strs(o.optJSONArray("finalSig")), o.optString("reply"), o.optString("doneReply"),
                o.optLong("savedAt"), o.optInt("fails"))
        }
    }
}

/** Where walkthroughs are kept. The app backs this with a private file; tests use memory. */
interface WalkthroughStore {
    fun load(key: String): Walkthrough?
    fun save(key: String, w: Walkthrough)
    fun delete(key: String)
    fun clear()
    fun count(): Int
    /** Every saved walkthrough with its key, oldest first. */
    fun all(): List<Pair<String, Walkthrough>>
}

class MemoryWalkthroughStore : WalkthroughStore {
    val map = LinkedHashMap<String, Walkthrough>()
    override fun load(key: String) = map[key]
    override fun save(key: String, w: Walkthrough) { map[key] = w }
    override fun delete(key: String) { map.remove(key) }
    override fun clear() = map.clear()
    override fun count() = map.size
    override fun all() = map.entries.map { it.key to it.value }
}

object Walkthroughs {
    const val MIN_SIMILARITY = 0.6
    const val MAX_SIG = 40
    const val MAX_STEPS = 20
    const val FAIL_LIMIT = 2

    private val WORD = Regex("[\\p{L}\\p{N}]+")

    /** The words of a command, as typed (case kept). */
    fun words(goal: String) = WORD.findAll(goal).map { it.value }.toList()

    /** Same command, same key: lower-case words only. */
    fun key(goal: String) = words(goal).joinToString(" ") { it.lowercase() }

    // ---- templates (D35): one saved run serves every command with the same shape ----

    /** A saved walkthrough made fit for a new command, with how many words the two share. */
    class Found(val key: String, val original: Walkthrough, val instance: Walkthrough, val anchors: Int)

    /** Words that differ between the saved command and the new one: "hi" -> "tomorrow". */
    private class Slot(val saved: String, val now: String)

    /**
     * Line two commands up word by word. What they share are anchors ("send", "to", "on
     * whatsapp"); what differs, each side non-empty, are slots. Null when they are not the same
     * shape: too few anchors, too many slots, or a word added or dropped.
     */
    private fun align(a: List<String>, b: List<String>): Pair<List<Slot>, Int>? {
        val x = a.map { it.lowercase() }; val y = b.map { it.lowercase() }
        val n = x.size; val m = y.size
        if (n == 0 || m == 0 || n > 40 || m > 40) return null
        val t = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0)
            t[i][j] = if (x[i] == y[j]) t[i + 1][j + 1] + 1 else maxOf(t[i + 1][j], t[i][j + 1])
        val anchors = t[0][0]
        if (anchors < 2 || anchors * 2 < minOf(n, m)) return null
        val slots = mutableListOf<Slot>()
        var i = 0; var j = 0
        while (i < n || j < m) {
            if (i < n && j < m && x[i] == y[j]) { i++; j++; continue }
            val si = i; val sj = j
            while ((i < n || j < m) && !(i < n && j < m && x[i] == y[j])) {
                // step along whichever side keeps the LCS length
                if (i < n && (j >= m || t[i + 1][j] >= t[i][j + 1])) i++ else j++
            }
            val sv = a.subList(si, i).joinToString(" "); val nv = b.subList(sj, j).joinToString(" ")
            if (sv.isBlank() || nv.isBlank()) return null
            slots += Slot(sv, nv)
            if (slots.size > 3) return null
        }
        return if (slots.isEmpty()) null else slots to anchors
    }

    private fun swap(text: String, slots: List<Slot>) =
        slots.fold(text) { acc, s -> acc.replace(Regex(Regex.escape(s.saved), RegexOption.IGNORE_CASE), s.now) }

    private fun swapNorm(text: String, slots: List<Slot>) =
        slots.fold(text) { acc, s -> acc.replace(norm(s.saved), norm(s.now)) }

    /**
     * Fit a saved walkthrough to [goal], or null. Every slot must matter to the saved steps (it
     * was typed or tapped), and afterwards every typed text must be words of the NEW command, so
     * a stale message can never be typed. Replay still stops before anything sensitive.
     */
    fun instantiate(w: Walkthrough, goal: String): Pair<Walkthrough, Int>? {
        val (slots, anchors) = align(words(w.goal), words(goal)) ?: return null
        val acts = w.steps.flatMap { it.acts }
        for (s in slots) {
            val sv = s.saved.lowercase()
            val used = acts.any { (it.kind == "type" && it.text.lowercase().contains(sv)) ||
                (it.elText.isNotEmpty() && it.elText.lowercase().contains(sv)) }
            if (!used) return null
        }
        val steps = w.steps.map { st ->
            st.copy(subgoal = swap(st.subgoal, slots), screenSig = st.screenSig.map { swapNorm(it, slots) },
                acts = st.acts.map { a -> a.copy(text = swap(a.text, slots), elText = swap(a.elText, slots)) })
        }
        // A step that would type words the NEW command does not contain becomes a stop: replay
        // halts before it and the normal loop reads the live screen. A stale value is never typed.
        val goalKey = key(goal)
        val safe = steps.map { st ->
            if (st.acts.any { it.kind == "type" && key(it.text).let { t -> t.isBlank() || t !in goalKey } })
                st.copy(boundary = true) else st
        }
        return w.copy(goal = goal, steps = safe, finalSig = w.finalSig.map { swapNorm(it, slots) },
            reply = swap(w.reply, slots), doneReply = swap(w.doneReply, slots)) to anchors
    }

    // ---- per-app segments (D36) ----
    private const val SEG = "seg:"

    /** What one app's part of a plan is for: the app and its subgoals, in order. */
    fun segmentGoal(pkg: String, subgoals: List<String>) = "in $pkg: " + subgoals.joinToString("; ")

    fun segmentKey(segGoal: String) = SEG + key(segGoal)

    /** A saved part for this app whose subgoals are the same, or the same shape, as these. */
    fun findSegment(store: WalkthroughStore, segGoal: String, pkg: String): Found? {
        val k = segmentKey(segGoal)
        store.load(k)?.let { if (it.fails < FAIL_LIMIT) return Found(k, it, it, Int.MAX_VALUE) }
        return store.all().filter { it.first.startsWith(SEG) && it.first != k && it.second.finalPkg == pkg &&
                it.second.fails < FAIL_LIMIT }
            .mapNotNull { (sk, w) -> instantiate(w, segGoal)?.let { (inst, a) -> Found(sk, w, inst, a) } }
            .maxByOrNull { it.anchors }
    }

    /** The saved walkthrough to use for [goal]: the same command, else the closest same-shape one. */
    fun find(store: WalkthroughStore, goal: String): Found? {
        val k = key(goal)
        store.load(k)?.let { if (it.fails < FAIL_LIMIT) return Found(k, it, it, Int.MAX_VALUE) }
        return store.all().filter { it.first != k && !it.first.startsWith(SEG) && it.second.fails < FAIL_LIMIT }
            .mapNotNull { (sk, w) ->
            instantiate(w, goal)?.let { (inst, anchors) -> Found(sk, w, inst, anchors) }
        }.maxByOrNull { it.anchors }
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("\\d+"), "#").trim().take(24)

    /** The interactable elements of a screen as comparable signatures. */
    fun signature(s: Screen): List<String> = s.elements.filter { it.interactable }
        .map { "${it.type.value}:${norm(it.text)}" }.distinct().take(MAX_SIG)

    fun similarity(a: List<String>, b: List<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val sa = a.toSet(); val sb = b.toSet()
        return sa.intersect(sb).size.toDouble() / sa.union(sb).size
    }

    fun matches(pkg: String, sig: List<String>, s: Screen) =
        (pkg.isBlank() || s.packageName.isBlank() || pkg == s.packageName) &&
            similarity(sig, signature(s)) >= MIN_SIMILARITY

    /** Words that mean the step does something that cannot be undone. A second net under the
     *  planner's flag and the loop's gate: a replay never crosses one. */
    private val SENSITIVE = Regex(
        "\\b(send|pay|payment|buy|purchase|order|checkout|check out|book|confirm|delete|remove|" +
            "post|submit|transfer|call|dial|otp|password|pin|share|forward|install|uninstall)\\b",
        RegexOption.IGNORE_CASE)

    fun sensitive(description: String) = SENSITIVE.containsMatchIn(description)

    /** The element an action touched, found by where it landed on the screen the step started on. */
    private fun elementAt(s: Screen, x: Int, y: Int): UiElement? =
        s.elements.filter { it.bounds.contains(x, y) }.minByOrNull { it.bounds.width * it.bounds.height }

    /**
     * Turn what the grounder chose into replayable acts, or null when it cannot be replayed
     * safely (an action we cannot describe by label). [dynamic] is set when text was typed that
     * the command itself did not contain, e.g. a value read off an earlier screen.
     */
    fun toActs(actions: List<Action>, before: Screen, goal: String): Pair<List<ReplayAct>, Boolean>? {
        val goalKey = key(goal)
        var dynamic = false
        val out = mutableListOf<ReplayAct>()
        for (a in actions) when (a) {
            is Action.Tap -> {
                val e = elementAt(before, a.x, a.y) ?: return null
                out += ReplayAct("tap", e.type.value, e.text)
            }
            is Action.TypeText -> {
                val e = elementAt(before, a.x, a.y) ?: return null
                if (key(a.text).let { it.isBlank() || it !in goalKey }) dynamic = true
                out += ReplayAct("type", e.type.value, e.text, a.text)
            }
            Action.Enter -> out += ReplayAct("enter")
            Action.Back -> out += ReplayAct("back")
            is Action.Swipe -> out += ReplayAct(if (a.y2 < a.y1) "scroll_down" else "scroll_up")
            is Action.Wait -> out += ReplayAct("wait", arg = a.ms.toString())
            is Action.Launch -> out += ReplayAct("launch", arg = a.packageName)
            is Action.LongPress -> return null
        }
        return out to dynamic
    }

    /** The one element a recorded act meant on this screen, or null if absent or ambiguous. */
    fun resolve(act: ReplayAct, s: Screen): UiElement? {
        val same = s.elements.filter {
            it.interactable && it.type.value == act.elType && norm(it.text) == norm(act.elText)
        }
        if (same.size == 1) return same[0]
        if (same.isEmpty() && act.elType == ElementType.TEXT_FIELD.value) {
            return s.elements.filter { it.type == ElementType.TEXT_FIELD }.singleOrNull()
        }
        return null
    }

    /** Acts -> real actions on this screen, or null when any touched element cannot be found. */
    fun toActions(acts: List<ReplayAct>, s: Screen): List<Action>? {
        val out = mutableListOf<Action>()
        for (a in acts) when (a.kind) {
            "tap" -> { val e = resolve(a, s) ?: return null; out += Action.Tap(e.bounds.centerX, e.bounds.centerY) }
            "type" -> { val e = resolve(a, s) ?: return null
                out += Action.TypeText(a.text, e.bounds.centerX, e.bounds.centerY) }
            "enter" -> out += Action.Enter
            "back" -> out += Action.Back
            "scroll_down", "scroll_up" -> {
                val cx = s.width / 2; val lo = (s.height * 0.7).toInt(); val hi = (s.height * 0.3).toInt()
                out += if (a.kind == "scroll_down") Action.Swipe(cx, lo, cx, hi) else Action.Swipe(cx, hi, cx, lo)
            }
            "wait" -> out += Action.Wait(a.arg.toLongOrNull() ?: 1000L)
            "launch" -> out += Action.Launch(a.arg)
            else -> return null
        }
        return out
    }
}
