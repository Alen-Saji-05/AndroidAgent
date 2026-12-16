package com.group17.agent

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.group17.agent.core.AgentLoop
import com.group17.agent.core.GeminiClient
import com.group17.agent.core.Grounder
import com.group17.agent.core.GroqClient
import com.group17.agent.core.HeuristicVerifier
import com.group17.agent.core.LlmVerifier
import com.group17.agent.core.LoopListener
import com.group17.agent.core.Planner
import com.group17.agent.core.RunResult
import com.group17.agent.core.StepRecord
import com.group17.agent.core.Subgoal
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

    /** Returns an error message, or null if the task started. */
    fun start(context: Context, goal: String): String? {
        val service = AgentService.instance ?: return "Turn on the Agent accessibility service first."
        if (busy) return "A task is already running."
        val s = Settings(context)
        if (s.geminiKey.isBlank() || s.groqKey.isBlank()) return "Add your Gemini and Groq API keys in Settings."

        val groq = GroqClient(s.groqKey, s.groqModel)
        val listener = object : LoopListener {
            override fun onStatus(text: String) {
                service.setStatus(text); main.post { observer?.onStatus(text) }
            }
            override fun onStep(rec: StepRecord) { main.post { observer?.onStep(rec) } }
            override fun confirm(subgoal: Subgoal) = service.askApproval(subgoal.description)
        }
        val l = AgentLoop(
            planner = Planner(GeminiClient(s.geminiKey, s.geminiModel)),
            grounder = Grounder(groq),
            verifier = if (s.llmVerifier) LlmVerifier(groq) else HeuristicVerifier(),
            device = service, listener = listener,
        )
        loop = l
        service.showPanel { l.cancelled = true }
        worker.execute {
            val result = try { l.run(goal) } finally { loop = null }
            service.setStatus("Finished: ${result.stopped}")
            main.postDelayed({ service.hidePanel() }, 4000)
            main.post { observer?.onFinished(result) }
        }
        return null
    }

    fun stop() { loop?.cancelled = true }
}
