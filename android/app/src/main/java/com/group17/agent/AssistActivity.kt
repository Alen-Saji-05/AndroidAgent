package com.group17.agent

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle

/**
 * The assist entry point (D31). When the user picks Agent as the phone's
 * digital assistant, Android starts this on the assist gesture: long-press
 * power, swipe up from a bottom corner, or long-press home, depending on the
 * phone. It summons the bubble over whatever app is open and finishes at once
 * (no window of its own), so the agent works on the app the user was in.
 *
 * Summoning only listens: the heard command still waits on the confirm card
 * for a tap of Run (voice is input, never approval: D23). Nothing happens on
 * the lock screen; the user unlocks first. PC mode, or the accessibility
 * service being off, opens the app instead.
 */
class AssistActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val locked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        if (!locked) {
            val service = AgentService.instance
            val summoned = service != null && !Settings(this).pcMode && service.summonBubble()
            if (!summoned) {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                )
            }
        }
        finish()
    }
}
