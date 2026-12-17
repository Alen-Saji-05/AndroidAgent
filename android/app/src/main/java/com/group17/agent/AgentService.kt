package com.group17.agent

import com.group17.agent.ui.AgentUiController
import com.group17.agent.ui.bubble.BubbleController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.group17.agent.core.Action
import com.group17.agent.core.AppEntry
import com.group17.agent.core.Bounds
import com.group17.agent.core.Device
import com.group17.agent.core.RawNode
import com.group17.agent.core.Screen
import com.group17.agent.core.TreeParser
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The agent's eyes and hands on the phone (D18): reads the accessibility tree
 * of the app in front, performs gestures, sets text, launches apps — all through
 * public accessibility APIs, no root, no OS changes.
 *
 * It also owns the floating bubble ([BubbleController], an accessibility
 * overlay) that takes commands, shows progress and asks the user to approve
 * sensitive steps. Safety rules enforced here:
 *  - The agent never reads or acts on this app's own windows.
 *  - No agent gesture may land on the bubble's approval card, so an agent tap
 *    can never press "Approve": only the user's finger can (D15, D28). Other
 *    gestures that hit the run pill pass through it to the app underneath.
 */
class AgentService : AccessibilityService(), Device {

    companion object {
        /** Time for the window manager to apply pass-through before a gesture. */
        private const val PASS_THROUGH_SETTLE_MS = 80L
        @Volatile var instance: AgentService? = null
            private set
        val isRunning get() = instance != null
        private val _connected = kotlinx.coroutines.flow.MutableStateFlow(false)
        /** Observable form of [isRunning], so screens update when the service (re)connects. */
        val connected: kotlinx.coroutines.flow.StateFlow<Boolean> get() = _connected
    }

    private val main = Handler(Looper.getMainLooper())
    private var appsCache: List<AppEntry>? = null
    @Volatile private var bubble: BubbleController? = null
    private var scope: CoroutineScope? = null

    override fun onServiceConnected() {
        instance = this
        _connected.value = true
        Speaker.attach(this)
        val b = BubbleController(this).also { bubble = it }
        b.sync()
        scope = MainScope().also { s ->
            s.launch { AgentUiController.state.collect { b.onState(it) } }
        }
    }

    /** The app came to the front: re-read bubble settings and undo a long-press hide. */
    fun refreshBubble() = main.post { bubble?.appOpened() }

    /** The assist gesture (D31): show the bubble and start listening. False if there is no bubble. */
    fun summonBubble(): Boolean {
        val b = bubble ?: return false
        main.post { b.summon() }
        return true
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        _connected.value = false
        scope?.cancel(); scope = null
        main.post { bubble?.destroy(); bubble = null }
        return super.onUnbind(intent)
    }

    // ------------------------------------------------------------ perception

