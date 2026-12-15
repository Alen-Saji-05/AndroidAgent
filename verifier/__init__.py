"""Verifier agent: judge whether an action achieved its subgoal.

    from verifier import default_verifier
    report = default_verifier().verify(subgoal, "tap (540,600)", before, after)
    report.verdict, report.summary()
"""

from .checks import observe
from .schema import Observation, Verdict, VerifierReport
from .verifier import GroqVerifier, HeuristicVerifier, Verifier, default_verifier

__all__ = [
    "observe", "Observation", "Verdict", "VerifierReport",
    "Verifier", "HeuristicVerifier", "GroqVerifier", "default_verifier",
]
