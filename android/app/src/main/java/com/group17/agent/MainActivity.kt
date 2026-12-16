package com.group17.agent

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
        setContent {
            AgentTheme {
                val state by vm.state.collectAsStateWithLifecycle()
                val micPermission = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(), vm::onMicPermission,
                )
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
                        onMessageShown = vm::messageShown,
                    ),
                )
            }
        }
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }
}
