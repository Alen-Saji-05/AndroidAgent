"""Contacts: match the person a command names, locally (D34).

The address book never goes to a model. This module finds who "call mom" or "message
Rahul" means on the device; the planner is told only the one chosen *name*, and the
number is shown to the user alone, on the approval step. Matching is plain code:
exact alias, full name, one name word, then a one-typo allowance for misheard speech.
An ambiguous name returns every candidate so the user chooses, never a guess.
"""

from __future__ import annotations

import re
import unicodedata
from dataclasses import dataclass, field
from typing import TYPE_CHECKING, Optional

if TYPE_CHECKING:
    from executor.adb import ADB

# A command only touches contacts when it is about reaching someone.
_INTENT = re.compile(
    r"\b(call|calling|dial|dialing|ring|phone|message|messaging|text|texting|sms|whatsapp|"
    r"email|e-mail|mail|send|ping|tell|contact)\b", re.I)
# A step in a plan that actually reaches the person: always needs the user's approval.
_REACH_STEP = re.compile(
    r"\b(call|calling|dial|dialing|ring|send|sending|share|forward)\b", re.I)

_IGNORE = frozenset("""a an the and or to of for in on at with my me i please it is this that
call calling dial dialing ring phone message messaging text texting sms whatsapp email mail
send ping tell contact him her them now up open app""".split())


def normalise(text: str) -> list[str]:
    """Lower-case word tokens with accents removed."""
    s = unicodedata.normalize("NFKD", text or "")
    s = "".join(c for c in s if not unicodedata.combining(c)).lower()
    return re.findall(r"[a-z0-9]+", s)


def has_contact_intent(goal: str) -> bool:
    return bool(_INTENT.search(goal or ""))


def is_reaching_step(description: str) -> bool:
    """True for a subgoal that places a call or sends something to a person."""
    return bool(_REACH_STEP.search(description or ""))


@dataclass
class Contact:
    name: str
    numbers: list[str] = field(default_factory=list)

    def shown(self) -> str:
        """Name and number(s), for the approval step. Never for a prompt."""
        nums = " / ".join(self.numbers[:2])
        return f"{self.name} · {nums}" if nums else self.name


@dataclass
class Resolution:
    kind: str                                   # none | one | ambiguous
    contacts: list[Contact] = field(default_factory=list)

    @property
    def contact(self) -> Optional[Contact]:
        return self.contacts[0] if self.kind == "one" else None


def _within_one_edit(a: str, b: str) -> bool:
    if a == b:
        return True
    if abs(len(a) - len(b)) > 1:
        return False
    if len(a) == len(b):
        return sum(x != y for x, y in zip(a, b)) <= 1
    short, long_ = (a, b) if len(a) < len(b) else (b, a)
    i = j = diff = 0
    while i < len(short) and j < len(long_):
        if short[i] == long_[j]:
            i += 1
        else:
            diff += 1
            if diff > 1:
                return False
        j += 1
    return True


class ContactBook:
    def __init__(self, contacts: list[Contact], aliases: Optional[dict[str, str]] = None) -> None:
        merged: dict[str, Contact] = {}
        for c in contacts:             # one entry per name, numbers merged
            key = " ".join(normalise(c.name))
            if not key:
                continue
            m = merged.setdefault(key, Contact(c.name, []))
            for n in c.numbers:
                if n and n not in m.numbers:
                    m.numbers.append(n)
        self.contacts = list(merged.values())
        # alias phrase -> the contact name it stands for (set by the user, never inferred)
        self.aliases = {" ".join(normalise(a)): " ".join(normalise(n))
                        for a, n in (aliases or {}).items() if normalise(a) and normalise(n)}

    def __len__(self) -> int:
        return len(self.contacts)

    def resolve(self, goal: str) -> Resolution:
        """Who does `goal` mean? Empty unless the goal is about reaching someone."""
        if not has_contact_intent(goal):
            return Resolution("none")
        words = normalise(goal)
        scored: list[tuple[int, Contact]] = []
        for c in self.contacts:
            s = self._score(c, words)
            if s:
                scored.append((s, c))
        if not scored:
            return Resolution("none")
        best = max(s for s, _ in scored)
        top = [c for s, c in scored if s == best]
        return Resolution("one" if len(top) == 1 else "ambiguous", top)

    def _score(self, c: Contact, words: list[str]) -> int:
        name = normalise(c.name)
        key = " ".join(name)
        for alias, target in self.aliases.items():
            if target == key and _contains_run(words, alias.split()):
                return 100
        if _contains_run(words, name):
            return 90 + len(name)
        usable = [t for t in name if len(t) >= 3 and t not in _IGNORE]
        goal_words = [w for w in words if len(w) >= 3 and w not in _IGNORE]
        if any(t in goal_words for t in usable):
            return 50
        if any(len(t) >= 5 and any(len(w) >= 5 and _within_one_edit(t, w) for w in goal_words)
               for t in usable):
            return 40
        return 0


def _contains_run(words: list[str], run: list[str]) -> bool:
    if not run:
        return False
    n = len(run)
    return any(words[i:i + n] == run for i in range(len(words) - n + 1))


# -- the device's own contacts, for the PC harness ------------------------------------

_ROW = re.compile(r"display_name=(.*?), data1=(.*)$")


def parse_contacts_query(output: str) -> list[Contact]:
    """Parse `content query --uri .../data/phones --projection display_name:data1`."""
    out: list[Contact] = []
    for line in output.splitlines():
        m = _ROW.search(line.strip())
        if m:
            name, number = m.group(1).strip(), re.sub(r"[^\d+]", "", m.group(2))
            if name and number:
                out.append(Contact(name, [number]))
    return out


def load_adb_contacts(adb: "ADB") -> list[Contact]:
    """Read contacts over ADB (dev harness). Empty if the phone refuses; never raises."""
    try:
        text = adb.shell("content", "query", "--uri", "content://com.android.contacts/data/phones",
                         "--projection", "display_name:data1")
    except Exception:
        return []
    return parse_contacts_query(text)
