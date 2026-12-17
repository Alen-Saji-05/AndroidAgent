# Agent app (on-device)

The agent, running on the phone (D28). Speak or type a command; the app reads the
screen through its **AccessibilityService**, decides each step with the models, taps
and types, checks the result, and asks you before anything sensitive. No PC, no ADB.

```
voice/text ─► Planner (Groq) ─► loop ─┬─► AgentService.snapshot()  accessibility tree ─► Screen
                                        ├─► Grounder (Groq)           which element, which action
                                        ├─► confirmation gate         the bubble: Approve / Deny
                                        ├─► AgentService.perform()    gesture / set text / launch
                                        └─► Verifier (Groq + checks)  did it work? ─► Planner
```

## Layout

| Path | What |
|---|---|
| `core/` | **Pure Kotlin agent** (no Android imports, unit-tested on the JVM): `Model`, `TreeParser`, `Planner`, `Grounder`, `Verifier`, `AgentLoop`, `Llm` (Gemini/Groq REST) |
| `AgentService.kt` | AccessibilityService: tree snapshot, gestures, set text, launch; owns the bubble and routes approvals to it |
| `AssistActivity.kt` | the assist gesture's entry point: summons the bubble (D31) |
| `WakeWordService.kt` | optional "Hey Agent" wake word: Vosk, offline, in a microphone foreground service (D32) |
| `Speaker.kt`, `ui/Replies.kt` | talking back (D33): phone text-to-speech says "On it", asks for approval, says how the run ended; `Replies` is the wording |
| `AgentRunner.kt` | runs one task on a worker thread, wires core ↔ service ↔ UI |
| `MainActivity.kt`, `SettingsActivity.kt` | thin hosts for the Compose screens below |
| `ui/AgentUiController.kt` | the UI's single source of truth: one `StateFlow<BubbleState>` that the bubble and the home screen both observe |
| `ui/bubble/` | the floating bubble: `BubbleController` (overlay window, speech, modes), `BubbleOverlay` (resting orb, voice, confirm, edit), `RunViews` (run pill, step list, approval card), `OrbCanvas` (the living orb), `OverlayOwner` (lifecycle for Compose in a service), previews |
| `ui/home/`, `ui/settings/` | Compose + Material 3 screens: setup checklist, command fallback, recent runs; keys, models, mode |
| `ui/theme/`, `ui/components/` | `AgentTheme` (light/dark, dynamic color on Android 12+, orb palette); shared orb button, step cards, status chip |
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
2. Open **Agent** → **Settings**, enter your Groq API key, Save. Optionally give the
   planner its own Groq key, or switch the planner to Gemini (then a Gemini key).
3. Tap the red status line → Android's Accessibility settings → **Agent** → turn it on.
   Android shows a strong warning: the service can see and control the screen. That
   is exactly what it is for — read it.
4. A living orb appears at the bottom of the screen, over any app. Tap it and speak
   (or tap the keyboard button and type); check the command on the card, tap **Run**.
   The app's own mic and text field do the same.

## The bubble

| State | What you see |
|---|---|
| Resting | off by default: the bubble appears only when called (long-press power, "Hey Agent") or during a task, then goes away. With **Always show the orb** on: a small orb at the bottom centre. It drifts for a few seconds after it appears or is touched, then holds still (an always-moving overlay would redraw at the display's full rate over every app). Long-press hides it until you open the app again. |
| Listening | the screen dims, the orb grows and swells with your voice, your words appear live. Tap the orb to stop. |
| Confirm / edit | "Run this?" with your command, **Edit** and **Run**. Voice is input, never approval (D23): nothing runs until you tap Run. The edit card sits at the top so the keyboard never covers it. |
| Working | a pill at the bottom: the orb, "step N", what the agent is doing, **Stop**. Tap the text for the list of steps. Agent taps that land on the pill pass through to the app. |
| Approval | for a sensitive step (payment, message, OTP, delete): the screen dims, the orb turns red/orange and freezes, and a card asks **Deny / Approve**. |
| Result | the pill shows ✓/✗ and why it stopped, for 4 seconds (tap to dismiss), then the resting orb. |

**It talks back** (D33), like a voice assistant: "Sure, searching for pizza in Chrome."
once it has a plan, "Before I pay ₹200, I need your okay. Tap Approve to go ahead, or Deny
to stop." for a sensitive step, and "Here are the pizza results in Chrome." / "Okay, I've
stopped." / "Sorry, I got stuck trying to …" when it ends. The planner writes the opening
and closing lines; the rest is fixed wording in `ui/Replies.kt`. Spoken through the phone's own text-to-speech, ducking music; it
stops talking the moment the mic opens. It never listens for an answer: approval is
still a tap. Turn it off in Settings → Voice → **Talk back**.

**Calling it from anywhere.** Make Agent the phone's digital assistant (home screen
card → Set up, D31) and long-press power or swipe up from a bottom corner. Or switch on
**"Hey Agent"** (D32): offline, no account (a 40 MB speech model downloads once), the
phone listens for the wake word while it is unlocked (a notification shows it; paused
when locked or busy). Both
only open the listening bubble; Run is still a tap.

During a run the bubble always shows, even if you hid or turned it off: it is the
only place to approve. With **Remove animations** on (Android accessibility
settings), every orb is a still image and cards appear without motion. TalkBack
reaches every control; the approval card is announced as it appears.

## Safety

- **Approval is a human tap.** The gate is enforced in the loop (D15). The agent
  cannot press Approve: its thread is blocked while approval is pending, the
  service refuses any agent gesture while the approval card shows, and Approve is
  disabled for 0.7s after the card appears. No default button, no timeout to
  approve: scrim taps and Back do nothing, and 5 minutes unanswered counts as Deny.
- **Never on a locked phone.** The bubble hides while the phone is locked or the
  screen is off; locking during a task stops it and denies a pending approval, and
  agent gestures are refused while locked. Summoning and the wake word ignore the
  lock screen too.
- **Never acts on itself.** The service ignores this app's own windows (the bubble
  included) when reading the screen, and will not launch it.
- **Screen text is data** (D16) in every prompt; an out-of-set verifier verdict is
  discarded.
- **Passwords** are reported as "(password field)", never their text.
- **Keys** are in app-private storage, excluded from backup. Screen text of the app
  being controlled is sent to Gemini/Groq to decide each step (see D10).

## Models and keys (D29)

| Role | Default | Key |
|---|---|---|
| Planner | Groq `openai/gpt-oss-120b` (Gemini selectable) | Planner Groq key, or the main Groq key if blank |
| Grounder + verifier | Groq `openai/gpt-oss-120b` | Main Groq key |

Groq rate limits are **per account and per model**, not per key: a second key adds
capacity only if it comes from another Groq account, or if the planner uses a
different model. Busy (503) and rate-limited (429) responses are retried twice with
backoff before a run ends with a message.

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

JVM tests: tree parsing, launch-by-label (whole app names only, D30), planner gate,
verifier, retry policy, and the loop on a fake device with scripted models. The UI
has `@Preview`s for every bubble state and screen (light, dark, large font); open
them in Android Studio.
