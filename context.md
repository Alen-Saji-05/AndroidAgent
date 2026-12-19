# Project Context

## Project
**Autonomous AI Agent Layer for Android (AOSP)** — Group 17

An on-device AI agent that turns natural-language commands (voice or text) into real
actions on an Android phone, operating existing apps the way a human would, without
app-specific API integrations.

**Team:** Alan Shaji, Alen Saji Skariah, Allen Issac Issac, Athul K K
**Guide:** Ms. Janani K

## Problem
AOSP has no native on-device agent layer that understands natural-language intent and
acts on it. Every app operates in isolation, leaving the user as the sole coordinator
between intent, interface, and task completion. Multi-step tasks (e.g. booking a flight:
search → compare → fill details → confirm) stay slow, repetitive, and error-prone.

Existing options fall short:
- **Voice assistants** (Google Assistant) can open apps or run a search, but can't read
  the screen or complete multi-step forms.
- **Automation frameworks** rely on rigid pre-scripted actions that break when a UI changes.

## What It Does
Takes a command like *"Book a cab to the airport"* and:
1. Understands the intent
2. Plans the steps
3. Executes them by reading the screen and performing taps / swipes / typing
4. Verifies each step, asking for user approval on sensitive actions (payments, OTPs)

## Architecture — Multi-Agent Pipeline
- **Planner Agent** — decomposes natural-language intent into a sequence of sub-tasks /
  screen-level goals.
- **Executor Agent** — translates each sub-task into concrete UI actions (tap, scroll,
  type, swipe) issued via ADB.
- **Verifier Agent** — checks post-action screen state against the expected outcome and
  triggers re-planning on failure.
- **Shared state/memory module** — passes task context and screen history between agents.

### Screen Perception & Grounding
- Accessibility-tree extraction (ADB `uiautomator` / AccessibilityService) for a
  structured, text-based view of on-screen elements — **no OS modification required**.
