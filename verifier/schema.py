"""Verifier output: a structured verdict on whether an action achieved its subgoal.

The Verifier does not decide what happens next — that is the Planner's job
(D14). It reports what it observed, and the Planner's `reassess` reads the
report alongside the screen.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from enum import Enum


class Verdict(str, Enum):
    SUCCESS = "success"        # the subgoal's success_hint is now met
    PROGRESS = "progress"      # the screen moved toward it; not there yet
    NO_EFFECT = "no_effect"    # the action changed nothing on screen
    FAILED = "failed"          # the action went wrong (error shown, wrong place)
    UNCERTAIN = "uncertain"    # cannot tell from what is visible

    @property
    def moved(self) -> bool:
        """Did the action change things (so a retry is progress, not stuck)?"""
        return self in (Verdict.SUCCESS, Verdict.PROGRESS)


@dataclass
class Observation:
    """Deterministic facts about a before/after pair. No model involved."""
    changed: bool
    appeared: list[str] = field(default_factory=list)      # text new on screen
    disappeared: list[str] = field(default_factory=list)   # text gone from screen
    hint_hits: list[str] = field(default_factory=list)     # success_hint words visible
    hint_total: int = 0
    error_text: list[str] = field(default_factory=list)    # new error-looking text

    @property
    def hint_coverage(self) -> float:
        return len(self.hint_hits) / self.hint_total if self.hint_total else 0.0


@dataclass
class VerifierReport:
    verdict: Verdict
    reason: str = ""
    confidence: float = 0.5
    observation: Observation | None = None
    source: str = "heuristic"    # which verifier produced it: heuristic | llm

    def summary(self) -> str:
        """One line for the Planner prompt and the step log."""
        parts = [f"{self.verdict.value} ({self.confidence:.1f}, {self.source})"]
        if self.reason:
            parts.append(self.reason)
        o = self.observation
        if o is not None:
            if o.hint_total:
                parts.append(f"success_hint words visible {len(o.hint_hits)}/{o.hint_total}")
            if o.error_text:
                parts.append("error text: " + "; ".join(o.error_text[:2]))
        return " — ".join(parts)
