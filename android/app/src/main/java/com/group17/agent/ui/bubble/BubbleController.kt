package com.group17.agent.ui.bubble

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.group17.agent.AgentRunner
import com.group17.agent.AgentService
import com.group17.agent.MainActivity
import com.group17.agent.Settings
import com.group17.agent.WakeWordService
import com.group17.agent.ui.AgentUiController
import com.group17.agent.ui.BubblePhase
import com.group17.agent.ui.BubbleState
import com.group17.agent.ui.theme.AgentTheme
import kotlin.math.roundToInt

/** What the bubble is showing. RESTING is the small orb; WORKING/RESULT the pill; the rest full-screen. */
enum class BubbleMode {
    RESTING, LISTENING, CONFIRM, EDITING, MESSAGE,   // voice and command input
    WORKING, STEPS, APPROVAL, RESULT,               // a run in progress / just finished
}

/**
 * The floating assistant bubble: one ComposeView in an accessibility overlay
 * window (TYPE_ACCESSIBILITY_OVERLAY, so no "draw over other apps" permission).
 *
 * By default it is not on screen at all: it appears when called (the assist
 * gesture or "Hey Agent", [summon]) or during a run, and goes away after.
 * With "Always show the orb" on, it rests as a small living orb at the bottom
 * centre. Tap → listen → the heard
 * command is shown on a confirm card → it runs only when the user taps Run
 * (voice is input, never approval: D23).
 *
 * During a run it becomes a pill (orb, current step, Stop) and it is the run's
 * only UI: progress, the step list, and the approval card for sensitive steps.
 * So while a run is active the bubble shows even if the user hid or disabled
 * it. Only the user's tap on Approve answers [requestApproval] (D15): agent
 * gestures are refused while the card shows (AgentService), and Approve is
 * disarmed for a moment after the card appears so a tap already in progress
 * can't land on it.
 *
 * The window is sized to what is shown: orb- or pill-sized at the bottom, so
 * the rest of the screen stays usable; full-screen only for cards with a scrim.
 * It takes key focus only for full-screen input and approval (Back closes
 * input); only the edit field opens the keyboard.
 *
 * Never shown while the phone is locked or its screen is off; locking the
 * phone during a run stops it and denies a pending approval.
 *
 * Main thread only, except [bounds] and [blocksAgent] (read by the agent thread).
 */
@SuppressLint("InlinedApi")   // CONFIRM/REJECT haptics: haptic() falls back below Android 11
class BubbleController(private val service: AgentService) {

    private val wm = service.getSystemService(WindowManager::class.java)
    private val settings = Settings(service)
    private val keyguard = service.getSystemService(KeyguardManager::class.java)
    private val power = service.getSystemService(PowerManager::class.java)
    private val density = service.resources.displayMetrics.density

    private val orbWindowPx = (WINDOW_DP * density).roundToInt()
    private val pillHeightPx = (PILL_HEIGHT_DP * density).roundToInt()
    private val pillMaxWidthPx = (PILL_MAX_WIDTH_DP * density).roundToInt()
    private val sideMarginPx = (16 * density).roundToInt()
    private val liftPx = (LIFT_DP * density).roundToInt()
    private val blurRadiusPx = (BLUR_DP * density).roundToInt()

    private var root: BubbleRoot? = null
    private var owner: OverlayOwner? = null
    private val params = WindowManager.LayoutParams(
        orbWindowPx, orbWindowPx,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    )

    // UI state read by the composables.
    private var mode by mutableStateOf(BubbleMode.RESTING)
    private var transcript by mutableStateOf("")
    private var draft by mutableStateOf("")
    private var message by mutableStateOf("")
    private var messageOpensApp by mutableStateOf(false)
    private var level by mutableFloatStateOf(0f)
    private var approvalQuestion by mutableStateOf("")
    /** The system allows windows to blur what's behind them (Android 12+; off in battery saver). */
    private var blurAllowed by mutableStateOf(
        Build.VERSION.SDK_INT >= 31 && wm.isCrossWindowBlurEnabled,
    )
    private val blurListener = java.util.function.Consumer<Boolean> { on ->
        blurAllowed = on
        applyFlags(); relayout()
    }

