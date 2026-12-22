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
    /** Which provider plans: "groq" (default, fast) or "gemini". */
    var plannerProvider: String
        get() = p.getString("planner_provider", "groq") ?: "groq"
        set(v) = p.edit().putString("planner_provider", if (v == "gemini") "gemini" else "groq").apply()
    /** Separate Groq key for the planner, so planner calls are not counted against
     *  the grounder/verifier key. Blank = use the main Groq key. Note Groq rate
     *  limits are per account and per model: a second key only adds capacity if
     *  it comes from another account (or the planner uses another model). */
    var plannerGroqKey: String
        get() = p.getString("planner_groq_key", "") ?: ""
        set(v) = p.edit().putString("planner_groq_key", v.trim()).apply()
    var plannerGroqModel: String
        get() = p.getString("planner_groq_model", "openai/gpt-oss-120b") ?: "openai/gpt-oss-120b"
        set(v) = p.edit().putString("planner_groq_model", v.trim().ifBlank { "openai/gpt-oss-120b" }).apply()

    /** The key the planner will actually use. */
    val effectivePlannerGroqKey get() = plannerGroqKey.ifBlank { groqKey }

    /** What is missing before a run can start on the phone, or null. */
    fun missingKeys(): String? = when {
        groqKey.isBlank() -> "Add your Groq API key in Settings."
        plannerProvider == "gemini" && geminiKey.isBlank() -> "Add your Gemini API key in Settings, or plan with Groq."
        else -> null
    }

    /** Keep the resting orb on screen over other apps. Off (default): the bubble
     *  appears only when called (assist gesture, "Hey Agent") and during a task. */
    var bubbleEnabled: Boolean
        get() = p.getBoolean("bubble_enabled", false)
        set(v) = p.edit().putBoolean("bubble_enabled", v).apply()

    /** Listen for "Hey Agent" while the phone is unlocked (D32). Off by default. */
    var wakeWordEnabled: Boolean
        get() = p.getBoolean("wake_word_enabled", false)
        set(v) = p.edit().putBoolean("wake_word_enabled", v).apply()

    /** Speak short replies out loud: "On it", approvals, "Done" (D33). On by default. */
    var speakReplies: Boolean
        get() = p.getBoolean("speak_replies", true)
        set(v) = p.edit().putBoolean("speak_replies", v).apply()

    /** Match people named in a command ("call Mom") against the phone's contacts, on the
     *  phone (D34). Off by default; needs the READ_CONTACTS permission. */
    var contactsEnabled: Boolean
        get() = p.getBoolean("contacts_enabled", false)
        set(v) = p.edit().putBoolean("contacts_enabled", v).apply()
    /** The user's own nicknames, one "word = Contact Name" per line. */
    var contactAliases: String
        get() = p.getString("contact_aliases", "") ?: ""
        set(v) = p.edit().putString("contact_aliases", v).apply()

    /** Remember how a finished task was done and replay it, without the models, when the same
     *  command is given again (D35). Off by default; viewable count and erasable in Settings. */
    var rememberRuns: Boolean
        get() = p.getBoolean("remember_runs", false)
        set(v) = p.edit().putBoolean("remember_runs", v).apply()

    var llmVerifier: Boolean
        get() = p.getBoolean("llm_verifier", true)
        set(v) = p.edit().putBoolean("llm_verifier", v).apply()
    /** Dev harness: send commands to the PC agent (executor.server) instead. */
    var pcMode: Boolean
        get() = p.getBoolean("pc_mode", false)
        set(v) = p.edit().putBoolean("pc_mode", v).apply()
}
