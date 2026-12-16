package com.group17.agent

import android.content.Context

/**
 * App settings. API keys live in this app's private storage, readable only by
 * this app (and not included in backups: allowBackup=false). That is enough for
 * a prototype on your own phone; a product would use the Android Keystore.
 */
class Settings(context: Context) {
    private val p = context.getSharedPreferences("agent", Context.MODE_PRIVATE)

    var geminiKey: String
        get() = p.getString("gemini_key", "") ?: ""
        set(v) = p.edit().putString("gemini_key", v.trim()).apply()
    var groqKey: String
        get() = p.getString("groq_key", "") ?: ""
        set(v) = p.edit().putString("groq_key", v.trim()).apply()
    var geminiModel: String
        get() = p.getString("gemini_model", "gemini-flash-lite-latest") ?: "gemini-flash-lite-latest"
        set(v) = p.edit().putString("gemini_model", v.trim().ifBlank { "gemini-flash-lite-latest" }).apply()
    var groqModel: String
        get() = p.getString("groq_model", "openai/gpt-oss-120b") ?: "openai/gpt-oss-120b"
        set(v) = p.edit().putString("groq_model", v.trim().ifBlank { "openai/gpt-oss-120b" }).apply()
    /** Keep the resting orb on screen over other apps. Off (default): the bubble
     *  appears only when called (assist gesture, "Hey Agent") and during a task. */
    var bubbleEnabled: Boolean
        get() = p.getBoolean("bubble_enabled", false)
        set(v) = p.edit().putBoolean("bubble_enabled", v).apply()

    /** Listen for "Hey Agent" while the phone is unlocked (D32). Off by default. */
    var wakeWordEnabled: Boolean
        get() = p.getBoolean("wake_word_enabled", false)
        set(v) = p.edit().putBoolean("wake_word_enabled", v).apply()

    var llmVerifier: Boolean
        get() = p.getBoolean("llm_verifier", true)
        set(v) = p.edit().putBoolean("llm_verifier", v).apply()
    /** Dev harness: send commands to the PC agent (executor.server) instead. */
    var pcMode: Boolean
        get() = p.getBoolean("pc_mode", false)
        set(v) = p.edit().putBoolean("pc_mode", v).apply()
}
