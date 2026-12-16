package com.group17.agent

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * The agent app's main screen: speak or type a command, check it, tap Send.
 *
 * Speech recognition runs ON THE PHONE (on-device recogniser where available).
 * The transcript is editable and nothing runs until Send, so a misheard command
 * never runs on its own (D23).
 *
 * By default the whole agent runs on the phone (D28): AgentService reads the
 * screen and acts, sensitive steps are approved in its floating panel. In PC
 * mode (Settings) the command goes to the Python harness instead, and approval
 * stays on the PC terminal.
 */
class MainActivity : Activity() {

    private val client = AgentClient()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var polling = false

    private lateinit var micButton: Button
    private lateinit var sendButton: Button
    private lateinit var commandField: EditText
    private lateinit var hearing: TextView
    private lateinit var connection: TextView
    private lateinit var progress: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildLayout())
        AgentRunner.observer = runObserver
    }

    override fun onResume() {
        super.onResume()
        checkConnection()
    }

    private val runObserver = object : AgentRunner.Observer {
        private val log = StringBuilder()
        override fun onStatus(text: String) {
            hearing.text = text
        }
        override fun onStep(rec: com.group17.agent.core.StepRecord) {
            log.append("${rec.step}. ${rec.subgoal}\n    ${rec.action ?: "—"} → ${rec.update}")
            if (rec.verdict.isNotEmpty()) log.append(" [${rec.verdict}]")
            log.append("\n")
            progress.text = log.toString()
        }
        override fun onFinished(result: com.group17.agent.core.RunResult) {
            log.append("\nFinished: ${result.stopped}\n")
            if (result.timings.isNotEmpty()) log.append("time: ${result.timingSummary()}\n")
            progress.text = log.toString()
            log.setLength(0)
            sendButton.isEnabled = true
        }
    }

    override fun onDestroy() {
        recognizer?.destroy()
        polling = false
        io.shutdownNow()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- speech

    private fun createRecognizer(): SpeechRecognizer? {
        if (Build.VERSION.SDK_INT >= 33 &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
        ) {
            hearing.text = "Using on-device speech recognition"
            return SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
        }
        if (SpeechRecognizer.isRecognitionAvailable(this)) {
            hearing.text = "Using system speech recognition (offline preferred)"
            return SpeechRecognizer.createSpeechRecognizer(this)
        }
        return null
    }

    private fun toggleListening() {
        if (listening) {
            recognizer?.stopListening()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        if (recognizer == null) {
            recognizer = createRecognizer()?.also { it.setRecognitionListener(listener) }
        }
        val rec = recognizer ?: run {
            hearing.text = "No speech recogniser on this phone. Type the command instead."
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        rec.startListening(intent)
        setListening(true)
    }

    private fun setListening(on: Boolean) {
        listening = on
        micButton.text = if (on) "Stop" else "Speak"
        micButton.setBackgroundColor(if (on) Color.parseColor("#C62828") else Color.parseColor("#1565C0"))
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { hearing.text = "Listening…" }
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { hearing.text = "Processing…" }
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partial: Bundle?) {
            best(partial)?.let { commandField.setText(it) }
        }

        override fun onResults(results: Bundle?) {
            setListening(false)
            val text = best(results)
            if (text.isNullOrBlank()) {
                hearing.text = "Didn't catch that. Try again."
            } else {
                commandField.setText(text)
                commandField.setSelection(text.length)
                hearing.text = "Check the command, then tap Send."
            }
        }

        override fun onError(error: Int) {
            setListening(false)
            hearing.text = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that. Try again."
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission needed."
                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    "Recogniser needs a network (no offline language pack?)."
                else -> "Speech error $error. Try again or type the command."
            }
        }

        private fun best(b: Bundle?): String? =
            b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, grants: IntArray) {
        if (code == REQ_MIC && grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            toggleListening()
        } else if (code == REQ_MIC) {
            hearing.text = "Microphone permission denied. You can still type commands."
        }
    }

    // ----------------------------------------------------------------- agent

    private fun checkConnection() {
        if (!Settings(this).pcMode) {
            val on = AgentService.isRunning
            connection.text = if (on) "● Agent ready (runs on this phone)" else
                "● Accessibility service off — tap here to turn it on"
            connection.setTextColor(if (on) Color.parseColor("#2E7D32") else Color.parseColor("#C62828"))
            return
        }
        io.execute {
            val ok = client.health()
            main.post {
                connection.text = if (ok) "● Connected to PC agent" else
                    "● PC agent not reachable. Start it: python -m executor.server"
                connection.setTextColor(if (ok) Color.parseColor("#2E7D32") else Color.parseColor("#C62828"))
            }
        }
    }

    private fun send() {
        val goal = commandField.text.toString().trim()
        if (goal.isEmpty()) {
            hearing.text = "Say or type a command first."
            return
        }
        if (!Settings(this).pcMode) {
            val error = AgentRunner.start(this, goal)
            if (error != null) {
                progress.text = error
                if (!AgentService.isRunning) openAccessibilitySettings()
            } else {
                sendButton.isEnabled = false
                progress.text = "\"$goal\"\n\n"
            }
            return
        }
        sendButton.isEnabled = false
        io.execute {
            try {
                val id = client.submit(goal)
                main.post {
                    progress.text = "Task $id sent: \"$goal\"\n"
                    startPolling()
                }
            } catch (e: Exception) {
                main.post {
                    sendButton.isEnabled = true
                    progress.text = "Could not send: ${e.message}"
                    checkConnection()
                }
            }
        }
    }

    private fun startPolling() {
        polling = true
        val tick = object : Runnable {
            override fun run() {
                if (!polling) return
                io.execute {
                    val s = try { client.status() } catch (e: Exception) { null }
                    main.post {
                        if (s != null) render(s)
                        if (s == null || s.optString("state") == "running") {
                            main.postDelayed(this, 1000)
                        } else {
                            polling = false
                            sendButton.isEnabled = true
                        }
                    }
                }
            }
        }
        main.post(tick)
    }

    private fun render(s: org.json.JSONObject) {
        val sb = StringBuilder("\"${s.optString("goal")}\"\n\n")
        val steps = s.optJSONArray("steps")
        if (steps != null) {
            for (i in 0 until steps.length()) {
                val st = steps.getJSONObject(i)
                val action = st.optString("action").takeIf { it.isNotEmpty() && it != "null" } ?: "—"
                sb.append("${st.optInt("step")}. ${st.optString("subgoal")}\n")
                sb.append("    $action → ${st.optString("update")}\n")
            }
        }
        val waiting = s.optString("awaiting_confirmation")
        if (waiting.isNotEmpty() && waiting != "null") {
            sb.append("\n⚠ Sensitive step: \"$waiting\"\nApprove or deny it on the PC.\n")
        }
        when (s.optString("state")) {
            "running" -> sb.append("\nRunning…")
            "done" -> sb.append("\nFinished: ${s.optString("stopped")}")
            "failed" -> sb.append("\nFailed: ${s.optString("stopped")}")
        }
        progress.text = sb.toString()
    }

    // ---------------------------------------------------------------- layout

    private fun buildLayout(): ScrollView {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "Agent"
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
        })
        connection = TextView(this).apply {
            text = "Checking…"
            setOnClickListener {
                if (!Settings(this@MainActivity).pcMode && !AgentService.isRunning) openAccessibilitySettings()
                else checkConnection()
            }
        }
        root.addView(connection)
        root.addView(Button(this).apply {
            text = "Settings"
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        })

        micButton = Button(this).apply {
            text = "Speak"
            textSize = 22f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#1565C0"))
            setOnClickListener { toggleListening() }
        }
        root.addView(micButton, LinearLayout.LayoutParams(MATCH_PARENT, pad * 9).apply {
            topMargin = pad * 2
        })

        hearing = TextView(this).apply {
            text = "Tap Speak and say a command, e.g. \"open chrome and search for pizza\"."
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, pad, 0, pad)
        }
        root.addView(hearing)

        commandField = EditText(this).apply {
            hint = "Command"
            textSize = 18f
        }
        root.addView(commandField, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        sendButton = Button(this).apply {
            text = "Send"
            setOnClickListener { send() }
        }
        root.addView(sendButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        progress = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setPadding(0, pad, 0, 0)
        }
        root.addView(progress)

        return ScrollView(this).apply { addView(root) }
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    companion object {
        private const val REQ_MIC = 1
    }
}
