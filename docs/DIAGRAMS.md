# Diagrams Explainer — Use Case, Architecture, Data Flow & Sequence

Autonomous AI Agent Layer for Android (AOSP), Group 17. This document explains the
four diagrams in `docs/` and how to read them. All describe the **final on-device
target** (fully local, no external APIs); see [ARCHITECTURE.md](ARCHITECTURE.md)
for the full spec and the current-vs-final split.

- **Use case diagram** — `usecase.png` / `.mmd`
- **Architecture diagram** — `architecture.png` / `.html` / `.mmd`
- **Data flow diagram (DFD)** — `dataflow.png` / `.mmd`
- **Sequence diagram** — `sequence.png` / `.mmd`

They are complementary: the use case diagram shows **who uses the system and what
they can do**; the architecture diagram shows **what the parts are and how they
connect**; the DFD shows **what data moves between them**; the sequence diagram
shows **the order in which they interact over time** for one task.

---

## Part 0 — Use Case Diagram

### How to read it
- **Circles** are actors: the **User** (primary) and **Android apps** (secondary,
  the software the agent operates).
- **Rounded shapes inside the boundary** are use cases; the box is the **system
  boundary** (the agent).
- **Plain lines** are associations (an actor takes part in a use case).
- **Dashed «include» arrows** mark sub-functions always performed as part of a use
  case; the **dashed «extend» arrow** marks behaviour that happens only under a
  condition.

### Actors and use cases
- **User** can: *issue a command* (voice/text), *execute a multi-step task*,
  *approve a sensitive action*, *cancel/stop a task*, and *enable the agent* (a
  one-time AccessibilityService setup).
- **Execute multi-step task** «includes» the internal functions *understand screen*,
  *plan and adapt steps*, *perform UI actions*, and *verify outcome*.
- **Approve sensitive action** «extends» *execute task* — it only occurs when a step
  is high-risk (payment, OTP, send). This is the human-in-the-loop gate.
- **Android apps** are associated with *perform UI actions* — the agent acts on them.

---

## Part 1 — Architecture Diagram

### How to read it
- **Rounded boxes** are components (modules), grouped into labelled **clusters**
  (subsystems).
- **Circles** are external actors: the **User** and the **Android device**.
- **Solid arrows** are the main flow; **dashed arrows** are fallbacks or the
  device's return path (a11y tree, screenshot).
- Colour groups components by role. Nothing in the diagram is a network call —
  every node runs on the phone.

### The subsystems

**Input.** Turns a spoken or typed request into a goal string using an on-device
speech recognizer. Foreground only.

**Agent core (on-device app).** The coordinating layer:
- *Orchestrator loop* runs the perceive → plan → act → verify cycle.
- *Shared state + memory* carries task context and screen history between steps.
- *Confirmation gate* pauses for user approval before any sensitive action; it is
  enforced in code, not left to the model.

**Planning.** The *Planner* decomposes the goal into coarse, screen-level subgoals,
then reassesses after each step (advance, retry, revise, finish, block). It reasons
using the on-device LLM.

**Screen perception.** Two paths, one output shape:
- *Accessibility tree (primary)* — exact roles, labels, and bounds from Android.
- *Vision fallback* — icon detector (TFLite) + OCR (ML Kit) for poorly-labelled
  apps, merged and typed by *fusion + classify*.
- *Screen state* is the unified element list handed downstream.

**Action grounding.** The *Grounder* maps the active subgoal to a concrete element
by reasoning over the screen, so it works on unseen app screens.

**Action + verification.** The *Executor* performs the gesture (tap, type, swipe,
back, launch); the *Verifier* checks the result and triggers replanning on a
deviation.

**On-device inference.** A local LLM (Llama / Gemma class, via NNAPI / GPU) serves
both the Planner and the Grounder. This is what replaces cloud models in the final
build.

**Android platform.** The *AccessibilityService* is the single OS integration
point and the agent's eyes and hands: it exposes the accessibility tree and
performs gestures, through public APIs only.

**Storage.** *SQLite / Room* holds the action log and screen history for memory and
replay.

### The closed loop
The defining feature: after executing, the agent re-perceives and the Verifier
feeds a verdict back to the Planner, which advances or re-plans. The system runs
this cycle until the task succeeds, is blocked, hits a step limit, or the user
stops it.

