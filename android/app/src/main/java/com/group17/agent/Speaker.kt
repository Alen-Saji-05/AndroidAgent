package com.group17.agent

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.group17.agent.ui.AgentUiController
import com.group17.agent.ui.BubbleState
import com.group17.agent.ui.Replies
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/**
 * Talks back (D33): speaks a short reply when a run starts, needs approval, or
 * ends, using the phone's own text-to-speech engine. It watches
 * [AgentUiController.state], so on-phone and PC-mode runs both speak, from the
 * bubble or the home screen. The words come from [Replies].
 *
 * Output only: it never listens, and speech is cut off the moment the mic opens
 * so the recogniser does not hear the agent. Off with Settings.speakReplies.
 */
object Speaker {

    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    private var pending: String? = null
    private var settings: Settings? = null
    private var audio: AudioManager? = null
    @Volatile private var focus: AudioFocusRequest? = null

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** Start watching the UI state. Idempotent; call from the main thread. */
    fun attach(context: Context) {
        if (tts != null) return
        val app = context.applicationContext
        settings = Settings(app)
        audio = app.getSystemService(AudioManager::class.java)
        tts = TextToSpeech(app) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                tts?.setAudioAttributes(attrs)
                tts?.setOnUtteranceProgressListener(progress)
                pending?.let(::speak)
            }
            pending = null
        }
        MainScope().launch {
            var prev = AgentUiController.state.value
            AgentUiController.state.collect { next -> onChange(prev, next); prev = next }
        }
    }

    private fun onChange(prev: BubbleState, next: BubbleState) {
        if (Replies.hushFor(next)) return stop()
        Replies.forChange(prev, next)?.let(::say)
    }

    /** Say [line] now, unless talking back is off. Main thread. */
    fun say(line: String) {
        if (settings?.speakReplies == false) return
        if (ready) speak(line) else pending = line
    }

    fun stop() {
        pending = null
        tts?.stop()
        releaseFocus()
    }

    private fun speak(line: String) {
        val t = tts ?: return
        // Duck music while speaking. Speak anyway if focus is refused (a call).
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).build()
        if (audio?.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focus = req
        // QUEUE_FLUSH: a newer reply replaces an older one still being spoken.
        t.speak(line, TextToSpeech.QUEUE_FLUSH, null, "reply")
    }

    private fun releaseFocus() {
        focus?.let { audio?.abandonAudioFocusRequest(it) }
        focus = null
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(id: String?) {}
        override fun onDone(id: String?) = releaseFocus()
        @Deprecated("Deprecated in Java")
        override fun onError(id: String?) = releaseFocus()
    }
}
