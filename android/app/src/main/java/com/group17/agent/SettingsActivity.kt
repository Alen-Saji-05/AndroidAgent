package com.group17.agent

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.group17.agent.ui.settings.SettingsForm
import com.group17.agent.ui.settings.SettingsScreen
import com.group17.agent.ui.theme.AgentTheme

/** API keys, models, and the PC-harness switch (UI: ui/settings). */
class SettingsActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val s = Settings(this)
        val initial = SettingsForm(
            geminiKey = s.geminiKey, groqKey = s.groqKey,
            geminiModel = s.geminiModel, groqModel = s.groqModel,
            llmVerifier = s.llmVerifier, pcMode = s.pcMode,
            plannerProvider = s.plannerProvider, plannerGroqKey = s.plannerGroqKey,
            plannerGroqModel = s.plannerGroqModel, speakReplies = s.speakReplies,
            // On only if the permission is still granted (the user can revoke it in system settings).
            contactsEnabled = s.contactsEnabled && ContactsRepository.granted(this),
            contactAliases = s.contactAliases,
            rememberRuns = s.rememberRuns,
            savedCount = WalkthroughFiles.store(this).count(),
        )
        setContent {
            AgentTheme {
                SettingsScreen(
                    initial = initial,
                    onSave = { f ->
                        s.geminiKey = f.geminiKey; s.groqKey = f.groqKey
                        s.geminiModel = f.geminiModel; s.groqModel = f.groqModel
                        s.llmVerifier = f.llmVerifier; s.pcMode = f.pcMode
                        s.plannerProvider = f.plannerProvider; s.plannerGroqKey = f.plannerGroqKey
                        s.plannerGroqModel = f.plannerGroqModel
                        s.speakReplies = f.speakReplies
                        s.contactsEnabled = f.contactsEnabled; s.contactAliases = f.contactAliases
                        s.rememberRuns = f.rememberRuns
                    },
                    onBack = ::finish,
                    onForgetRuns = { WalkthroughFiles.store(this).clear() },
                )
            }
        }
    }
}