---

## Part 2 — Data Flow Diagram (Level 1)

### How to read it
Standard DFD notation:
- **Rectangles** = external entities (User, Android device / apps).
- **Rounded/stadium shapes** = processes (numbered 1.0–6.0) that transform data.
- **Cylinders** = data stores (D1–D3).
- **Arrows** carry named data between them.

### Processes
1. **1.0 Capture command** — turns the user's voice/text into a *goal*.
2. **2.0 Plan and track task** — turns the goal into *subgoals*, tracks progress,
   and issues *approval requests*; consumes the Verifier's *verdict*.
3. **3.0 Perceive screen** — turns the device's *screen / a11y tree* into *screen
   state*.
4. **4.0 Ground action** — turns the *active subgoal* + on-screen *elements* into a
   concrete *action*.
5. **5.0 Execute action** — turns the action into a *gesture / input* on the device,
   and writes an *action record*.
6. **6.0 Verify outcome** — compares the *new screen* against the subgoal's
   *success hint* and returns a *verdict* (advance / replan).

Plus **On-device inference (LLM)** — a local resource that processes 2.0 and 4.0
query for reasoning. No data leaves the device.

### Data stores
- **D1 · Plan state** — the subgoals and the cursor on the active one.
- **D2 · Screen state** — the current perceived element list.
- **D3 · Action log** — the record of executed actions, for replay and debugging.

### Key flows to note
- **Understanding intent:** `command → goal → subgoals`
- **Understanding the screen:** `screen / a11y tree → screen state → elements`
- **Acting:** `active subgoal + elements → action → gesture / input`
- **Feedback (autonomy):** `new screen → verdict → advance / replan`
- **Human-in-the-loop:** `approval request ↔ approval`

### The loop, in data terms
The DFD closes at process 6.0: it reads D2 (new screen) and D1 (success hint),
produces a verdict, and sends it to 2.0, which updates D1 and drives the next
perceive-ground-execute pass. This feedback edge is what makes the agent
autonomous rather than a one-shot script.

---

## Part 3 — Sequence Diagram

### How to read it
- **Vertical lifelines** are the participants; time runs **top to bottom**.
- **Solid arrows** are calls/requests; **dashed arrows** are returns/responses.
- The **loop** box wraps the steps that repeat each task step; the **opt** box is
  the confirmation gate, entered only for sensitive subgoals.

### What happens, in order
1. **Setup (1–5):** the user issues a command; the Orchestrator asks the Planner to
   decompose it; the Planner reasons via the on-device LLM and returns the plan.
2. **Per-step loop (repeats until done or blocked):**
   - *Perceive (6–9):* Orchestrator asks Perception to read the screen; Perception
     pulls the screen/a11y tree from the device and returns the screen state.
   - *Approve (10–11, optional):* for a sensitive subgoal, the Orchestrator asks the
     user and waits for approval.
   - *Ground (12–15):* the Grounder reasons via the LLM and returns the concrete
     action.
   - *Execute (16–17):* the Executor performs the gesture on the device.
   - *Verify (18–23):* the Orchestrator re-perceives; the Planner reassesses via the
     LLM and returns a verdict (advance or replan).
3. **Finish (24):** the Orchestrator reports completion to the user.

The verify step feeding back into the next loop iteration is what makes the agent
autonomous rather than a fixed script.

---

## How the four diagrams relate

| | Use case | Architecture | Data flow (DFD) | Sequence |
|---|---|---|---|---|
| Answers | *Who uses it, and what can they do?* | *What are the parts, and how do they connect?* | *What data moves, and where is it stored?* | *In what order do the parts interact?* |
| Nodes | Actors + use cases | Components / modules | Processes, stores, entities | Participants + timed messages |
| Emphasis | Scope and goals | Structure and subsystems | Transformations and data | Order and control flow |
| Shared idea | The task the agent performs | The perceive-plan-act-verify loop | The same loop, as data feedback | The same loop, as timed calls |

Read the use case diagram for **scope** (who and what); the architecture diagram for
the **build** (what to implement); the DFD for the **data** (what each step needs and
produces); and the sequence diagram for the **flow of control** (who calls whom, and
when).
