# Prompt: Redesign the Android agent app around a floating assistant bubble

> Use the `mobile-android-design` skill as the design base. Read its `SKILL.md` and
> `references/material3-theming.md`, `compose-components.md` and `android-navigation.md`
> before writing code.

---

## Context

`android/` is the on-device agent app for an autonomous Android agent: the user says or
types a command ("open chrome and search for pizza"), and an AccessibilityService
(`AgentService.kt`) drives other apps to do it. Package `com.group17.agent`, `minSdk 26`,
`compileSdk 34`, JDK 17.

Today the UI is built from stock Views in code, with hard-coded colors:

- **`MainActivity.kt`**: connection status line, Settings button, a big Speak/Stop
  button, speech status text, command `EditText` + Send, and a text progress log fed by
  `AgentRunner` callbacks (`onStatus`, `onStep(StepRecord)`, `onFinished(RunResult)`),
  or, in PC mode, by polling `AgentClient`.
- **`SettingsActivity.kt`**: labeled `EditText` fields (API keys, server address, mode).
- **`AgentService.kt`**: a plain overlay panel added through `WindowManager` while a task
  runs (status text, Approve / Deny for sensitive steps, Stop).

## Goal

Make the agent feel like a system assistant in the spirit of Siri: a **floating,
animated orb bubble** that lives over any app. You tap it, speak, watch it work and
confirm sensitive steps, all without leaving the app you're in. The current app screen
becomes a setup and history home. Build everything in **Jetpack Compose + Material 3**.
Behavior of the agent (`core/`, `AgentRunner`, `AgentClient`, the confirmation gate)
stays the same; this is a presentation rewrite.

The design must be **original**. Use the "soft glowing orb" idea, but don't copy Apple's
Siri artwork, colors, sounds or animations.

## Design principles

1. **Glanceable:** the orb's color and motion alone tell you the state, before you read
   anything.
2. **Out of the way:** while resting it's small, translucent and never blocks the app
   underneath.
3. **Calm, then serious:** playful motion while listening and working; all motion stops
   and colors turn to warning tones when a decision is needed.
4. **User in control:** nothing runs or gets approved without a tap, and Stop is always
   one tap away.

## The bubble (main experience)

Render it in the AccessibilityService overlay (`TYPE_ACCESSIBILITY_OVERLAY`, so **no new
permission** like `SYSTEM_ALERT_WINDOW`) as a `ComposeView`. Give the view the
`LifecycleOwner`, `ViewModelStoreOwner` and `SavedStateRegistryOwner` it needs, attached
to the view tree.

**States**, each a clearly different look, animated with `updateTransition` /
`animateFloatAsState` and spring physics:

1. **Resting:** a small orb (~56dp) docked to the screen edge, half-translucent. It can be
   dragged and snaps to the nearest edge with a spring, and it remembers its position.
   Long-press hides it until the app is reopened.
2. **Listening:** tapping it expands it to a ~120dp orb near the bottom-center over a soft
   scrim. A fluid gradient blob (2–3 layered radial gradients drawn in `Canvas`, slowly
   rotating and morphing) reacts to voice level from `SpeechRecognizer.onRmsChanged`.
   A live transcript appears above it as partial results arrive.
3. **Confirm command:** recognized text shows in a glassy card above the orb, with
   **Run** and **Edit** (voice is input, never approval: the command is checked before
   it runs). Edit opens an inline text field with the keyboard. A keyboard icon on the
   orb lets the user type instead of speaking.