    private fun screenSize(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val m = DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
            m.widthPixels to m.heightPixels
        }
    }

    /** Root of the app window the user sees — never ours, never the overlay. */
    private fun appRoot(): AccessibilityNodeInfo? {
        val candidates = windows
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedByDescending { it.isActive || it.isFocused }
        for (w in candidates) {
            val r = w.root ?: continue
            if (r.packageName?.toString() != packageName) return r
        }
        return rootInActiveWindow?.takeIf { it.packageName?.toString() != packageName }
    }

    override fun snapshot(): Screen? {
        val root = appRoot() ?: return null
        val (w, h) = screenSize()
        var budget = 3000                      // a pathological tree must not hang us
        fun raw(n: AccessibilityNodeInfo, depth: Int): RawNode {
            val r = Rect().also { n.getBoundsInScreen(it) }
            val kids = mutableListOf<RawNode>()
            if (depth < 60) for (i in 0 until n.childCount) {
                if (--budget <= 0) break
                n.getChild(i)?.let { kids += raw(it, depth + 1) }
            }
            return RawNode(
                cls = n.className?.toString() ?: "", text = n.text?.toString() ?: "",
                desc = n.contentDescription?.toString() ?: "",
                packageName = n.packageName?.toString() ?: "",
                bounds = Bounds(r.left, r.top, r.right, r.bottom),
                clickable = n.isClickable, longClickable = n.isLongClickable,
                checkable = n.isCheckable, checked = n.isChecked, enabled = n.isEnabled,
                editable = n.isEditable, password = n.isPassword, visible = n.isVisibleToUser,
                children = kids,
            )
        }
        return TreeParser.parse(raw(root, 0), w, h)
    }

    // --------------------------------------------------------------- actions

    override fun perform(action: Action): Boolean = when (action) {
        is Action.Tap -> gesture(action.x, action.y, action.x, action.y, 60)
        is Action.LongPress -> gesture(action.x, action.y, action.x, action.y, 800)
        is Action.Swipe -> gesture(action.x1, action.y1, action.x2, action.y2, action.ms)
        is Action.TypeText -> typeText(action)
        is Action.Enter -> enter()
        is Action.Back -> performGlobalAction(GLOBAL_ACTION_BACK)
        is Action.Launch -> launch(action.packageName)
        is Action.Wait -> { sleep(action.ms); true }
    }

    private fun gesture(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long): Boolean {
        // Never act on a locked phone (the bubble also stops the run on lock).
        if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return false
        val b = bubble
        val rect = b?.bounds ?: Rect()
        val hits = rect.contains(x1, y1) || rect.contains(x2, y2)
        if (!hits) return dispatch(x1, y1, x2, y2, ms)
        // Never let the agent touch the approval card: an injected tap would clear
        // the confirmation gate without the user. (The agent thread is blocked
        // while approval is pending, so this is a second line of defence.)
        if (b == null || b.blocksAgent) return false
        // Otherwise let this one gesture through the bubble to the app underneath.
        onMain { b.setPassThrough(true) }
        sleep(PASS_THROUGH_SETTLE_MS)
        try { return dispatch(x1, y1, x2, y2, ms) } finally { onMain { b.setPassThrough(false) } }
    }

    /** Run [f] on the main thread and wait for it (agent thread only). */
    private fun onMain(f: () -> Unit) {
        val latch = CountDownLatch(1)
        main.post { try { f() } finally { latch.countDown() } }
        latch.await(1, TimeUnit.SECONDS)
    }

    private fun dispatch(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long): Boolean {
        val path = Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0, ms.coerceAtLeast(1))
        val done = CountDownLatch(1)
        var ok = false
        val sent = dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(),
            object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { ok = true; done.countDown() }
                override fun onCancelled(g: GestureDescription?) { done.countDown() }
            }, main)
        if (!sent) return false
        done.await(ms + 3000, TimeUnit.MILLISECONDS)
        return ok
    }

    private fun focusedField(x: Int, y: Int): AccessibilityNodeInfo? {
        val root = appRoot() ?: return null
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }?.let { return it }
        var best: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo) {
            val r = Rect().also { n.getBoundsInScreen(it) }
            if (n.isEditable && r.contains(x, y)) best = n
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it) }
        }
        walk(root)
        return best
    }

    private fun typeText(a: Action.TypeText): Boolean {
        val field = focusedField(a.x, a.y) ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, a.text)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun enter(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val field = appRoot()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        return field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    private fun launch(pkg: String): Boolean {
        if (pkg == packageName) return false
        val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try { startActivity(intent); true } catch (e: Exception) { false }
    }

    override fun launchableApps(): List<AppEntry> {
        appsCache?.let { return it }
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(intent, 0)
            .map { AppEntry(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
            .filter { it.packageName != packageName }
            .distinctBy { it.packageName }
        appsCache = apps
        return apps
    }

    override fun waitForPackage(pkg: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (appRoot()?.packageName?.toString() == pkg) return true
            sleep(250)
        }
        return false
    }

    override fun goHome() { performGlobalAction(GLOBAL_ACTION_HOME) }
    override fun sleep(ms: Long) { Thread.sleep(ms) }

    // -------------------------------------------------------------- approval

    /**
     * Ask the user to approve a sensitive step; blocks the calling (agent)
     * thread until they tap Approve or Deny on the bubble. Unanswered within
     * five minutes, or if the bubble can't be shown, counts as denied.
     */
    fun askApproval(question: String): Boolean {
        val latch = CountDownLatch(1)
        val answer = java.util.concurrent.atomic.AtomicBoolean(false)
        main.post {
            val b = bubble
            if (b == null) { latch.countDown(); return@post }
            b.requestApproval(question) { ok -> answer.set(ok); latch.countDown() }
        }
        if (!latch.await(5, TimeUnit.MINUTES)) {
            main.post { bubble?.cancelApproval() }
            return false
        }
        return answer.get()
    }
}
