"""Deterministic before/after checks. Cheap, explainable, model-free.

These run on every step whatever backend is used: an LLM verifier gets them as
facts, and a clear case (the screen did not change at all) is settled here
without a model call.
"""

from __future__ import annotations

import re
from typing import TYPE_CHECKING, Optional

from .schema import Observation

if TYPE_CHECKING:
    from perception.schema import ScreenState

# Words too generic to count as evidence that a success_hint is met.
_STOP = {
    "the", "a", "an", "is", "are", "be", "to", "of", "on", "in", "and", "or", "for",
    "with", "screen", "shown", "shows", "showing", "visible", "displayed", "appears",
    "app", "page", "now", "has", "have", "its", "it", "that", "this", "open", "opened",
}

# Text that, newly appearing after an action, suggests it went wrong.
_ERROR = re.compile(
    r"\b(error|failed|failure|couldn'?t|could not|can'?t|cannot|unable|try again|"
    r"no internet|no connection|not found|invalid|incorrect|denied|went wrong|"
    r"unfortunately|has stopped|isn'?t responding|not responding)\b", re.I)


def _texts(screen: "ScreenState") -> set[str]:
    return {e.text.strip() for e in screen.elements if e.text and e.text.strip()}


def _words(text: str) -> set[str]:
    return {w for w in re.findall(r"[a-z0-9]+", text.lower()) if len(w) > 1 and w not in _STOP}


def observe(subgoal_hint: str, before: Optional["ScreenState"],
            after: "ScreenState") -> Observation:
    """Compare two screens (or judge one, when `before` is None)."""
    after_t = _texts(after)
    before_t = _texts(before) if before is not None else set()
    appeared = sorted(after_t - before_t) if before is not None else []
    disappeared = sorted(before_t - after_t) if before is not None else []
    # Text set, not order or position, so a minor reflow does not read as change.
    changed = True if before is None else after_t != before_t

    hint = _words(subgoal_hint)
    on_screen: set[str] = set()
    for t in after_t:
        on_screen |= _words(t)
    hits = sorted(hint & on_screen)

    # Only NEW error text counts: an error already on screen was not caused by this action.
    fresh = appeared if before is not None else sorted(after_t)
    errors = [t for t in fresh if _ERROR.search(t)][:3]

    return Observation(changed=changed, appeared=appeared[:25], disappeared=disappeared[:25],
                       hint_hits=hits, hint_total=len(hint), error_text=errors)