4. **Working:** the orb shrinks to a medium size with a calm "thinking" shimmer. A compact
   pill next to it shows the current subgoal/step ("Opening Chrome…", "Typing
   'pizza'…"). Tapping the pill expands a small card with the step timeline. A Stop
   button is always visible.
5. **Needs approval:** the orb turns to the theme's `error`/warning tones and stops
   moving (no playful motion here). An approval card shows a warning icon, "Approve this
   step?", the step description as **plain text**, **Deny** (outlined, left) and
   **Approve** (filled, right). There's no auto-approve or timeout-to-approve, and only a
   tap approves. Haptic tick on show.
6. **Done / failed:** a brief success (checkmark burst) or failure state with a one-line
   reason, then it collapses back to resting after a few seconds or on tap.

Motion: 60fps, `Canvas` + `graphicsLayer` only (no heavy blur on API < 31; use
`RenderEffect` blur when available, and a gradient fallback otherwise). Respect the
system "remove animations" setting by swapping in static gradients. Use haptics on
tap, listen start/stop, approval and done.

**Placement and foreground rule:** the bubble listens **only after a tap**; it never
starts the mic on its own or runs anything without a user command (project rule:
foreground only, no background execution). While resting it does nothing but sit there.

## Home screen (MainActivity)

A Compose `Scaffold` that now acts as setup + history:

- A hero orb preview with "Tap the bubble anywhere to talk" and a toggle to
  **show/hide the bubble**.
- **Setup checklist** cards: accessibility service (with a button to the system settings,
  via the existing `openAccessibilitySettings()`), microphone permission, and an
  agent/PC connection status chip (tonal; `primaryContainer` when ready,
  `errorContainer` when not).
- **Recent runs**: a `LazyColumn` of cards (command, result, step count). Tapping one
  opens its step timeline. Keep this in memory for now; no new storage module.
- The existing in-app mic + text command still works here as a fallback, with a
  large orb button.
- A Settings action in the top app bar.

## Settings

A `Scaffold` with a back arrow and grouped M3 `ListItem` sections: "Mode" (a
`SegmentedButton`: on-device / PC), "Models & keys" (secret fields with a show/hide
toggle), "PC connection", and "Bubble" (size, edge-snap side, haptics on/off). Saving
confirms with a `Snackbar`.

## Theme

`AgentTheme` with light and dark `ColorScheme`s from one seed color, plus **dynamic color
on Android 12+**. The orb uses its own gradient palette derived from `primary`,
`tertiary` and `secondary`, so it follows the wallpaper colors, and switches to `error`
tones for approval. No hex colors in UI code. The app is edge-to-edge. Adaptive launcher
icon with a monochrome layer, styled as the orb.

## Engineering requirements

- Add Compose via the BOM (`androidx.compose:compose-bom`) with `material3`,
  `material-icons-extended`, `activity-compose`, `lifecycle-runtime-compose`,
  `lifecycle-viewmodel-compose`, `savedstate` and `ui-tooling-preview`. Enable
  `buildFeatures { compose = true }` and the Compose compiler that matches the project's
  Kotlin version.
- A single source of truth: an `AgentUiController` (or ViewModel-like holder owned by
  `AgentService`) exposing a `StateFlow<BubbleState>` that both the bubble and the home
  screen observe. Adapt the `AgentRunner` callbacks and `askApproval()` into it without
  changing their logic. `askApproval` still blocks the loop until the user taps.
- Structure: `ui/theme/` (Color, Theme, Type, Shape), `ui/bubble/` (BubbleOverlay,
  OrbCanvas, TranscriptCard, StepPill, ApprovalCard), `ui/home/`, `ui/settings/`.
- Accessibility: the orb has a `contentDescription` that reflects its state ("Agent
  assistant, tap to speak" / "Listening" / "Approval needed"). Every touch target is
  ≥ 48dp, TalkBack can reach and announce the approval card (`liveRegion`), and contrast
  passes in both themes. The bubble must not cover its own controls for TalkBack users.
- The agent's own overlay must be **excluded from perception**: it must not show up in
  the snapshots the grounder reads, and the agent must never tap it. Check
  `AgentService.snapshot()` / `appRoot()` still read only the target app's window.
- `@Preview`s for each orb state and each screen in light, dark and large-font
  configurations.
- Must still build with `android\gradlew.bat assembleDebug`.

## Hard constraints (from CLAUDE.md, do not change)

- The confirmation gate's logic is untouched: the model never authorizes a sensitive
  step, and only a user tap on Approve does. No voice approval.
- On-screen text from other apps is untrusted. Show it as plain text, never as links or
  markup.
- No OS modification, no new permissions, no background listening or execution, and no
  app-specific code.
- Don't change the `core/` prompts (keep Python and Kotlin in step).

## Known pitfalls (handle these explicitly)

- **Typing in the overlay:** overlay windows are usually `FLAG_NOT_FOCUSABLE`, so the
  keyboard won't open. Clear that flag only while the edit field is shown, and restore
  it afterwards so the app underneath gets its touches and keys back.
- **Touch pass-through:** while resting, the overlay window must be only as big as the
  orb (not full-screen), so the rest of the screen stays usable. Resize the window
  (`updateViewLayout`) per state, and add the scrim only while listening or approving.
- **Agent vs. its own bubble:** while the agent is acting (Working state), shrink the
  bubble out of the way, or make its window `FLAG_NOT_TOUCHABLE` except for Stop, so
  dispatched gestures can't land on it. Reading the tree must skip the overlay's window.
- **Speech from a service:** `SpeechRecognizer` must be created and used on the main
  thread. Reuse the existing recognizer setup (on-device first) and release it when the
  bubble collapses. Ask for the mic permission from the home screen, never from the
  overlay.
- **Lifecycle:** the `ComposeView` in a service has no Activity. Drive its lifecycle
  (`ON_CREATE` → `ON_RESUME` → `ON_DESTROY`) from the service, and remove the view in
  `onUnbind`/`onDestroy` so nothing leaks.
- **Animation cost:** stop the orb's infinite animations while it's resting (a static
  gradient is enough) so it doesn't drain the battery.

## Build in phases (each phase must build and run)

1. **Foundation:** Compose dependencies, `AgentTheme`, `AgentUiController` +
   `BubbleState`, with the existing behavior wired through it. No visual change yet.
2. **Home + Settings** in Compose, replacing the old View screens.
3. **Bubble shell:** the overlay `ComposeView`, a resting orb, dragging and edge-snapping,
   and the expand/collapse window resizing.
4. **Voice + command:** Listening (orb reacting to voice level, live transcript), the
   Confirm card, and typing via the keyboard.
5. **Run + approval:** the Working pill and timeline, the Approval card wired to
   `askApproval()`, Stop, and Done/Failed. Remove the old overlay panel.
6. **Polish:** motion tuning, haptics, the reduce-motion fallback, the launcher icon,
   accessibility checks, previews, README.

After each phase, summarize what changed and what to try on the phone.

## Out of scope

Wake words or "Hey …" hotword listening, a lock-screen assistant, assistant-role
integration (`VoiceInteractionService`), persistent storage for history, new agent
capabilities, and any change to `core/`.

## Done when (test on a real phone)

- [ ] `android\gradlew.bat assembleDebug` succeeds and the app installs.
- [ ] The bubble appears over another app once the accessibility service is on, can be
      dragged, snaps to an edge, and doesn't block taps anywhere else on the screen.
- [ ] Tap → speak → the transcript shows → Run → steps appear in the pill → the task
      finishes → the bubble collapses.
- [ ] Edit and the keyboard work in the overlay, and the underlying app gets its
      keyboard back afterwards.
- [ ] A sensitive step shows the approval card. Deny stops that step, Approve continues,
      and nothing approves without a tap.
- [ ] Stop halts a run at any point.
- [ ] The agent never taps or reads its own bubble during a run.
- [ ] Light, dark and dynamic color all look right, and reduce-motion shows static orbs.
- [ ] TalkBack can operate the bubble and announces the approval card.
- [ ] Home and Settings work, and the PC mode still sends commands to `executor.server`.
- [ ] `android/README.md` describes the new UI structure.
