package com.group17.agent

import android.os.Build
import android.content.pm.PackageManager
import android.Manifest
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.group17.agent.ui.home.HomeActions
import com.group17.agent.ui.home.HomeScreen
import com.group17.agent.ui.home.MainViewModel
import com.group17.agent.ui.theme.AgentTheme

/**
 * The agent app's home screen: setup, speak or type a command, watch the run.
 *
 * Speech recognition runs ON THE PHONE (on-device recogniser where available).
 * The transcript is editable and nothing runs until Send, so a misheard command
 * never runs on its own (D23). Logic lives in [MainViewModel]; the UI is
 * Compose + Material 3 (ui/home).
 *
 * By default the whole agent runs on the phone (D28): AgentService reads the
 * screen and acts, sensitive steps are approved in the floating bubble. In PC
 * mode (Settings) the command goes to the Python harness instead, and approval
 * stays on the PC terminal.
 */
class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Speaker.attach(this)        // PC-mode runs talk back too, with no service on
        setContent {
            AgentTheme {
                val state by vm.state.collectAsStateWithLifecycle()
                val micPermission = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(), vm::onMicPermission,
                )
                // The wake word's notification (Android 13+). It runs without it,
                // but then the user can't see or stop it from the shade.
                val notifyPermission = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { vm.setWakeWord(true) }
                LifecycleResumeEffect(Unit) {
                    vm.refresh()
                    onPauseOrDispose {}
                }
                HomeScreen(
                    state = state,
                    actions = HomeActions(
                        onCommandChange = vm::onCommandChange,
                        onMic = vm::toggleListening,
                        onSend = { if (vm.send()) openAccessibilitySettings() },
                        onStop = vm::stop,
                        onSuggestion = vm::useSuggestion,
                        onCheckConnection = vm::checkConnection,
                        onOpenAccessibility = ::openAccessibilitySettings,
                        onRequestMic = { micPermission.launch(Manifest.permission.RECORD_AUDIO) },
                        onOpenSettings = { startActivity(Intent(this, SettingsActivity::class.java)) },
                        onBubbleToggle = vm::setBubbleEnabled,
                        onOpenAssistantSettings = ::openAssistantSettings,
                        onWakeWordToggle = { on ->
                            when {
                                !on -> vm.setWakeWord(false)
                                checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                                    PackageManager.PERMISSION_GRANTED ->
                                    micPermission.launch(Manifest.permission.RECORD_AUDIO)
                                Build.VERSION.SDK_INT >= 33 && checkSelfPermission(
                                    Manifest.permission.POST_NOTIFICATIONS,
                                ) != PackageManager.PERMISSION_GRANTED ->
                                    notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                else -> vm.setWakeWord(true)
                            }
                        },
                        onMessageShown = vm::messageShown,
                    ),
                )
            }
        }
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    /**
     * Android's digital-assistant picker (D31). The assistant role can't be
     * requested by an app: the user chooses it there. Phones differ in which
     * screen handles which intent, so try the specific one first.
     */
    private fun openAssistantSettings() {
        val tries = listOf(
            Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS),
            Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            Intent(android.provider.Settings.ACTION_SETTINGS),
        )
        for (i in tries) {
            if (runCatching { startActivity(i) }.isSuccess) return
        }
    }
}
