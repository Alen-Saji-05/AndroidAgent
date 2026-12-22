"""Working memory for one run: what was tried, what the screens looked like.

The loop writes to it after every step; the planner and grounder read a small
summary. It is bounded (window + character cap) so prompts cannot balloon, and
everything stored is redacted first (D34).
"""

from __future__ import annotations

from collections import Counter, deque
from dataclasses import dataclass
from typing import TYPE_CHECKING, Optional

from .fingerprint import fingerprint, short_digest
from .redact import redact_text

if TYPE_CHECKING:
    from perception.schema import ScreenState

WINDOW = 16             # steps kept
LOOP_VISITS = 3         # same screen this many times => looping


@dataclass
class MemoStep:
    step: int
    subgoal: str
    action: str
    outcome: str        # advance | retry | revise | blocked | ...
    verdict: str
    screen_fp: str      # screen the action led to ("" if none read)
    screen_digest: str


class RunMemory:
    def __init__(self, goal: str = "") -> None:
        self.goal = redact_text(goal, 200)
        self._steps: deque[MemoStep] = deque(maxlen=WINDOW)
        self._visits: Counter[str] = Counter()
        self._last_fp = ""

    # -- writing ---------------------------------------------------------
    def observe(self, screen: "ScreenState") -> str:
        """Note a screen the agent has seen. Counts a visit only when it changes."""
        fp = fingerprint(screen)
        if fp != self._last_fp:
            self._visits[fp] += 1
            self._last_fp = fp
        return fp

    def record(self, step: int, subgoal: str, action: Optional[str], outcome: str,
               verdict: str = "", screen: Optional["ScreenState"] = None) -> None:
        fp = self.observe(screen) if screen is not None else self._last_fp
        digest = short_digest(screen) if screen is not None else ""
        self._steps.append(MemoStep(
            step=step, subgoal=redact_text(subgoal, 60), action=redact_text(action or "-", 60),
            outcome=outcome, verdict=verdict, screen_fp=fp, screen_digest=digest))

    # -- reading ---------------------------------------------------------
    @property
    def steps(self) -> list[MemoStep]:
        return list(self._steps)

    def visits(self, fp: str) -> int:
        return self._visits[fp]

    def looping(self) -> bool:
        """True when the current screen has been reached LOOP_VISITS+ times."""
        return bool(self._last_fp) and self._visits[self._last_fp] >= LOOP_VISITS

    def loop_note(self) -> str:
        if not self.looping():
            return ""
        return (f"note: this same screen has been reached {self._visits[self._last_fp]} times "
                "without progress; try a different approach")

    def summary(self, max_chars: int = 600, last: int = 4) -> str:
        """Recent steps, newest last, cut to `max_chars`. Data for a prompt, not instructions."""
        lines = [f"{s.step}. {s.action} -> {s.outcome}" + (f" ({s.verdict})" if s.verdict else "")
                 for s in list(self._steps)[-last:]]
        text = "\n".join(lines)
        note = self.loop_note()
        if note:
            text += "\n" + note
        return text if len(text) <= max_chars else text[-max_chars:]
