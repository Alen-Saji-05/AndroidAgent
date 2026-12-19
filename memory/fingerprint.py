"""A stable identity for a screen, from its accessibility tree.

Two reads of the same screen should give the same fingerprint even when clocks,
counters or content change; two different screens should not. So it uses the
*structure*: the package and the type and short label of each interactable element,
with digits normalised and long (content-like) labels dropped. It never keys on
element ids or coordinates, which change between reads.

Generic by design: nothing here knows about any particular app (CLAUDE.md).
"""

from __future__ import annotations

import hashlib
import re
from typing import TYPE_CHECKING

if TYPE_CHECKING:
    from perception.schema import ScreenState

_DIGITS = re.compile(r"\d+")
MAX_LABEL = 28          # longer labels are content (a message, a headline), not structure


def _label(text: str) -> str:
    t = _DIGITS.sub("#", " ".join((text or "").lower().split()))
    return "" if len(t) > MAX_LABEL else t


def fingerprint(screen: "ScreenState") -> str:
    """12-hex-char structural hash of `screen`."""
    package = str(screen.metadata.get("package", ""))
    parts = sorted(
        f"{e.type.value}:{_label(e.text)}" for e in screen.elements if e.interactable
    )
    # Collapse repeats so a list that gains rows is still the same screen.
    unique = sorted(set(parts))
    raw = package + "\n" + "\n".join(unique)
    return hashlib.sha1(raw.encode("utf-8")).hexdigest()[:12]


def short_digest(screen: "ScreenState", max_items: int = 6) -> str:
    """A few redacted labels, enough for a human or model to recognise the screen."""
    from .redact import redact_text

    labels: list[str] = []
    for e in screen.elements:
        t = redact_text(e.text, 24)
        if e.interactable and t and t not in labels:
            labels.append(t)
        if len(labels) >= max_items:
            break
    return ", ".join(labels)