- Element grounding: LLM-based matching of natural-language references ("the confirm
  button") to accessibility-tree nodes.
- Fallback vision-based grounding (screenshot + coordinate prediction) for apps with poor
  accessibility labeling.
- State representation = tree hierarchy + bounding boxes + text content.

### Action Execution & Control Loop
- Action space: tap, long-press, swipe, type, back, scroll — issued as ADB shell commands.
- Closed loop: execute → capture new state → verify → replan on deviation.
- Termination: task-success detection, max-step limit, user-intervention fallback.
- Logging/replay module for debugging and evaluating multi-app workflows.

## System Features
**Core**
- Natural-language task execution across apps from a single command
- Screen perception via accessibility tree (no OS modification)
- Autonomous multi-step navigation (opens apps, taps, scrolls, fills forms)

**Intelligence & reliability**
- Multi-agent reasoning pipeline (planner / executor / verifier)
- Self-verification and error recovery via re-planning
- App-agnostic — no pre-scripted, app-specific rules

**User experience**
- No manual screen-by-screen input
- On-device operation on AOSP, without cloud-dependent OS-level changes

## Scope
**In scope**
- Voice/text command understanding
- Task planning and step-by-step execution
- Screen perception (Accessibility Service + OCR/UI parsing)
- Action execution: tap, type, scroll, swipe
- Verification, retry, and user confirmation for sensitive actions
- Support for select apps (Maps, cab booking, shopping, forms)

**Out of scope**
- Direct API integrations with apps
- Fully autonomous high-risk actions (no human check)
- Multi-device / cloud sync
- Background execution without a user command

## Tech Stack
| Area | Tools |
|---|---|
| OS / dev env | Ubuntu 22.04, Windows 11 |
| IDEs | Android Studio, VS Code |
| Languages | Kotlin, Java, Python |
| Android | Android SDK 34, ADB (USB / wireless), Gradle 8.7, Accessibility Service, UIAutomator; companion app in Kotlin |
| ML | PyTorch, OpenCV, ultralytics (YOLOv8) |
| Perception | Accessibility tree via `uiautomator dump` (primary); OmniParser v2 icon detector + RapidOCR/ONNX (vision fallback); ML Kit (on-device OCR, planned) |
| LLM | Groq `gpt-oss-120b` (app: planner, grounder, verifier; D29), Gemini Flash (PC harness planner, selectable in the app); on-device Llama/Gemma is the target |
| Storage | SQLite / Room |
| VCS | Git & GitHub |

Refined from the abstract during implementation:

- **TensorFlow is unused** — PyTorch only, via ultralytics.
- **OCR is RapidOCR (ONNX)**, not PaddleOCR. PaddleOCR was the assumed choice until it was
  measured: its box coordinates were off by tens of pixels on mobile-resolution captures,
  enough to detach a label from its own button. ([D12](decisions.md))
- **ML Kit** remains the intended on-device OCR; the backend is pluggable so the swap is
  one file. ([D9](decisions.md))
- **Two LLM providers, both pluggable.** Gemini Flash plans; Groq grounds and verifies,
  because it answers in under a second and those calls run every step.
  ([D17](decisions.md), [D21](decisions.md), [D24](decisions.md))
- **ADB is the dev harness, not the shipped executor.** An app cannot ADB itself; the
  on-device agent will act through AccessibilityService. ([D18](decisions.md))

## Implementation Status

| Component | Status |
|---|---|
| Screen perception — accessibility tree | **Built, default** — `uiautomator dump` parsed to the element schema, ~2.4s/screen, real checked/enabled state ([perception/](perception/README.md), D26) |
| Screen perception — vision | **Built, fallback** — detector + OCR when the tree is missing or poorly labelled, ~6s/screen on CPU (D25) |
| Planner agent | **Built** — decompose once, reassess per step, confirmation gate enforced in code ([planner/](planner/README.md), D14–D15) |
| Executor agent | **Working over ADB** (USB, wireless debugging, or phone hotspot) — LLM grounder (Groq) with keyword fallback ([executor/](executor/README.md)); on-device AccessibilityService pending |
| Verifier agent | **Built** — deterministic checks + LLM verdict after every action; confident success skips the planner ([verifier/](verifier/README.md), D24) |
| Voice input | **Working** — companion app recognises speech on the phone, sends it to the PC agent over `adb reverse` ([android/](android/README.md), D23) |
| Logging | Per-step transcript (`StepRecord`) with verifier verdicts and per-stage timings; no replay tool yet |
| Shared state / memory | **Started** - per-run memory, screen fingerprints, loop detection, redaction, opt-in long-term memory in SQLite (Python, D34); contacts built on PC and phone (local matching, approval enforced in the loop); Kotlin port of long-term memory planned |
| Android app (on-device agent) | **Built** — AccessibilityService + Kotlin port of planner/grounder/verifier/loop; tree-only perception; approval panel ([android/](android/README.md), D28). Not yet run on hardware |
| Evaluation | Not started — needed for a paper (task suite, success rate, latency) |

**Verified on hardware:** "open chrome and search for pizza/weather", "open spotify and
search for kendrick lamar", "open spotify and play the song tv off" — over USB, wireless
debugging and the phone's hotspot, typed or spoken. The latest run read every screen
from the accessibility tree and the Verifier confirmed each action.

**Speed.** One screen read per step, tree-first perception, and a planner shortcut on
confident verifier success bring a short task to an estimated ~20s (a 3-step task:
plan ~4.5s, three tree reads ~7s, two grounder + two verifier calls ~4s, settling).
Measure it with the `time:` line the CLI now prints. A slow network dominates
everything else — one run took 6–7 minutes waiting on model calls.

**Caveats worth carrying forward.**
- Planning and grounding use **cloud models**; the on-device goal (no screen data
  leaving the phone) needs a local model. Free-tier Gemini may use prompts for training.
- **No evaluation yet**: success rates come from a handful of demo tasks, not a suite.
- Vision thresholds are still tuned on one synthetic and one real screenshot (D7).
- `google-generativeai` is end-of-life; migrate to `google-genai` (D17).

### Running it

```powershell
.\agent.ps1 "open chrome and search for pizza"          # typed command
```

```powershell
.venv\Scripts\python.exe -m executor.server             # voice, via the Agent app
```

Setup (venv, weights, keys, wireless ADB) is in the [README](README.md#quick-start) and
[executor/README.md](executor/README.md).

See [log.md](log.md) for the work log, [history.md](history.md) for how the project got
here, and [decisions.md](decisions.md) for why things are the way they are.

## References
1. H. Wen et al., "AutoDroid: LLM-powered task automation in Android," *MobiCom '24*, pp. 543–557.
2. C. Zhang et al., "AppAgent: Multimodal agents as smartphone users," arXiv:2312.13771, 2023.
3. J. Wang et al., "Mobile-Agent: Autonomous multi-modal mobile device agent with visual perception," arXiv:2401.16158, 2024.
4. Y. Li et al., "AppAgent v2: Advanced agent for flexible mobile interactions," arXiv:2408.11824, 2024.
5. Y. Qin et al., "UI-TARS: Pioneering automated GUI interaction with native agents," arXiv:2501.12326, 2025.

---
*Source: `Abstract Presentation Group 17_20260702_091626_0000.pdf`*
