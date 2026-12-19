"""Strip secrets from text before it is remembered or put in a prompt.

Memory must never hold OTPs, card numbers, passwords or similar (D34). Redaction is a
plain pass in code, not a request to the model, so it cannot be talked out of it.
"""

from __future__ import annotations

import re

REDACTED = "[redacted]"

# 13-19 digits, optionally grouped by spaces or dashes: a payment card number.
_CARD = re.compile(r"\b(?:\d[ -]?){13,19}\b")
# A standalone 4-8 digit code: an OTP or PIN. Years (19xx/20xx) are left alone.
_CODE = re.compile(r"(?<![\w.])(?!(?:19|20)\d\d(?!\d))\d{4,8}(?![\w.])")
# Long runs of digits that look like a phone or account number.
_LONG = re.compile(r"(?<!\w)\+?\d[\d ()-]{8,}\d(?!\w)")
_SECRET_WORDS = re.compile(r"(?i)\b(password|passcode|otp|pin|cvv|secret)\b\s*[:=]?\s*\S+")


def redact_text(text: str, max_len: int = 80) -> str:
    """Return `text` with codes, card/phone-like numbers and `password: x` removed,
    shortened to `max_len` characters."""
    if not text:
        return ""
    t = _SECRET_WORDS.sub(REDACTED, text)
    t = _CARD.sub(REDACTED, t)
    t = _LONG.sub(REDACTED, t)
    t = _CODE.sub(REDACTED, t)
    t = " ".join(t.split())
    return t if len(t) <= max_len else t[: max_len - 1] + "…"
