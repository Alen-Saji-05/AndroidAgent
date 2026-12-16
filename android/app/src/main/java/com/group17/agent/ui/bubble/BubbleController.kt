package com.group17.agent.ui.bubble

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.group17.agent.AgentService
import com.group17.agent.MainActivity
import com.group17.agent.Settings
import com.group17.agent.ui.AgentUiController
import com.group17.agent.ui.BubbleState
import com.group17.agent.ui.theme.AgentTheme
import kotlin.math.roundToInt

/**
 * The floating assistant bubble: one ComposeView in an accessibility overlay
 * window (TYPE_ACCESSIBILITY_OVERLAY, so no "draw over other apps" permission).
 *
 * It rests at the bottom centre of the screen, just above the navigation bar.
 * While resting the window is only as big as the orb, so the rest of the
 * screen stays touchable; it becomes full-screen only while expanded (scrim +
 * card). It is never focusable here, so it never takes the keyboard from the
 * app underneath.
 *
 * It is hidden while the agent is running (the run is shown in the agent panel
 * for now), so an agent gesture can't land on it; AgentService also refuses any
 * gesture that would hit [bounds].
 *
 * Main thread only.
 */
class BubbleController(private val service: AgentService) {

    private val wm = service.getSystemService(WindowManager::class.java)
    private val settings = Settings(service)
    private val density = service.resources.displayMetrics.density

    private val windowPx = (WINDOW_DP * density).roundToInt()
    private val liftPx = (LIFT_DP * density).roundToInt()

    private var view: ComposeView? = null
    private var owner: OverlayOwner? = null
    private val params = WindowManager.LayoutParams(
        windowPx, windowPx,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    )

    private var expanded by mutableStateOf(false)

    /** Hidden by a long-press until the app is opened again. */
    private var hiddenForSession = false
    private var runActive = false

    /** Screen area the bubble covers right now (empty when not shown). */
    @Volatile var bounds = Rect()
        private set

    // ------------------------------------------------------------- visibility

    /** Show or hide according to settings, session hiding and the run state. */
    fun sync() {
        val want = settings.bubbleEnabled && !settings.pcMode && !hiddenForSession && !runActive
        if (want && view == null) add() else if (!want && view != null) remove()
    }

    /** The app was opened: undo a long-press hide, re-read settings. */
    fun appOpened() {
        hiddenForSession = false
        sync()
    }

    fun onState(state: BubbleState) {
        val running = state.running
        if (running != runActive) {
            runActive = running
            if (running) expanded = false
            sync()
        }
    }

    fun destroy() = remove()

    private fun add() {
        val v = ComposeView(service).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        }
        val o = OverlayOwner().also { it.attachTo(v); it.create() }
        v.setContent {
            AgentTheme {
                val state by AgentUiController.state.collectAsState()
                BubbleOverlay(
                    expanded = expanded,
                    state = state,
                    bottomInsetPx = liftPx + navBarHeight(),
                    onTap = ::toggle,
                    onLongPress = ::longPressHide,
                    onHide = ::hideForSession,
                    onCollapse = { expand(false) },
                    onOpenApp = ::openApp,
                )
            }
        }
        placeResting()
        wm.addView(v, params)
        view = v; owner = o
        updateBounds()
    }

    private fun remove() {
        view?.let { runCatching { wm.removeView(it) } }
        owner?.destroy()
        view = null; owner = null
        expanded = false
        bounds = Rect()
    }

    // --------------------------------------------------------------- layout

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

    /** Bottom centre, lifted clear of the navigation bar / gesture handle. */
    private fun placeResting() {
        params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        params.width = windowPx; params.height = windowPx
        params.x = 0
        params.y = liftPx + navBarHeight()
    }

    private fun placeExpanded() {
        params.gravity = Gravity.TOP or Gravity.START
        params.width = WindowManager.LayoutParams.MATCH_PARENT
        params.height = WindowManager.LayoutParams.MATCH_PARENT
        params.x = 0; params.y = 0
    }

    // ----------------------------------------------------- expand / collapse

    private fun toggle() = expand(!expanded)

    private fun expand(on: Boolean) {
        if (view == null || on == expanded) return
        view?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        expanded = on
        if (on) placeExpanded() else placeResting()
        relayout()
    }

    private fun longPressHide() {
        view?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        hideForSession()
    }

    private fun hideForSession() {
        hiddenForSession = true
        sync()
    }

    private fun openApp() {
        expand(false)
        service.startActivity(
            Intent(service, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
    }

    private fun relayout() {
        val v = view ?: return
        runCatching { wm.updateViewLayout(v, params) }
        updateBounds()
    }

    private fun updateBounds() {
        val (w, h) = screen()
        bounds = when {
            view == null -> Rect()
            expanded -> Rect(0, 0, w, h)
            else -> {
                val left = (w - windowPx) / 2
                val bottom = h - params.y
                Rect(left, bottom - windowPx, left + windowPx, bottom)
            }
        }
    }

    companion object {
        /** Resting window: the orb plus its halo (the sphere itself is ~56dp). */
        const val WINDOW_DP = 76f
        /** Gap between the resting bubble and the navigation bar. */
        const val LIFT_DP = 20f
        /** Size of the orb canvas (sphere + halo) while resting and expanded. */
        const val RESTING_ORB_DP = 76f
        const val EXPANDED_ORB_DP = 168f
    }
}
