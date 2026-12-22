package com.group17.agent.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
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
    val plannerProvider: String = "groq",
    val plannerGroqKey: String = "",
    val plannerGroqModel: String = "",
    val speakReplies: Boolean = true,
    val contactsEnabled: Boolean = false,
    val contactAliases: String = "",
    val rememberRuns: Boolean = false,
    val savedCount: Int = 0,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(initial: SettingsForm, onSave: (SettingsForm) -> Unit, onBack: () -> Unit,
                   onForgetRuns: () -> Unit = {}) {
    var geminiKey by rememberSaveable { mutableStateOf(initial.geminiKey) }
    var groqKey by rememberSaveable { mutableStateOf(initial.groqKey) }
    var geminiModel by rememberSaveable { mutableStateOf(initial.geminiModel) }
    var groqModel by rememberSaveable { mutableStateOf(initial.groqModel) }
    var llmVerifier by rememberSaveable { mutableStateOf(initial.llmVerifier) }
    var pcMode by rememberSaveable { mutableStateOf(initial.pcMode) }
    var plannerProvider by rememberSaveable { mutableStateOf(initial.plannerProvider) }
    var plannerGroqKey by rememberSaveable { mutableStateOf(initial.plannerGroqKey) }
    var plannerGroqModel by rememberSaveable { mutableStateOf(initial.plannerGroqModel) }
    var speakReplies by rememberSaveable { mutableStateOf(initial.speakReplies) }
    var contactsEnabled by rememberSaveable { mutableStateOf(initial.contactsEnabled) }
    var contactAliases by rememberSaveable { mutableStateOf(initial.contactAliases) }
    var rememberRuns by rememberSaveable { mutableStateOf(initial.rememberRuns) }
    var savedCount by rememberSaveable { mutableStateOf(initial.savedCount) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Contacts are only read after the user turns this on AND grants the permission.
    val contactsPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        contactsEnabled = granted
        if (!granted) scope.launch { snackbar.showSnackbar("Contacts permission was not granted") }
    }

    fun save() {
        onSave(SettingsForm(geminiKey, groqKey, geminiModel, groqModel, llmVerifier, pcMode,
            plannerProvider, plannerGroqKey, plannerGroqModel, speakReplies,
            contactsEnabled, contactAliases, rememberRuns))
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
                else "The whole agent runs on this phone. Sensitive steps are approved in the bubble.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Section("Voice")
            ListItem(
                headlineContent = { Text("Talk back") },
                supportingContent = { Text("Say \"On it\", ask for approval and say when it's done. Approvals are still a tap.") },
                trailingContent = { Switch(checked = speakReplies, onCheckedChange = { speakReplies = it }) },
            )

            if (!pcMode) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Section("Contacts")
                ListItem(
                    headlineContent = { Text("Use my contacts") },
                    supportingContent = {
                        Text("Lets \"call Mom\" or \"message Rahul\" find the right person. Matching " +
                            "happens on this phone: the AI models never see your contacts, only the " +
                            "one name you meant. Calls and messages always ask you first.")
                    },
                    trailingContent = {
                        Switch(checked = contactsEnabled, onCheckedChange = { on ->
                            when {
                                !on -> contactsEnabled = false
                                context.checkSelfPermission(Manifest.permission.READ_CONTACTS) ==
                                    PackageManager.PERMISSION_GRANTED -> contactsEnabled = true
                                else -> contactsPermission.launch(Manifest.permission.READ_CONTACTS)
                            }
                        })
                    },
                )
                if (contactsEnabled) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        OutlinedTextField(
                            value = contactAliases, onValueChange = { contactAliases = it },
                            label = { Text("Nicknames (optional)") },
                            placeholder = { Text("mom = Mother\nboss = Priya Nair") },
                            modifier = Modifier.fillMaxWidth(), minLines = 2,
                        )
                        Hint("One per line: a word you say = the contact's name. Only nicknames you " +
                            "write here are used; none are guessed.")
                    }
                }

                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Section("Memory")
                ListItem(
                    headlineContent = { Text("Remember how tasks were done") },
                    supportingContent = {
                        Text("After a task finishes, the steps that worked are kept on this phone. " +
                            "Asking the exact same thing again replays them without calling the AI, " +
                            "and only while each screen still looks the same. Sending, paying, " +
                            "calling and anything typed that you didn't say always go back to the " +
                            "normal flow and ask first.")
                    },
                    trailingContent = { Switch(checked = rememberRuns, onCheckedChange = { rememberRuns = it }) },
                )
                if (savedCount > 0) {
                    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("$savedCount saved", modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { onForgetRuns(); savedCount = 0 }) { Text("Forget all") }
                    }
                }

                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Section("Planner")
                val groqPlans = plannerProvider != "gemini"
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    SegmentedButton(
                        selected = groqPlans, onClick = { plannerProvider = "groq" },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                    ) { Text("Groq") }
                    SegmentedButton(
                        selected = !groqPlans, onClick = { plannerProvider = "gemini" },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                    ) { Text("Gemini") }
                }
                Column(
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (groqPlans) {
                        SecretField("Planner Groq API key (optional)", plannerGroqKey) { plannerGroqKey = it }
                        Hint("Blank = use the grounder's Groq key. Groq limits are per account and per " +
                            "model, so a key from a second Groq account (or another model) adds capacity; " +
                            "a second key on the same account does not.")
                        ModelField("Planner model", plannerGroqModel) { plannerGroqModel = it }
                    } else {
                        SecretField("Gemini API key", geminiKey) { geminiKey = it }
                        ModelField("Gemini model", geminiModel) { geminiModel = it }
                    }
                }
                Section("Grounder & verifier")
                Column(
                    Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SecretField("Groq API key", groqKey) { groqKey = it }
                    ModelField("Groq model", groqModel) { groqModel = it }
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
private fun ModelField(label: String, value: String, onChange: (String) -> Unit) = OutlinedTextField(
    value = value, onValueChange = onChange,
    label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
)

@Composable
private fun Hint(text: String) = Text(
    text, style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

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
    SettingsScreen(SettingsForm(geminiModel = "gemini-flash-lite-latest", groqModel = "openai/gpt-oss-120b",
        plannerGroqModel = "openai/gpt-oss-120b"), {}, {})
}

@Preview(name = "Settings · PC · dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun PreviewSettingsPc() = AgentTheme(darkTheme = true, dynamicColor = false) {
    SettingsScreen(SettingsForm(pcMode = true), {}, {})
}