    private var recognizer: SpeechRecognizer? = null
    private var pendingApproval: ((Boolean) -> Unit)? = null

    /** Hidden by a long-press until the app is opened again. */
    private var hiddenForSession = false
    /** Shown by the assist gesture although the resting orb is off or hidden; goes away on collapse. */
    private var summoned = false
    /** An on-device run is active or its result is still on show. */
    private var runShowing = false
    private var passThrough = false

    /**
     * The phone is locked or its screen is off. Then the bubble is hidden and a
     * run stops: nobody but the unlocked owner may give commands or approve.
     */
    private var away = isAway()

    private fun isAway() = !power.isInteractive || keyguard.isKeyguardLocked

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onScreenChanged()
    }

    init {
        if (Build.VERSION.SDK_INT >= 31) wm.addCrossWindowBlurEnabledListener(service.mainExecutor, blurListener)
        service.registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        })
    }

    /** Locked or screen off: deny a pending approval, stop the run, hide. Unlocked: show again. */
    private fun onScreenChanged() {
        away = isAway()
        if (away) {
            answerApproval(false)
            if (AgentUiController.state.value.let { it.running && !it.onPc }) AgentRunner.stop()
            releaseRecognizer()
            summoned = false
        }
        sync()
    }

    /** Screen area the bubble covers right now (empty when not shown). */
    @Volatile var bounds = Rect()
        private set

    /** True while agent gestures must not touch the bubble at all (approval card). */
    @Volatile var blocksAgent = false
        private set

    // ------------------------------------------------------------- visibility

    /** Show or hide according to settings, session hiding and the run state. */
    fun sync() {
        val want = !away && (runShowing || summoned ||
            (settings.bubbleEnabled && !settings.pcMode && !hiddenForSession))
        if (want && root == null) add() else if (!want && root != null) remove()
    }

    /** The app was opened: undo a long-press hide, re-read settings. */
    fun appOpened() {
        hiddenForSession = false
        sync()
    }

    /** Follows the run: WORKING → (APPROVAL) → DONE → collapse. PC-mode runs are not shown. */
    fun onState(state: BubbleState) {
        val onDevice = !state.onPc
        when {
            onDevice && state.running -> {
                if (!runShowing) {
                    runShowing = true
                    sync()
                    // A run started (from the bubble or the app): drop any input UI.
                    releaseRecognizer()
                    switchTo(BubbleMode.WORKING)
                }
            }
            onDevice && state.phase == BubblePhase.DONE && runShowing -> {
                if (mode != BubbleMode.RESULT) {
                    haptic(HapticFeedbackConstants.CONFIRM)
                    switchTo(BubbleMode.RESULT)
                }
            }
            runShowing -> {                     // collapsed after the result
                runShowing = false
                switchTo(BubbleMode.RESTING)
                sync()
            }
        }
    }

    /**
     * The assist gesture (long-press power, corner swipe; D31): show the bubble
     * and listen straight away, even if the resting orb is turned off or hidden.
     * During a run it opens the step list instead (progress and Stop).
     */
    fun summon() {
        if (runShowing) {
            if (mode == BubbleMode.WORKING) switchTo(BubbleMode.STEPS)
            return
        }
        if (isAway()) return                    // never on the lock screen
        summoned = true
        sync()
        if (mode != BubbleMode.LISTENING) startListening()
    }

    fun destroy() {
        runCatching { service.unregisterReceiver(screenReceiver) }
        if (Build.VERSION.SDK_INT >= 31) runCatching { wm.removeCrossWindowBlurEnabledListener(blurListener) }
        answerApproval(false)
        remove()
    }

    private fun add() {
        val compose = ComposeView(service).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        }
        val r = BubbleRoot(service) { onBack() }.apply { addView(compose) }
        val o = OverlayOwner().also { it.attachTo(r); it.create() }
        compose.setContent {
            AgentTheme {
                val run by AgentUiController.state.collectAsState()
                BubbleOverlay(
                    mode = mode,
                    transcript = transcript,
                    draft = draft,
                    message = message,
                    messageOpensApp = messageOpensApp,
                    level = level,
                    run = run,
                    approvalQuestion = approvalQuestion,
                    bottomInsetPx = liftPx + navBarHeight(),
                    backdropBlurred = blurAllowed && blursBehind(mode),
                    actions = actions,
                )
            }
        }
        mode = BubbleMode.RESTING
        placeFor(BubbleMode.RESTING)
        wm.addView(r, params)
        root = r; owner = o
        updateBounds()
    }

    private fun remove() {
        releaseRecognizer()
        root?.let { runCatching { wm.removeView(it) } }
        owner?.destroy()
        root = null; owner = null
        mode = BubbleMode.RESTING
        bounds = Rect(); blocksAgent = false
    }

    // --------------------------------------------------------------- actions

    private val actions = object : BubbleActions {
        override fun onRestingTap() = startListening()
        override fun onRestingLongPress() {
            haptic(HapticFeedbackConstants.LONG_PRESS)
            hideForSession()
        }
        override fun onHide() = hideForSession()

        override fun onOrbTap() {
            if (mode == BubbleMode.LISTENING) recognizer?.stopListening() else startListening()
        }
        override fun onKeyboard() = edit(if (mode == BubbleMode.CONFIRM) transcript else "")
        override fun onEdit() = edit(transcript)
        override fun onDraftChange(text: String) { draft = text }
        override fun onRun(text: String) = run(text)
        override fun onDismiss() = onBack()
        override fun onOpenApp() = openApp()

        override fun onStop() {
            haptic(HapticFeedbackConstants.REJECT)
            AgentRunner.stop()
        }
        override fun onShowSteps() { if (mode == BubbleMode.WORKING) switchTo(BubbleMode.STEPS) }
        override fun onHideSteps() { if (mode == BubbleMode.STEPS) switchTo(BubbleMode.WORKING) }
        override fun onApprove() = answerApproval(true)
        override fun onDeny() = answerApproval(false)
        override fun onResultTap() = AgentUiController.collapse()
    }

    /** Back key / scrim tap: close what is open. Never answers an approval. */
    private fun onBack() {
        when (mode) {
            BubbleMode.STEPS -> switchTo(BubbleMode.WORKING)
            BubbleMode.APPROVAL, BubbleMode.WORKING, BubbleMode.RESULT, BubbleMode.RESTING -> {}
            else -> collapseInput(cancelled = true)
        }
    }

    // -------------------------------------------------------------- approval

    /**
     * Show the approval card for a sensitive step; [answer] gets the user's tap.
     * Called on the main thread by AgentService.askApproval, which blocks the
     * agent thread meanwhile. If the card can't be shown, the step is denied.
     */
    fun requestApproval(question: String, answer: (Boolean) -> Unit) {
        answerApproval(false)                      // never two pending
        runShowing = true
        sync()
        if (root == null) { answer(false); return }
        pendingApproval = answer
        approvalQuestion = question
        AgentUiController.approvalRequested(question)
        switchTo(BubbleMode.APPROVAL)
        haptic(HapticFeedbackConstants.LONG_PRESS)
    }

    /** Clear a pending approval (timeout, service going away) as denied. */
    fun cancelApproval() = answerApproval(false)

    private fun answerApproval(ok: Boolean) {
        val cb = pendingApproval ?: return
        pendingApproval = null
        AgentUiController.approvalCleared()
        if (mode == BubbleMode.APPROVAL) switchTo(BubbleMode.WORKING)
        haptic(if (ok) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT)
        cb(ok)
    }

    // ----------------------------------------------------- agent pass-through

    /**
     * Let an agent gesture through the pill to the app underneath (or stop
     * doing so). Never while the approval card shows; AgentService refuses
     * those gestures outright.
     */
    fun setPassThrough(on: Boolean) {
        if (root == null || on == passThrough) return
        passThrough = on
        applyFlags()
        relayout()
    }

    // ----------------------------------------------------------------- voice

    private fun startListening() {
        if (root == null || runShowing) return
        if (service.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // Permission is asked for in the app, never from the overlay.
            showMessage("Allow the microphone in the Agent app to talk to the bubble. You can type instead.", opensApp = true)
            return
        }
        if (recognizer == null) recognizer = createRecognizer()?.also { it.setRecognitionListener(listener) }
        val rec = recognizer ?: run {
            showMessage("No speech recogniser on this phone. Tap the keyboard to type instead.", opensApp = false)
            return
        }
        transcript = ""; level = 0f
        switchTo(BubbleMode.LISTENING)
        haptic(HapticFeedbackConstants.CONTEXT_CLICK)
        AgentUiController.listeningStarted()
        WakeWordService.releaseMic()            // the wake word lets go of the mic first (D32)
        rec.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        })
    }

    private fun createRecognizer(): SpeechRecognizer? = when {
        Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(service) ->
            SpeechRecognizer.createOnDeviceSpeechRecognizer(service)
        SpeechRecognizer.isRecognitionAvailable(service) -> SpeechRecognizer.createSpeechRecognizer(service)
        else -> null
    }

    /** Released whenever input closes, so the mic is never held in the background. */
    private fun releaseRecognizer() {
        recognizer?.let { runCatching { it.cancel() }; it.destroy() }
        recognizer = null
        level = 0f
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) { level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { level = 0f }
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partial: Bundle?) {
            best(partial)?.let { transcript = it; AgentUiController.transcript(it) }
        }

        override fun onResults(results: Bundle?) {
            if (mode != BubbleMode.LISTENING) return
            haptic(HapticFeedbackConstants.CONTEXT_CLICK)
            val text = best(results)
            if (text.isNullOrBlank()) {
                AgentUiController.inputCancelled()
                showMessage("Didn't catch that. Tap the orb to try again.", opensApp = false)
            } else {
                transcript = text
                AgentUiController.commandHeard(text)
                switchTo(BubbleMode.CONFIRM)
            }
        }

        override fun onError(error: Int) {
            if (mode != BubbleMode.LISTENING) return
            AgentUiController.inputCancelled()
            showMessage(
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that. Tap the orb to try again."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        "Allow the microphone in the Agent app to talk to the bubble."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        "Speech recognition needs a network (no offline language pack?). You can type instead."
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "The microphone is busy. Try again in a moment."
                    else -> "Speech error $error. Try again or type instead."
                },
                opensApp = error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
            )
        }

        private fun best(b: Bundle?): String? =
            b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
    }

    // ------------------------------------------------------------ commands

    private fun edit(text: String) {
        recognizer?.cancel()
        draft = text
        switchTo(BubbleMode.EDITING)
    }

    /** The user tapped Run on their own command: only now does anything execute. */
    private fun run(text: String) {
        val goal = text.trim()
        if (goal.isEmpty()) return
        releaseRecognizer()
        haptic(HapticFeedbackConstants.CONFIRM)
        val error = AgentRunner.start(service, goal)
        if (error != null) showMessage(error, opensApp = true)
        // On success runStarted() → onState(running) switches to the pill.
    }

    private fun showMessage(text: String, opensApp: Boolean) {
        recognizer?.cancel()
        message = text; messageOpensApp = opensApp
        switchTo(BubbleMode.MESSAGE)
    }

    private fun collapseInput(cancelled: Boolean) {
        releaseRecognizer()
        if (cancelled) AgentUiController.inputCancelled()
        switchTo(BubbleMode.RESTING)
    }

    private fun hideForSession() {
        hiddenForSession = true
        sync()
    }

    private fun openApp() {
        collapseInput(cancelled = true)
        service.startActivity(
            Intent(service, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
    }

    // --------------------------------------------------------------- layout

    private fun switchTo(m: BubbleMode) {
        if (m == BubbleMode.RESTING && summoned) {
            summoned = false
            sync()                          // an orb that is off or hidden goes away again
        }
        if (root == null) { mode = m; return }
        mode = m
        if (m != BubbleMode.WORKING && m != BubbleMode.RESULT) passThrough = false
        blocksAgent = m == BubbleMode.APPROVAL
        placeFor(m)
        applyFlags()
        relayout()
    }

    /**
     * Full-screen input and approval take key focus, so Back closes them (or,
     * on the approval card, is swallowed instead of reaching the app under it).
     * The orb, the pill and the step list never take focus: the app keeps its
     * keyboard, and during a run the agent's app stays focused.
     */
    private fun takesFocus(m: BubbleMode) = when (m) {
        BubbleMode.LISTENING, BubbleMode.CONFIRM, BubbleMode.EDITING,
        BubbleMode.MESSAGE, BubbleMode.APPROVAL -> true
        else -> false
    }

    /**
     * Full-screen input and the step list frost the screen behind them (real
     * blur, Siri-style). Not the approval card: there the user should see what
     * the agent is about to act on. The orb and the pill are small windows over
     * a live app and can't blur just their own area, so they don't blur.
     */
    private fun blursBehind(m: BubbleMode) = when (m) {
        BubbleMode.LISTENING, BubbleMode.CONFIRM, BubbleMode.EDITING,
        BubbleMode.MESSAGE, BubbleMode.STEPS -> true
        else -> false
    }

    private fun applyFlags() {
        var f = WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!takesFocus(mode)) f = f or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (passThrough) f = f or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (Build.VERSION.SDK_INT >= 31) {
            val blur = blurAllowed && blursBehind(mode)
            if (blur) f = f or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            params.blurBehindRadius = if (blur) blurRadiusPx else 0
        }
        params.flags = f
    }

    private fun screen(): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= 30) {
            wm.currentWindowMetrics.bounds.let { it.width() to it.height() }
        } else {
            val m = DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
            m.widthPixels to m.heightPixels
        }

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun navBarHeight(): Int {
        if (Build.VERSION.SDK_INT >= 30) {
            return wm.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
        }
        val id = service.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (id > 0) service.resources.getDimensionPixelSize(id) else 0
    }

    private fun placeFor(m: BubbleMode) {
        val bottom = liftPx + navBarHeight()
        when (m) {
            BubbleMode.RESTING -> {
                params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                params.width = orbWindowPx; params.height = orbWindowPx
                params.x = 0; params.y = bottom
            }
            BubbleMode.WORKING, BubbleMode.RESULT -> {
                // A pill at the bottom: only its own area takes touches.
                val (w, _) = screen()
                params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                params.width = minOf(w - 2 * sideMarginPx, pillMaxWidthPx); params.height = pillHeightPx
                params.x = 0; params.y = bottom
            }
            else -> {
                params.gravity = Gravity.TOP or Gravity.START
                params.width = WindowManager.LayoutParams.MATCH_PARENT
                params.height = WindowManager.LayoutParams.MATCH_PARENT
                params.x = 0; params.y = 0
            }
        }
        // The edit card sits at the top, so the keyboard never covers it.
        params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
    }

    private fun relayout() {
        val v = root ?: return
        runCatching { wm.updateViewLayout(v, params) }
        updateBounds()
    }

    private fun updateBounds() {
        val (w, h) = screen()
        bounds = when {
            root == null -> Rect()
            params.width == WindowManager.LayoutParams.MATCH_PARENT -> Rect(0, 0, w, h)
            else -> {
                val left = (w - params.width) / 2
                val bottom = h - params.y
                Rect(left, bottom - params.height, left + params.width, bottom)
            }
        }
    }

    /** CONFIRM / REJECT exist from Android 11; older phones get a plain click. */
    private fun haptic(type: Int) {
        val t = if (Build.VERSION.SDK_INT < 30 &&
            (type == HapticFeedbackConstants.CONFIRM || type == HapticFeedbackConstants.REJECT)
        ) HapticFeedbackConstants.VIRTUAL_KEY else type
        root?.performHapticFeedback(t)
    }

    /** Root view of the overlay: turns the Back key into "close" while it has focus. */
    private class BubbleRoot(context: Context, private val onBack: () -> Unit) : FrameLayout(context) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP) onBack()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    companion object {
        /** Resting window: the orb plus its halo (the sphere itself is ~56dp). */
        const val WINDOW_DP = 76f
        /** Gap between the bubble and the navigation bar. */
        const val LIFT_DP = 20f
        /** Size of the orb canvas (sphere + halo) while resting and expanded. */
        const val RESTING_ORB_DP = 76f
        const val EXPANDED_ORB_DP = 168f
        /** The run pill. */
        const val PILL_HEIGHT_DP = 72f
        const val PILL_MAX_WIDTH_DP = 480f
        /** Strength of the frosted backdrop behind full-screen states. */
        const val BLUR_DP = 28f
        /** Approve stays disabled this long after the card appears. */
        const val APPROVE_ARM_MS = 700L
    }
}
