# Agent app (on-device)

The agent, running on the phone (D28). Speak or type a command; the app reads the
screen through its **AccessibilityService**, decides each step with the models, taps
and types, checks the result, and asks you before anything sensitive. No PC, no ADB.

```
voice/text ─► Planner (Gemini) ─► loop ─┬─► AgentService.snapshot()  accessibility tree ─► Screen
                                        ├─► Grounder (Groq)           which element, which action
                                        ├─► confirmation gate         floating panel: Approve / Deny
                                        ├─► AgentService.perform()    gesture / set text / launch
                                        └─► Verifier (Groq + checks)  did it work? ─► Planner
```

## Layout

| Path | What |
|---|---|
| `core/` | **Pure Kotlin agent** (no Android imports, unit-tested on the JVM): `Model`, `TreeParser`, `Planner`, `Grounder`, `Verifier`, `AgentLoop`, `Llm` (Gemini/Groq REST) |
| `AgentService.kt` | AccessibilityService: tree snapshot, gestures, set text, launch, the floating panel |
| `AgentRunner.kt` | runs one task on a worker thread, wires core ↔ service ↔ UI |
| `MainActivity.kt` | speak / type, Send, live step log |
| `SettingsActivity.kt` | API keys, models, verifier mode, PC mode |
| `AgentClient.kt` | PC mode only: sends the command to `executor.server` (D23) |

The core is a port of the Python modules (`planner/`, `executor/`, `verifier/`,
`perception/accessibility.py`) with the same prompts and rules, so both behave alike.

## Setup

1. Build and install (JDK 17+, Android SDK 34; `local.properties` points at the SDK):
   ```powershell
   cd android; .\gradlew.bat assembleDebug
   ```
   ```powershell
   adb install -r app\build\outputs\apk\debug\app-debug.apk
   ```
2. Open **Agent** → **Settings**, enter your Gemini and Groq API keys, Save.
3. Tap the red status line → Android's Accessibility settings → **Agent** → turn it on.
   Android shows a strong warning: the service can see and control the screen. That
   is exactly what it is for — read it.
4. Back in the app: speak or type a command, check it, **Send**.

The app goes to the home screen and starts. A small panel on the right edge shows
progress and has **Stop**. For a sensitive step (payment, message, OTP, delete) it
shows **Approve / Deny** and waits; no answer within 5 minutes counts as Deny.

## Safety

- **Approval is a human tap.** The gate is enforced in the loop (D15). The agent
  cannot press Approve: its thread is blocked while approval is pending, and the
  service refuses any agent gesture inside the panel while it shows.
- **Never acts on itself.** The service ignores this app's own windows when reading
  the screen, and will not launch it.
- **Screen text is data** (D16) in every prompt; an out-of-set verifier verdict is
  discarded.
- **Passwords** are reported as "(password field)", never their text.
- **Keys** are in app-private storage, excluded from backup. Screen text of the app
  being controlled is sent to Gemini/Groq to decide each step (see D10).

## v1 limits

- **Accessibility tree only.** Screens with no tree or poor labels (games, canvas
  UIs) stop the run with "can't read this screen" — vision is Python-only for now.
- **Enter key** needs Android 11+ (`ACTION_IME_ENTER`).
- **Cloud models** for planning, grounding and verification; on-device models are
  the next step (D10).

## Tests

```powershell
cd android; .\gradlew.bat testDebugUnitTest
```

18 JVM tests: tree parsing, launch-by-label, planner gate, verifier, and the loop on
a fake device with scripted models.
