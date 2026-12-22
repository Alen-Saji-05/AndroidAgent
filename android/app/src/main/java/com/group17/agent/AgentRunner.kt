package com.group17.agent

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.group17.agent.core.AgentLoop
import com.group17.agent.core.Contact
import com.group17.agent.core.GeminiClient
import com.group17.agent.core.Grounder
import com.group17.agent.core.GroqClient
import com.group17.agent.core.HeuristicVerifier
import com.group17.agent.core.LlmVerifier
import com.group17.agent.core.LoopListener
import com.group17.agent.core.Plan
import com.group17.agent.core.Planner
import com.group17.agent.core.RunResult
import com.group17.agent.core.StepRecord
import com.group17.agent.core.Subgoal
import com.group17.agent.ui.AgentUiController
import com.group17.agent.ui.Replies
import java.util.concurrent.Executors

/** Runs one task at a time on a worker thread, wiring the core to the service. */
object AgentRunner {

    interface Observer {
        fun onStatus(text: String) {}
        fun onStep(rec: StepRecord) {}
        fun onFinished(result: RunResult) {}
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var loop: AgentLoop? = null
    var observer: Observer? = null

    val busy get() = loop != null

    /** Returns an error message, or null if the task started. An error is also
     *  said out loud, the way an assistant would (D33). */
    fun start(context: Context, goal: String): String? =
        tryStart(context, goal)?.also { Speaker.say(Replies.cantStart(it)) }

    private fun tryStart(context: Context, goal: String): String? {
        val service = AgentService.instance ?: return "Turn on the Agent accessibility service first."
        if (busy) return "A task is already running."
        val s = Settings(context)
        s.missingKeys()?.let { return it }

        val groq = GroqClient(s.groqKey, s.groqModel)
        var lastError: String? = null
        val listener = object : LoopListener {
            override fun onStatus(text: String) {
                if (ERROR_STATUS.any { text.startsWith(it) }) lastError = text
                AgentUiController.status(text)
                main.post { observer?.onStatus(text) }
            }
            override fun onPlan(plan: Plan) = AgentUiController.planned(plan.reply, plan.doneReply)
            override fun onStep(rec: StepRecord) {
                AgentUiController.step(rec); main.post { observer?.onStep(rec) }
            }
            // A call or message to a contact shows who and which number, so the user
            // approves exactly what will happen (D34). The detail goes nowhere else.
            override fun confirm(subgoal: Subgoal) = service.askApproval(
                if (subgoal.confirmDetail.isBlank()) subgoal.description
                else "${subgoal.description} — ${subgoal.confirmDetail}")
            // Several contacts fit: ask about each in turn. We never guess who to call.
            override fun chooseContact(candidates: List<Contact>): Contact? =
                candidates.take(MAX_CHOICES).firstOrNull { service.askApproval("Did you mean ${it.shown()}?") }
        }
        val l = AgentLoop(
            planner = Planner(
                if (s.plannerProvider == "gemini") GeminiClient(s.geminiKey, s.geminiModel)
                else GroqClient(s.effectivePlannerGroqKey, s.plannerGroqModel)),
            grounder = Grounder(groq),
            verifier = if (s.llmVerifier) LlmVerifier(groq) else HeuristicVerifier(),
            device = service, listener = listener,
            contacts = { ContactsRepository.book(context) },
            walkthroughs = if (s.rememberRuns) WalkthroughFiles.store(context) else null,
            extractor = groq,
        )
        loop = l
        AgentUiController.runStarted(goal)       // the bubble shows the run, Stop → stop()
        worker.execute {
            // A failure anywhere in a run (model outage, a device call) must end
            // the run with a message, never take the whole app down.
            val result = try {
                l.run(goal)
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                RunResult(plan = null, steps = AgentUiController.state.value.steps, stopped = "error")
            } finally {
                loop = null
            }
            val reason = when (result.stopped) {
                "error" -> friendlyError(lastError)
                "ambiguous" -> "More than one contact fits that name. Say the full name."
                else -> null
            }
            main.postDelayed({ AgentUiController.collapse() }, RESULT_SHOWN_MS)
            AgentUiController.runFinished(result, reason)
            main.post { observer?.onFinished(result) }
        }
        return null
    }

    fun stop() { loop?.cancelled = true }

    /** How long the bubble shows a run's result before going back to the orb. */
    private const val RESULT_SHOWN_MS = 4000L

    /** How many same-name contacts we will ask about before giving up. */
    private const val MAX_CHOICES = 3

    private val ERROR_STATUS = listOf("Planning failed:", "Planner error:", "Grounder error:")

    /** Turn a raw model/transport error into one line a user can act on. */
    fun friendlyError(raw: String?): String {
        val m = raw.orEmpty()
        return when {
            "HTTP 503" in m || "UNAVAILABLE" in m || "high demand" in m ->
                "The model is busy right now. Try again in a minute."
            "HTTP 429" in m -> {
                // Say WHICH model ran out and of what, so the user knows what to change.
                val who = Regex("(Groq|Gemini) ([^:\\s]+): HTTP 429").find(m)?.let { "${it.groupValues[1]} (${it.groupValues[2]})" }
                    ?: "The model"
                val per = Regex("(tokens|requests) per (minute|day)", RegexOption.IGNORE_CASE).find(m)?.value?.lowercase()
                when {
                    per?.endsWith("day") == true ->
                        "$who used up its $per. Switch that model in Settings, or wait until tomorrow."
                    per != null -> "$who hit its $per limit. Wait a minute, then try again."
                    else -> "$who rate limit reached. Wait a bit, then try again."
                }
            }
            "HTTP 401" in m || "HTTP 403" in m || "API key" in m ->
                "An API key was rejected. Check your keys in Settings."
            "HTTP 5" in m -> "The model service had an error. Try again."
            "request failed" in m || "timeout" in m.lowercase() || "Unable to resolve host" in m ->
                "Couldn't reach the model. Check your internet connection."
            m.isBlank() -> "Something went wrong."
            else -> "Something went wrong: ${m.take(120)}"
        }
    }
}
