# Database Design

Autonomous AI Agent Layer for Android (AOSP), Group 17. The app stores its data
**on-device** in **SQLite via Room** — nothing is sent off the phone. The database
serves three needs: **memory** (what the agent is doing and has done), **replay**
(reconstruct a run for debugging), and **audit** (a record of approved sensitive
actions).

Schema diagram: `database.png` / `database.mmd`.

## Tables

| Table | Purpose |
|---|---|
| **TASK** | One row per user command, with overall status and timing. |
| **SUBGOAL** | The plan: ordered subgoals for a task, each with a success hint, a confirmation flag, status, and retry count. |
| **STEP** | The action log: one row per loop iteration — the action taken, why (grounder reason), and the outcome. |
| **SCREEN_CAPTURE** | The screen seen at a step (before/after), its source (accessibility tree or vision), size, and image path. |
| **UI_ELEMENT** | The elements detected in a capture (type, label, bounds, interactable) — the perceived screen state. |
| **CONFIRMATION** | Audit trail of the human-in-the-loop gate: which sensitive action was approved or denied, and when. |
| **SETTING** | Key/value app configuration (model choice, thresholds, preferences). |

## Relationships

- **TASK 1 — ∗ SUBGOAL** — a task's plan is a set of ordered subgoals.
- **TASK 1 — ∗ STEP** and **SUBGOAL 1 — ∗ STEP** — every executed step belongs to a
  task and to the subgoal it was working on.
- **STEP 1 — ∗ SCREEN_CAPTURE** — each step captures the screen before and after
  acting.
- **SCREEN_CAPTURE 1 — ∗ UI_ELEMENT** — a capture holds the elements perceived on
  that screen.
- **TASK 1 — ∗ CONFIRMATION** and **SUBGOAL 1 — ∗ CONFIRMATION** — approvals are
  linked to the task and the specific sensitive subgoal.
- **SETTING** is standalone (global app config).

## Design notes

- **On-device and private.** Room over SQLite; screen captures and element data
  never leave the device, in line with the project's on-device constraint.
- **Replay-first.** STEP + SCREEN_CAPTURE + UI_ELEMENT together let a whole run be
  replayed and inspected — the convention that every executor action is logged.
- **UI_ELEMENT can be denormalised.** For simplicity the elements of a capture may
  instead be stored as a JSON blob on SCREEN_CAPTURE; the normalised table shown
  here is the option that supports querying across captures.
- **Screenshots by reference.** Images are stored on the filesystem and referenced
  by `image_path`, keeping the database small; only metadata lives in the row.
- **Retention.** Logs and captures are for debugging and memory; a retention policy
  (age or count based) should prune old tasks so storage stays bounded.
