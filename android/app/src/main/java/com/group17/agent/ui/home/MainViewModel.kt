package com.group17.agent.ui.home

import android.Manifest
import android.app.Application
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.group17.agent.AgentClient
import com.group17.agent.AgentRunner
import com.group17.agent.AgentService
import com.group17.agent.Settings
import com.group17.agent.WakeStatus
import com.group17.agent.WakeWordService
import com.group17.agent.core.StepRecord
import com.group17.agent.ui.AgentUiController
import com.group17.agent.ui.BubbleState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Whether the agent can take a command right now, and if not, why. */
enum class Connection { CHECKING, READY_ON_DEVICE, READY_PC, SERVICE_OFF, PC_UNREACHABLE }

/** Home-screen-only state; the run itself lives in [AgentUiController]. */
data class HomeLocal(
    val command: String = "",
    val hint: String = DEFAULT_HINT,
    val listening: Boolean = false,
    /** Mic input level, 0..1, for the orb's pulse. */
    val level: Float = 0f,
    val connection: Connection = Connection.CHECKING,
    val pcMode: Boolean = false,
    val micGranted: Boolean = false,
    val keysMissing: Boolean = false,
    val bubbleEnabled: Boolean = false,
    /** Agent is the phone's digital assistant, so the assist gesture summons the bubble (D31). */
    val isAssistant: Boolean = false,
    /** "Hey Agent" wake word (D32) switched on. */
    val wakeWordEnabled: Boolean = false,
    /** A one-shot message for the snackbar (send errors). */
    val message: String? = null,
)

data class HomeUiState(
    val local: HomeLocal,
    val run: BubbleState,
    val wake: WakeStatus = WakeStatus(WakeStatus.State.OFF),
) {
    val canSend get() = local.command.isNotBlank() && !run.running
}

const val DEFAULT_HINT = "Tap the orb and say a command"

