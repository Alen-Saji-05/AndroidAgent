# Executor + Phase 0 control loop

Drives a **real device over ADB** to run a task end to end:
`perceive → plan → ground → (confirm) → execute → verify`. This is the **dev
harness** — the fastest way to prove the whole loop works before building the
Android app. It reuses `perception/` and `planner/` unchanged.

## Why ADB here, AccessibilityService later

The design docs say actions are "issued as ADB shell commands." That works for a
computer driving a phone over USB — it is **not** how the shippable app will
work, because an app cannot `adb shell` itself. On-device execution (no root, no
OS modification) goes through **AccessibilityService** instead.

Phase 0 uses ADB deliberately: it makes the loop runnable today, on the existing
Python code, with no Android project. The [Action](actions.py) model is the same
either way, so when execution moves on-device only the bottom layer changes —
the planner, grounding, and loop never learn they moved. See decisions D18.

## Pieces

| File | Role |
|---|---|
| `adb.py` | ADB wrapper (`SubprocessADB`) + `FakeADB` for tests; `screencap`, `shell`, wireless `connect` + reconnect |
| `actions.py` | `Tap/LongPress/Swipe/TypeText/KeyPress/Wait` → ADB `input` args |
| `executor.py` | `Executor.execute(action)` — issue the command, let the UI settle |
| `grounding.py` | keyword heuristic grounding + "open <app>" → launch intent (D20) |
| `grounder.py` | pluggable `Grounder`: `GroqGrounder` (LLM, D21) / `HeuristicGrounder` |
| `loop.py` | `AgentLoop` — the control loop, confirmation gate, `on_step` progress hook |
| `__init__.py` | `hybrid_perceive`: accessibility tree first, vision fallback (D26) |
| `cli.py` | `python -m executor.cli "…"`; also `connect_device` / `build_loop`, shared with the server |
| `server.py` | voice bridge for the companion app (`python -m executor.server`, D23) |

## The loop

```
plan = planner.decompose(goal)
while not done:
    if planner.needs_user_confirmation(plan):   # sensitive step
        if not confirm(): break                 # gate: nothing executes until approved
        planner.confirm(plan)
    screen = perceive()                          # adb screencap -> perception
    action = ground(active_subgoal, screen)      # or None -> ask planner to revise
    executor.execute(action)                     # adb input ...
    planner.reassess(plan, perceive(), ...)      # advance / retry / revise / done
```

Everything is injected (`planner`, `executor`, `perceive`), so the whole loop
runs on `FakeADB` + `NullPlanner` + a stub `perceive` — no device, no network,
no torch. That is how the tests exercise it.

## Grounding: heuristic or LLM

Grounding — subgoal + screen → Action(s) — is a pluggable `Grounder` (grounder.py):

- **`GroqGrounder`** (the LLM Executor): hands the model the subgoal and a labelled
  element list (id, type, text, top/mid/bottom position) and gets back a structured
  action. It grounds by *understanding* the screen — picking the real search box over
  the bottom "Search" nav tab, or the correct song row — which keyword matching
  cannot. Uses Groq (`openai/gpt-oss-120b`, ~0.8s/call). See D21.
- **`HeuristicGrounder`**: the original keyword matcher. No network. Handles
  "open app / search" and is the offline/test fallback.

Selected by `default_grounder()` — Groq when `GROQ_API_KEY` is set, else heuristic —
or forced with `--grounder llm|heuristic`.

App launching is separate and cheap: an "open <app>" subgoal resolves to a launcher
intent (D20) before any screenshot, for either grounder.

## Run it (needs a device)

```bash
.\agent.ps1 "open spotify and play the song tv off"
```

The wrapper reads adb path, the Gemini key (planner) and the Groq key (grounder)
from `.env`, plus `ADB_SERIAL` for wireless. Flags: `--perception auto|tree|vision`, `--grounder llm|heuristic|auto`, `--dry-run` (ground and print,
send nothing), `--serial`, `--save-screens DIR`, `--max-steps N`, `-v`. With `-v` each stage's
duration is logged (`timing: ground 0.91s`) and the transcript ends with a `time:`
summary per stage. Sensitive
steps prompt on the terminal; `--yes` auto-approves (dangerous, off by default).

### Wireless (no USB cable)

One-time, Android 11+: Developer options → **Wireless debugging** → *Pair device
with pairing code*, then on the computer:

```bash
adb pair <ip>:<pairing-port> <code>
```

Set `ADB_SERIAL=<ip>:<port>` in `.env` (the port shown on the Wireless debugging
screen, not the pairing port), or pass `--serial`. The CLI runs `adb connect`
itself, reconnects once if the link drops mid-run, and captures screens via
on-device file + pull (`exec-out` stalls over Wi-Fi). Phone and computer must be
on the same network; the port changes when Wireless debugging is toggled.

### Over the phone's own hotspot

Android's Wireless debugging switch usually won't run while the phone *is* the
hotspot, so use legacy TCP mode (USB once, again after every reboot):

```powershell
adb tcpip 5555
```

The phone's address is the laptop's **Default Gateway** in `ipconfig` (its `ap0`
interface). Set `ADB_SERIAL=<gateway>:5555`. Groq/Gemini calls then go over mobile
data — text digests only, not screenshots.

### Voice commands (companion app)

`python -m executor.server` accepts commands from the Android companion app
(`android/`), which does speech recognition on the phone. See
[android/README.md](../android/README.md) and D23.

The loop **wakes the device** first; a non-secure lock is dismissed, a PIN lock
still needs you (never bypassed). Without a device the CLI exits cleanly.

## Tests

```bash
.venv/Scripts/python.exe -m pytest tests/test_executor.py tests/test_adb_wireless.py tests/test_server.py -q
```

44 tests, all on fakes — no device, no network: action→ADB mapping, `Executor`,
grounding and launch resolution, the loop (runs to completion, the gate blocks until
confirmed, ungroundable subgoals go back to the planner, transcript recorded), the
Groq grounder with HTTP stubbed, wireless connect/reconnect/screencap, and the voice
server's HTTP contract (one task at a time, gate stays on the PC).

## Verified on hardware

`open chrome and search for pizza`, `open spotify and search for kendrick lamar`,
and `open spotify and play the song tv off` all complete on a real phone with the
LLM grounder — over USB, wireless debugging, and the phone's hotspot. The same
Chrome task also ran from a **spoken** command via the companion app.

## Not done

- **Text-digest grounding only.** The accessibility tree labels most icon buttons
  (`content-desc`), but icons with no label in either path still cannot be grounded.
- **`--save-screens` saves nothing on tree-perceived steps** — no screenshot is taken.
- **Wireless port is manual** — the Wireless debugging port changes on every
  toggle; `ADB_SERIAL` must be updated by hand. mDNS (`adb mdns services`) could
  find it automatically.
- **On-device app** — this is still the ADB harness (D18). The Kotlin
  AccessibilityService app is the next phase.
