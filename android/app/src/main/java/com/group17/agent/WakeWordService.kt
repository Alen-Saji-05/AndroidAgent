package com.group17.agent

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.group17.agent.ui.AgentUiController
import com.group17.agent.ui.BubblePhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

/** What the wake word is doing, for the home screen. */
data class WakeStatus(val state: State, val detail: String = "") {
    enum class State { OFF, STARTING, LISTENING, PAUSED, ERROR }
}

/**
 * The optional "Hey Agent" wake word (D32), off by default.
 *
 * A foreground service of type microphone, with its notification, runs Vosk:
 * an offline speech recogniser, here restricted to a tiny grammar so it can
 * only hear "hey agent" (plus distractor words, so "hey" or "agent" alone
 * don't count). No account, and no audio leaves the phone; the only network
 * use is a one-off download of the small English model, checked against a
 * pinned SHA-256 before it is used.
 *
 * Hearing the wake word does exactly what the assist gesture does (D31): it
 * summons the bubble, listening. The command still waits for a tap of Run
 * (D23), so the wake word can never run anything by itself.
 *
 * It listens only when it is useful and safe to: the screen is on and the
 * phone unlocked, and no voice input or task is in progress. Before our own
 * speech recognition takes the mic, [releaseMic] lets go of it at once.
 *
 * Started only from the app while it is on screen (Android requires that for
 * a microphone service), so it does not restart itself after being killed;
 * opening the app starts it again if it is switched on.
 */
class WakeWordService : Service() {

    companion object {
        private const val TAG = "WakeWord"
        private const val CHANNEL = "wake_word"
        private const val NOTIFICATION_ID = 17
        private const val ACTION_STOP = "com.group17.agent.wakeword.STOP"
        const val DISPLAY_PHRASE = "Hey Agent"
        private const val PHRASE = "hey agent"
        /** Only these words exist for the recogniser; everything else is [unk]. */
        private val GRAMMAR = JSONArray(listOf(PHRASE, "hey", "agent", "a gent", "hey a", "[unk]")).toString()
        /** Every word of the phrase must be at least this sure. */
        private const val MIN_CONFIDENCE = 0.75
        private const val SAMPLE_RATE = 16000f
        /** After our own recogniser finishes, wait this long before taking the mic back. */
        private const val QUIET_MS = 1500L

        /** Vosk small English model (Apache-2.0), ~40 MB zipped, ~71 MB unpacked. */
        private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
        private const val MODEL_SHA256 = "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498"
        private const val MODEL_DIR = "vosk-model-small-en-us-0.15"

        private val _status = MutableStateFlow(WakeStatus(WakeStatus.State.OFF))
        val status: StateFlow<WakeStatus> = _status

        @Volatile private var instance: WakeWordService? = null

        fun start(context: Context) {
            context.startForegroundService(Intent(context, WakeWordService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WakeWordService::class.java))
        }

        /**
         * Our own speech recognition is about to use the mic: let go of it now.
         * Main thread. Taken back once the bubble or home screen is done.
         */
        fun releaseMic() { instance?.holdOff(QUIET_MS) }
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var scope: CoroutineScope? = null
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var speech: SpeechService? = null
    private var listening = false
    private var quietUntil = 0L
    private val evaluateTask = Runnable { evaluate() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Settings(this).wakeWordEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            fail("Allow the microphone first.")
            return START_NOT_STICKY
        }
        startInForeground()
        if (speech == null && _status.value.state != WakeStatus.State.STARTING) prepare()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        instance = null
        main.removeCallbacks(evaluateTask)
        scope?.cancel(); scope = null
        runCatching { unregisterReceiver(screenReceiver) }
        speech?.let { s -> runCatching { s.cancel() }; runCatching { s.shutdown() } }
        recognizer?.let { runCatching { it.close() } }
        model?.let { runCatching { it.close() } }
        speech = null; recognizer = null; model = null; listening = false
        worker.shutdownNow()
        if (_status.value.state != WakeStatus.State.ERROR) _status.value = WakeStatus(WakeStatus.State.OFF)
        super.onDestroy()
    }

    // ---------------------------------------------------------------- setup

    /** Get the model (download once), load it and build the recogniser, off the main thread. */
    private fun prepare() {
        _status.value = WakeStatus(WakeStatus.State.STARTING, "Setting up “$DISPLAY_PHRASE”…")
        worker.execute {
            try {
                val dir = ensureModel()
                starting("Loading the speech model…")
                val m = Model(dir.absolutePath)
                val r = Recognizer(m, SAMPLE_RATE, GRAMMAR).apply { setWords(true) }
                val s = SpeechService(r, SAMPLE_RATE)
                main.post {
                    if (instance !== this) {
                        runCatching { s.shutdown() }; runCatching { r.close() }; runCatching { m.close() }
                        return@post
                    }
                    model = m; recognizer = r; speech = s
                    watch()
                    evaluate()
                }
            } catch (e: Exception) {
                Log.w(TAG, "setup failed", e)
                main.post { fail(describe(e)) }
            }
        }
    }

    private fun starting(detail: String) { _status.value = WakeStatus(WakeStatus.State.STARTING, detail) }

