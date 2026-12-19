"""Shared state / memory for the agent (D34).

Phase 1-2 (this package so far): per-run working memory, screen fingerprints from the
accessibility tree, loop detection, and redaction. Long-term memory and contacts build
on the same package.
"""

from .fingerprint import fingerprint, short_digest
from .redact import redact_text
from .run_memory import MemoStep, RunMemory
from .contacts import (Contact, ContactBook, Resolution, has_contact_intent,
                       is_reaching_step, load_adb_contacts)
from .store import MemoryStore, RunRecord

__all__ = ["fingerprint", "short_digest", "redact_text", "MemoStep", "RunMemory",
           "MemoryStore", "RunRecord", "Contact", "ContactBook", "Resolution",
           "has_contact_intent", "is_reaching_step", "load_adb_contacts"]