/**
 * Home screen logic, moved out of the old MainActivity unchanged in behaviour:
 * speech is recognised on the phone, the transcript is editable, and nothing
 * runs until the user taps Send (D23). On-device runs go through AgentRunner;
 * PC mode submits to executor.server and polls it, and approval stays on the PC.
 */
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val client = AgentClient()
    private val local = MutableStateFlow(HomeLocal())
    private var recognizer: SpeechRecognizer? = null
    private var polling: Job? = null

    val state: StateFlow<HomeUiState> =
        combine(local, AgentUiController.state, WakeWordService.status) { l, r, w -> HomeUiState(l, r, w) }
            .stateIn(
                viewModelScope, SharingStarted.Eagerly,
                HomeUiState(local.value, AgentUiController.state.value, WakeWordService.status.value),
            )

    private val ctx get() = getApplication<Application>()

    init {
        // The service can (re)connect after the screen was shown, e.g. right
        // after an update; re-check instead of showing a stale "service off".
        viewModelScope.launch { AgentService.connected.collect { checkConnection() } }
    }

    // ------------------------------------------------------------- lifecycle

    private fun isAssistant(): Boolean =
        Build.VERSION.SDK_INT >= 29 &&
            ctx.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true

    /** Re-read everything that can change while the app is in the background. */
    fun refresh() {
        val s = Settings(ctx)
        local.update {
            it.copy(
                pcMode = s.pcMode,
                micGranted = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED,
                keysMissing = !s.pcMode && s.missingKeys() != null,
                bubbleEnabled = s.bubbleEnabled,
                isAssistant = isAssistant(),
                wakeWordEnabled = s.wakeWordEnabled,
            )
        }
        AgentService.instance?.refreshBubble()
        // A microphone service may only be started while the app is on screen,
        // so (re)start the wake word here if it is switched on (D32).
        if (canRunWakeWord(s)) WakeWordService.start(ctx)
        checkConnection()
    }

    fun checkConnection() {
        if (!Settings(ctx).pcMode) {
            local.update {
                it.copy(connection = if (AgentService.isRunning) Connection.READY_ON_DEVICE else Connection.SERVICE_OFF)
            }
            return
        }
        local.update { it.copy(connection = Connection.CHECKING) }
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { client.health() }
            local.update { it.copy(connection = if (ok) Connection.READY_PC else Connection.PC_UNREACHABLE) }
        }
    }

    fun setBubbleEnabled(on: Boolean) {
        Settings(ctx).bubbleEnabled = on
        local.update { it.copy(bubbleEnabled = on) }
        AgentService.instance?.refreshBubble()
    }

    // ------------------------------------------------------------- wake word

    private fun canRunWakeWord(s: Settings) =
        s.wakeWordEnabled && !s.pcMode &&
            ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Switch "Hey Agent" on or off. The caller has asked for the mic permission first. */
    fun setWakeWord(on: Boolean) {
        val s = Settings(ctx)
        s.wakeWordEnabled = on
        local.update { it.copy(wakeWordEnabled = on) }
        if (on && canRunWakeWord(s)) WakeWordService.start(ctx) else WakeWordService.stop(ctx)
    }

    fun onCommandChange(text: String) = local.update { it.copy(command = text) }

    fun useSuggestion(text: String) = local.update {
        it.copy(command = text, hint = "Check the command, then tap Send.")
    }

    fun messageShown() = local.update { it.copy(message = null) }

    fun onMicPermission(granted: Boolean) {
        local.update { it.copy(micGranted = granted) }
        if (granted) toggleListening()
        else local.update { it.copy(hint = "Microphone permission denied. You can still type commands.") }
    }

    // ---------------------------------------------------------------- speech

    private fun createRecognizer(): SpeechRecognizer? {
        if (Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)) {
            return SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
        }
        if (SpeechRecognizer.isRecognitionAvailable(ctx)) {
            return SpeechRecognizer.createSpeechRecognizer(ctx)
        }
        return null
    }

    /** Start or stop listening. The caller has already checked the mic permission. */
    fun toggleListening() {
        if (local.value.listening) {
            recognizer?.stopListening()
            return
        }
        if (state.value.run.running) return
        if (recognizer == null) {
            recognizer = createRecognizer()?.also { it.setRecognitionListener(listener) }
        }
        val rec = recognizer ?: run {
            local.update { it.copy(hint = "No speech recogniser on this phone. Type the command instead.") }
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        WakeWordService.releaseMic()            // the wake word lets go of the mic first (D32)
        rec.startListening(intent)
        local.update { it.copy(listening = true, level = 0f, hint = "Listening…") }
        AgentUiController.listeningStarted()
    }

    private fun stopped(hint: String) = local.update { it.copy(listening = false, level = 0f, hint = hint) }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = local.update { it.copy(hint = "Listening…") }
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {
            // Typical range is about -2..10 dB; map to 0..1.
            val level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            local.update { it.copy(level = level) }
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() = local.update { it.copy(hint = "Processing…", level = 0f) }
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partial: Bundle?) {
            best(partial)?.let { text ->
                local.update { it.copy(command = text) }
                AgentUiController.transcript(text)
            }
        }

        override fun onResults(results: Bundle?) {
            val text = best(results)
            if (text.isNullOrBlank()) {
                stopped("Didn't catch that. Try again.")
                AgentUiController.inputCancelled()
            } else {
                local.update { it.copy(command = text) }
                stopped("Check the command, then tap Send.")
                AgentUiController.commandHeard(text)
            }
        }

        override fun onError(error: Int) {
            AgentUiController.inputCancelled()
            stopped(
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that. Try again."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission needed."
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        "Recogniser needs a network (no offline language pack?)."
                    else -> "Speech error $error. Try again or type the command."
                }
            )
        }

        private fun best(b: Bundle?): String? =
            b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
    }

    // ----------------------------------------------------------------- agent

    /**
     * Run the command in the text field. Returns true if the accessibility
     * service is off and the caller should open its settings.
     */
    fun send(): Boolean {
        val goal = local.value.command.trim()
        if (goal.isEmpty()) {
            local.update { it.copy(hint = "Say or type a command first.") }
            return false
        }
        if (state.value.run.running) return false
        if (!Settings(ctx).pcMode) {
            val error = AgentRunner.start(ctx, goal)
            if (error != null) {
                local.update { it.copy(message = error) }
                return !AgentService.isRunning
            }
            local.update { it.copy(command = "", hint = DEFAULT_HINT) }
            return false
        }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { client.submit(goal) }
                AgentUiController.runStarted(goal, onPc = true)
                local.update { it.copy(command = "", hint = DEFAULT_HINT) }
                startPolling()
            } catch (e: Exception) {
                local.update { it.copy(message = "Could not send: ${e.message}") }
                checkConnection()
            }
        }
        return false
    }

    /** Stop the current on-device run (PC runs are stopped on the PC). */
    fun stop() = AgentRunner.stop()

    private fun startPolling() {
        polling?.cancel()
        polling = viewModelScope.launch {
            while (isActive) {
                val s = withContext(Dispatchers.IO) { runCatching { client.status() }.getOrNull() }
                if (s == null) {
                    AgentUiController.runFinished(
                        "error", AgentUiController.state.value.steps, "Lost contact with the PC agent.",
                    )
                    local.update { it.copy(message = "Lost contact with the PC agent.") }
                    checkConnection()
                    return@launch
                }
                val steps = parseSteps(s)
                val awaiting = s.optString("awaiting_confirmation").takeIf { it.isNotEmpty() && it != "null" }
                when (s.optString("state")) {
                    "running" -> AgentUiController.pcSnapshot(steps, awaiting)
                    else -> {
                        AgentUiController.runFinished(
                            s.optString("stopped").ifEmpty { s.optString("state") }, steps,
                            doneReply = s.optString("done_reply").take(120).ifBlank { null },
                        )
                        return@launch
                    }
                }
                delay(1000)
            }
        }
    }

    private fun parseSteps(s: JSONObject): List<StepRecord> {
        val arr = s.optJSONArray("steps") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val st = arr.getJSONObject(i)
            StepRecord(
                step = st.optInt("step"),
                subgoalId = st.optString("subgoal_id"),
                subgoal = st.optString("subgoal"),
                action = st.optString("action").takeIf { it.isNotEmpty() && it != "null" },
                update = st.optString("update"),
                note = st.optString("note").takeIf { it != "null" } ?: "",
                verdict = st.optString("verdict").takeIf { it != "null" } ?: "",
            )
        }
    }

    override fun onCleared() {
        recognizer?.destroy()
        polling?.cancel()
        super.onCleared()
    }
}