    /** The unpacked model folder; downloads, verifies and unpacks it the first time. */
    private fun ensureModel(): File {
        val root = File(filesDir, "vosk")
        val dir = File(root, MODEL_DIR)
        val ready = File(root, "ready")
        if (ready.exists() && dir.isDirectory) return dir

        root.deleteRecursively(); root.mkdirs()
        val zip = File(cacheDir, "vosk-model.zip")
        try {
            download(zip)
            starting("Checking the speech model…")
            if (sha256(zip) != MODEL_SHA256) throw IOException("checksum mismatch")
            starting("Unpacking the speech model…")
            unzip(zip, root)
        } finally {
            zip.delete()
        }
        if (!dir.isDirectory) throw IOException("model folder missing after unpacking")
        ready.writeText(MODEL_SHA256)
        return dir
    }

    private fun download(to: File) {
        val conn = URL(MODEL_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000; conn.readTimeout = 30_000
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong
            var done = 0L; var lastPct = -1
            conn.inputStream.use { input ->
                to.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else -1
                        if (pct != lastPct) {
                            lastPct = pct
                            starting("Downloading the speech model (40 MB, once)… ${if (pct >= 0) "$pct%" else ""}")
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Unzip into [into], refusing any entry that would land outside it. */
    private fun unzip(zip: File, into: File) {
        val base = into.canonicalPath + File.separator
        ZipInputStream(zip.inputStream().buffered()).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                val out = File(into, e.name)
                if (!out.canonicalPath.startsWith(base)) throw IOException("bad entry ${e.name}")
                if (e.isDirectory) out.mkdirs()
                else { out.parentFile?.mkdirs(); out.outputStream().use { zin.copyTo(it) } }
            }
        }
    }

    /** Follow the run/input state and the screen, and re-decide whether to listen. */
    private fun watch() {
        scope = MainScope().also { s ->
            s.launch {
                AgentUiController.state.collect { st ->
                    if (micFree(st.phase)) holdOff(QUIET_MS) else evaluate()
                }
            }
        }
        registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        })
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = evaluate()
    }

    // --------------------------------------------------------------- listening

    /** The mic is free for the wake word: no voice input, no task. A confirm card or result is fine. */
    private fun micFree(phase: BubblePhase) =
        phase == BubblePhase.RESTING || phase == BubblePhase.CONFIRM || phase == BubblePhase.DONE

    /** Stop listening now and look again after [ms]. */
    private fun holdOff(ms: Long) {
        quietUntil = SystemClock.uptimeMillis() + ms
        evaluate()
        main.removeCallbacks(evaluateTask)
        main.postDelayed(evaluateTask, ms + 50)
    }

    /** Listen exactly when the phone is in use and the mic is free. */
    private fun evaluate() {
        val s = speech ?: return
        val power = getSystemService(PowerManager::class.java)
        val keyguard = getSystemService(KeyguardManager::class.java)
        val unlocked = power.isInteractive && !keyguard.isKeyguardLocked
        val free = micFree(AgentUiController.state.value.phase)
        val quiet = SystemClock.uptimeMillis() >= quietUntil
        val want = unlocked && free && quiet
        if (want && !listening) {
            recognizer?.reset()
            listening = s.startListening(listener)
        }
        if (!want && listening) {
            s.cancel()                         // stops recording; posts no final result
            listening = false
        }
        _status.value = when {
            listening -> WakeStatus(WakeStatus.State.LISTENING, "Listening for “$DISPLAY_PHRASE”")
            !unlocked -> WakeStatus(WakeStatus.State.PAUSED, "Paused while the phone is locked")
            else -> WakeStatus(WakeStatus.State.PAUSED, "Paused while the agent is busy")
        }
    }

    private val listener = object : RecognitionListener {
        override fun onPartialResult(hypothesis: String?) {}
        override fun onResult(hypothesis: String?) { if (heard(hypothesis)) onWake() }
        override fun onFinalResult(hypothesis: String?) {}
        override fun onTimeout() {}
        override fun onError(exception: Exception?) {
            Log.w(TAG, "recogniser error", exception)
            // Usually the mic was taken by another app; try again shortly.
            listening = false
            holdOff(5_000)
        }
    }

    /** The utterance was exactly the phrase, every word confidently. */
    private fun heard(json: String?): Boolean {
        val o = runCatching { JSONObject(json ?: return false) }.getOrNull() ?: return false
        if (o.optString("text") != PHRASE) return false
        val words = o.optJSONArray("result") ?: return false
        return (0 until words.length()).all { words.getJSONObject(it).optDouble("conf", 0.0) >= MIN_CONFIDENCE }
    }

    /** "Hey Agent" was heard: summon the bubble, exactly like the assist gesture (D31). */
    private fun onWake() {
        if (!listening) return
        holdOff(QUIET_MS)                        // free the mic for the bubble's recogniser
        if (Settings(this).pcMode) return        // PC mode has no bubble
        AgentService.instance?.summonBubble()
    }

    private fun fail(message: String) {
        Log.w(TAG, message)
        _status.value = WakeStatus(WakeStatus.State.ERROR, message)
        stopSelf()
    }

    private fun describe(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            m.contains("checksum") -> "The speech model download was damaged. Turn it on again to retry."
            e is java.net.UnknownHostException || e is java.net.SocketTimeoutException || m.startsWith("HTTP") ->
                "Downloading the speech model needs the internet once. Check the connection and try again."
            m.contains("recorder", ignoreCase = true) -> "The microphone is in use by another app. Try again."
            else -> "Wake word error: ${m.take(160)}"
        }
    }

    // ------------------------------------------------------------ notification

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Wake word", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while Agent listens for “$DISPLAY_PHRASE”"
                setShowBadge(false)
            },
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("Say “$DISPLAY_PHRASE”")
            .setContentText("Listening on the phone while it's unlocked")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Turn off", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 30) {           // the microphone type exists from Android 11
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }
}
