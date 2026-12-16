package com.group17.agent.ui.settings

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.group17.agent.ui.theme.AgentTheme
import kotlinx.coroutines.launch

/** The editable settings, mirrored from [com.group17.agent.Settings]. */
data class SettingsForm(
    val geminiKey: String = "",
    val groqKey: String = "",
    val geminiModel: String = "",
    val groqModel: String = "",
    val llmVerifier: Boolean = true,
    val pcMode: Boolean = false,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(initial: SettingsForm, onSave: (SettingsForm) -> Unit, onBack: () -> Unit) {
    var geminiKey by rememberSaveable { mutableStateOf(initial.geminiKey) }
    var groqKey by rememberSaveable { mutableStateOf(initial.groqKey) }
    var geminiModel by rememberSaveable { mutableStateOf(initial.geminiModel) }
    var groqModel by rememberSaveable { mutableStateOf(initial.groqModel) }
    var llmVerifier by rememberSaveable { mutableStateOf(initial.llmVerifier) }
    var pcMode by rememberSaveable { mutableStateOf(initial.pcMode) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun save() {
        onSave(SettingsForm(geminiKey, groqKey, geminiModel, groqModel, llmVerifier, pcMode))
        scope.launch { snackbar.showSnackbar("Settings saved") }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = { TextButton(onClick = ::save) { Text("Save") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.padding(padding).imePadding().verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            Section("Mode")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                SegmentedButton(
                    selected = !pcMode, onClick = { pcMode = false },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                    icon = { SegmentedButtonDefaults.Icon(!pcMode) { Icon(Icons.Rounded.PhoneAndroid, null) } },
                ) { Text("On this phone") }
                SegmentedButton(
                    selected = pcMode, onClick = { pcMode = true },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                    icon = { SegmentedButtonDefaults.Icon(pcMode) { Icon(Icons.Rounded.Computer, null) } },
                ) { Text("PC agent") }
            }
            Text(
                if (pcMode) "Commands go to the PC agent (dev harness). Sensitive steps are approved on the PC."
                else "The whole agent runs on this phone. Sensitive steps are approved in its floating panel.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )

            if (!pcMode) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Section("Models & keys")
                Column(
                    Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SecretField("Gemini API key (planner)", geminiKey) { geminiKey = it }
                    SecretField("Groq API key (grounder + verifier)", groqKey) { groqKey = it }
                    OutlinedTextField(
                        value = geminiModel, onValueChange = { geminiModel = it },
                        label = { Text("Gemini model") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = groqModel, onValueChange = { groqModel = it },
                        label = { Text("Groq model") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                }
                ListItem(
                    headlineContent = { Text("Model-based verifier") },
                    supportingContent = { Text("Off = rules only, fewer model calls") },
                    trailingContent = { Switch(checked = llmVerifier, onCheckedChange = { llmVerifier = it }) },
                )
                Text(
                    "Keys are stored only in this app's private storage. Screen text from the app being " +
                        "controlled is sent to these model providers to decide each step.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            } else {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Section("PC connection")
                ListItem(
                    headlineContent = { Text("Tunnelled over ADB") },
                    supportingContent = {
                        Text(
                            "The app talks to localhost:8765, forwarded to the PC with " +
                                "adb reverse tcp:8765 tcp:8765. Start the agent on the PC with " +
                                "python -m executor.server.",
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
    )
}

@Composable
private fun SecretField(label: String, value: String, onChange: (String) -> Unit) {
    var shown by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value = value, onValueChange = onChange,
        label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrect = false),
        trailingIcon = {
            IconButton(onClick = { shown = !shown }) {
                Icon(
                    if (shown) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = if (shown) "Hide $label" else "Show $label",
                )
            }
        },
    )
}

@Preview(name = "Settings · light", showBackground = true)
@Composable
private fun PreviewSettings() = AgentTheme(dynamicColor = false) {
    SettingsScreen(SettingsForm(geminiModel = "gemini-flash-lite-latest", groqModel = "openai/gpt-oss-120b"), {}, {})
}

@Preview(name = "Settings · PC · dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun PreviewSettingsPc() = AgentTheme(darkTheme = true, dynamicColor = false) {
    SettingsScreen(SettingsForm(pcMode = true), {}, {})
}
