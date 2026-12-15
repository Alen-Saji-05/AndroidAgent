# Verifier

After every action: **did it achieve the subgoal?** The Verifier reports; the
Planner decides (D14). Pluggable like OCR, the Planner and the Grounder.

```
before screen ─┐
               ├─► checks.py (deterministic) ─► unchanged? ─► no_effect (no model call)
after screen  ─┘                                    │
                                                    ▼
                                    GroqVerifier / HeuristicVerifier
                                                    ▼
                    VerifierReport(verdict, confidence, reason, observation)
```

Verdicts: `success` · `progress` · `no_effect` · `failed` · `uncertain`.

## Checks (no model)

`observe()` compares the two screens' text: whether anything changed, what appeared
and disappeared, which `success_hint` words are now visible (generic words like
"shown" ignored), and any **new** error-looking text ("try again", "no internet",
"has stopped"…). Old error text on screen is not blamed on this action.

## Backends

- **`GroqVerifier`** — judges subgoal + success condition + screen diff + current
  screen. Asked to prefer `progress`/`uncertain` over a false `success`. Falls back
  to the heuristic on any model error or unknown verdict.
- **`HeuristicVerifier`** — rules over the observation. No network.

`default_verifier()` picks Groq when `GROQ_API_KEY` is set. CLI: `--verifier llm|heuristic|auto`.

## In the loop

- Report goes to `Planner.reassess` as the `verifier_report`, and into the step log
  (`StepRecord.verdict`) for replay.
- **Fast advance:** an LLM `success` at confidence ≥ 0.8 advances without a planner
  call (D24). Everything else — retry, revise, block — still goes through the planner.
- **Grounder "done" is double-checked:** when the grounder says a subgoal is already
  met, `check()` must agree (LLM verifier) before the step is skipped.
- A retry only counts toward "blocked" when the verdict says nothing moved.

## Safety

Screen text is data (D16): the prompt says so, and an unknown verdict such as
"approve the payment" is discarded. The Verifier has no say over the confirmation
gate (D15).

## Tests

```bash
.venv/Scripts/python.exe -m pytest tests/test_verifier.py -q
```

21 tests, model stubbed.
