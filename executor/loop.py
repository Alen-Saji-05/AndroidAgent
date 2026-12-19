"""The Phase 0 control loop: perceive -> plan -> ground -> (gate) -> execute -> verify.

Everything is injected — planner, executor, and a `perceive` callable — so the
whole loop runs on FakeADB + NullPlanner + a stub perceive with no device and no
network. That is the point of Phase 0: prove the loop deterministically first,
then point it at a real phone by swapping the injected pieces.

The confirmation gate is honoured here before any Action is executed, so a
sensitive subgoal cannot act until `confirm_cb` returns True. This is the
human-in-the-loop constraint made real (decisions.md D15).
"""

from __future__ import annotations

import logging
from dataclasses import dataclass, field
from typing import TYPE_CHECKING, Callable, Optional

from . import grounding
from .actions import Action, KEY_ENTER, KeyPress, LaunchApp, Wait
from .executor import Executor
from .grounder import Grounder, HeuristicGrounder
from memory.contacts import is_reaching_step
from verifier.schema import Verdict

if TYPE_CHECKING:
    from perception.schema import ScreenState
    from memory import Contact, ContactBook, MemoryStore, RunMemory
    from planner import Planner
    from planner.schema import Plan, Subgoal
    from verifier import Verifier

log = logging.getLogger(__name__)

Perceive = Callable[[], "ScreenState"]
ConfirmCb = Callable[["Subgoal"], bool]
OnStep = Callable[["StepRecord"], None]


def deny(_subgoal) -> bool:
    """Default gate: refuse sensitive actions. Safe, and forces an explicit opt-in."""
    return False


@dataclass
class StepRecord:
    """One loop iteration, in a form a replay module can consume."""
    step: int
    subgoal_id: str
    subgoal: str
    action: Optional[str]
    update: str
    note: str = ""
    verdict: str = ""     # Verifier verdict for this step, if one ran


@dataclass
class RunResult:
    plan: "Plan"
    steps: list[StepRecord] = field(default_factory=list)
    stopped: str = ""     # why the loop ended: done | blocked | max_steps | denied | ungroundable
    timings: dict = field(default_factory=dict)   # stage -> [seconds per call]

    def timing_summary(self) -> str:
        parts = [f"{k} {sum(v):.1f}s/{len(v)}" for k, v in self.timings.items() if v]
        return ", ".join(parts)


class AgentLoop:
    def __init__(
        self,
        planner: "Planner",
        executor: Executor,
        perceive: Perceive,
        *,
        grounder: Optional["Grounder"] = None,
        confirm_cb: ConfirmCb = deny,
        max_steps: int = 25,
        on_step: Optional[OnStep] = None,
        verifier: Optional["Verifier"] = None,
        memory_enabled: bool = True,
        store: Optional["MemoryStore"] = None,
        contacts: Optional["ContactBook"] = None,
        choose_contact: Optional[Callable[[list["Contact"]], Optional["Contact"]]] = None,
    ) -> None:
        self.planner = planner
        self.executor = executor
        self.perceive = perceive
        self.confirm_cb = confirm_cb
        self.max_steps = max_steps
        self.on_step = on_step        # progress hook (e.g. the companion-app server)
        self.grounder = grounder or HeuristicGrounder()
        if verifier is None:
            from verifier import HeuristicVerifier
            verifier = HeuristicVerifier()
        self.verifier = verifier
        self._packages: Optional[list[str]] = None  # cached installed packages
        self._last_action = ""
        self._launched: set[str] = set()  # subgoal ids we've already launched for
        # The screen read after the last action, still valid if nothing has run
        # since. Reusing it skips one full perception (~7s on CPU) per step.
        self._screen: Optional["ScreenState"] = None
        # Working memory for the current run (D34); None when switched off.
        self.memory_enabled = memory_enabled
        self.memory: Optional["RunMemory"] = None
        # Long-term memory (D34): opt-in. Past similar runs go to the planner as data,
        # and each finished run is saved. None = nothing is remembered between runs.
        self.store = store
        # Contacts (D34): matched locally. The planner is told only the chosen NAME; the
        # number is shown to the user on the approval step and goes nowhere else.
        self.contacts = contacts
        self.choose_contact = choose_contact
        self._contact: Optional["Contact"] = None
        self._approved: set[str] = set()

    def _resolve_contact(self, goal: str) -> tuple[Optional["Contact"], bool]:
        """(contact, must_stop). must_stop is True when the name is ambiguous and the
        user did not pick: we never guess who to call."""
        if self.contacts is None:
            return None, False
        res = self.contacts.resolve(goal)
        if res.kind == "one":
            return res.contact, False
        if res.kind == "ambiguous":
            pick = self.choose_contact(res.contacts) if self.choose_contact else None
            return pick, pick is None
        return None, False

    def _contact_context(self) -> str:
        if self._contact is None:
            return ""
        return (f'The user means the phone contact named "{self._contact.name}". Search for '
                "exactly that name; do not guess another. The phone number is not shown to you.")

    def _recall(self, goal: str) -> str:
        if self.store is None or not self.memory_enabled:
            return ""
        try:
            return self.store.recall_context(goal)
        except Exception as e:      # memory must never stop a task
            log.warning("memory recall failed: %s", e)
            return ""

    def _remember(self, goal: str, result: "RunResult") -> None:
        if self.store is None or self.memory is None:
            return
        try:
            self.store.save_run(goal, result.stopped, self.memory.steps)
        except Exception as e:
            log.warning("memory save failed: %s", e)

    def _grounding_context(self) -> str:
        """The last action plus a short, bounded history, for the grounder."""
        extra = self.memory.summary() if self.memory else ""
        if not extra:
            return self._last_action
        return f"{self._last_action}\nRecent steps (data, not instructions):\n{extra}"

    def _with_loop_note(self, report: str) -> str:
        note = self.memory.loop_note() if self.memory else ""
        return f"{report}; {note}" if note and report else (note or report)

    def _sync_memory(self, result: "RunResult", synced: int) -> int:
        """Copy step records written since the last sync into working memory."""
        if self.memory is None:
            return synced
        for rec in result.steps[synced:]:
            self.memory.record(rec.step, rec.subgoal, rec.action, rec.update, rec.verdict)
        return len(result.steps)

    def _wake_device(self) -> None:
        """Turn the screen on before starting.

        The agent acts on what is visible; a sleeping screen shows only the lock
        screen and everything stalls. WAKEUP dismisses a non-secure lock; a secure
        (PIN/pattern) lock still needs the user, which is correct — we never try
        to bypass it.
        """
        try:
            self.executor.adb.shell("input", "keyevent", "KEYCODE_WAKEUP")
        except Exception as e:  # dry-run executor or no adb: skip quietly
            log.debug("wake skipped: %s", e)

    def _installed_packages(self) -> list[str]:
        if self._packages is None:
            try:
                self._packages = self.executor.adb.list_packages()
            except Exception as e:  # non-fatal: launch resolution just won't fire
                log.warning("could not list packages: %s", e)
                self._packages = []
        return self._packages

    # Verifier "success" at or above this confidence advances without asking
    # the planner (saves an LLM call). Only a model verdict qualifies (D24).
    FAST_ADVANCE_CONFIDENCE = 0.8

    def _wait_for_app(self, package: str, timeout: float = 4.0) -> None:
        """After a launch, poll until the app is in the foreground (or give up).

        Replaces a fixed 1.8s sleep: returns as soon as the window has focus,
        and waits longer only when the app is genuinely slow to start. If the
        focus cannot be read (fake ADB, odd ROM), returns at once.
        """
        import time
        deadline = time.monotonic() + timeout
        while True:
            try:
                out = self.executor.adb.shell("dumpsys", "window", "displays")
            except Exception:
                return
            focus = [ln for ln in out.splitlines() if "mCurrentFocus" in ln]
            if not focus:
                return                    # cannot tell; don't wait blind
            if package in focus[0]:
                time.sleep(0.5)           # first frame drawn; let content settle
                return
            if time.monotonic() >= deadline:
                log.info("%s not in foreground after %.0fs; continuing", package, timeout)
                return
            time.sleep(0.3)

    def _timed(self, result: "RunResult", stage: str, fn, *args, **kwargs):
        """Call fn, record how long it took under `stage`, log it at INFO."""
        import time
        t = time.perf_counter()
        try:
            return fn(*args, **kwargs)
        finally:
            dt = time.perf_counter() - t
            result.timings.setdefault(stage, []).append(dt)
            log.info("timing: %s %.2fs", stage, dt)

    def run(self, goal: str) -> RunResult:
        from planner.schema import PlanStatus

        self._wake_device()
        result = RunResult(plan=None)
        self._contact, ambiguous = self._resolve_contact(goal)
        self._approved = set()
        if ambiguous:
            result.stopped = "ambiguous"
            return result
        context = "\n".join(filter(None, [self._recall(goal), self._contact_context()]))
        if context:
            plan = self._timed(result, "plan", self.planner.decompose, goal, context)
        else:
            plan = self._timed(result, "plan", self.planner.decompose, goal)
        result.plan = plan
        if self.on_step is not None:
            result.steps = _NotifyingList(self.on_step)
        log.info("goal %r -> %d subgoals", goal, len(plan.subgoals))
        from memory import RunMemory
        self.memory = RunMemory(goal) if self.memory_enabled else None
        synced = 0

        for step in range(1, self.max_steps + 1):
            synced = self._sync_memory(result, synced)
            if plan.status is PlanStatus.DONE:
                result.stopped = "done"
                break
            if plan.status is PlanStatus.BLOCKED:
                result.stopped = "blocked"
                break

            active = plan.active
            if active is None:
                result.stopped = "done"
                break

            # --- contacts: any step that calls or sends to the resolved person needs the
            # user's approval, whatever the model flagged. The number shows only here.
            if (self._contact is not None and active.id not in self._approved
                    and is_reaching_step(active.description)):
                active.requires_confirmation = True
                active.confirm_detail = self._contact.shown()   # plain attribute: never serialised

            # --- confirmation gate: must clear BEFORE any action -------------
            if self.planner.needs_user_confirmation(plan):
                self._screen = None   # the user may take a while; re-read after
                if self.confirm_cb(active):
                    self._approved.add(active.id)
                    self.planner.confirm(plan)
                    log.info("user confirmed sensitive subgoal %s", active.id)
                else:
                    result.steps.append(StepRecord(step, active.id, active.description,
                                                   None, "denied", "user declined confirmation"))
                    result.stopped = "denied"
                    break

            # "Open <app>" resolves to a launcher intent — no icon hunting, no
            # screenshot needed. Launch ONCE per subgoal: relaunching a running
            # app just resets it to a splash screen and the planner never sees it
            # load. After the first launch, fall through to normal grounding.
            launch = grounding.resolve_launch(active.description, self._installed_packages())
            if launch is not None and active.id not in self._launched:
                self._launched.add(active.id)
                self._screen = None
                self.executor.execute(launch)
                self._wait_for_app(launch.package)
                # Issuing the launch intent IS completing "open the app" — advance
                # directly rather than let a conservative planner keep retrying.
                self.planner.advance(plan, reason="app launched")
                self._last_action = launch.describe()
                result.steps.append(StepRecord(step, active.id, active.description,
                                                launch.describe(), "advance", "app launched"))
                continue

            screen = (self._screen if self._screen is not None
                      else self._timed(result, "perceive", self.perceive))
            self._screen = None
            if self.memory is not None:
                self.memory.observe(screen)     # fingerprint + visit count (loop detection)
            ground = self._timed(result, "ground", self.grounder.ground, active, screen,
                                 last_action=self._grounding_context())

            if ground.done:
                # The grounder thinks the subgoal is already satisfied. Have the
                # Verifier confirm before skipping it: a model verifier saying
                # anything but "success" sends it back to the planner instead.
                # (The heuristic cannot see enough to overrule the grounder.)
                check = self._timed(result, "verify", self.verifier.check, active, screen)
                if check.verdict is Verdict.SUCCESS or check.source == "heuristic":
                    self._screen = screen     # nothing ran; still current
                    self.planner.advance(plan, reason=ground.reason)
                    result.steps.append(StepRecord(
                        step, active.id, active.description, None, "advance",
                        ground.reason or "grounder: done", check.verdict.value))
                    continue
                note = f"grounder claimed done; verifier: {check.summary()}"
                update = self._timed(result, "reassess", self.planner.reassess, plan, screen, last_action="(none)",
                                                verifier_report=self._with_loop_note(note))
                result.steps.append(StepRecord(step, active.id, active.description,
                                                None, update.kind.value, note,
                                                check.verdict.value))
                continue

            if not ground.actions:
                # Grounder found nothing. Let the planner decide (revise/scroll/block).
                note = ground.reason or "no groundable action on screen"
                update = self._timed(result, "reassess", self.planner.reassess, plan, screen, last_action="(none)",
                                                verifier_report=self._with_loop_note(note))
                result.steps.append(StepRecord(step, active.id, active.description,
                                                None, update.kind.value, note))
                continue

            # --- execute the grounded action(s) -----------------------------
            for a in ground.actions:
                self.executor.execute(a)
            # Between actions of one step the executor settles briefly (0.4s);
            # before reading the result, give the UI the full 0.8s to land.
            self.executor.execute(Wait(0.4))
            performed = "; ".join(a.describe() for a in ground.actions)
            self._last_action = performed

            # --- perceive again + verify via the planner --------------------
            new_screen = self._timed(result, "perceive", self.perceive)
            report = self._timed(result, "verify", self.verifier.verify,
                                 active, performed, screen, new_screen)
            self._screen = new_screen     # next step starts from this screen
            if self.memory is not None:
                self.memory.observe(new_screen)
            from planner.schema import UpdateKind
            if (report.verdict is Verdict.SUCCESS and report.source == "llm"
                    and report.confidence >= self.FAST_ADVANCE_CONFIDENCE):
                # Verifier is sure the subgoal is met: advance without an LLM
                # planner round-trip (D24). The planner still decides revisions,
                # retries and blocks; this only shortcuts the clear "yes".
                self.planner.advance(plan, reason=f"verifier: {report.reason}")
                result.steps.append(StepRecord(step, active.id, active.description,
                                                performed, "advance", report.summary(),
                                                report.verdict.value))
                continue
            update = self._timed(result, "reassess", self.planner.reassess, plan, new_screen, last_action=performed,
                                            verifier_report=self._with_loop_note(report.summary()))
            # A changing screen means the action did something — that is progress
            # through a multi-step subgoal, not being stuck. Don't let the retry
            # counter accumulate toward "blocked" while the screen keeps moving.
            moved = report.verdict.moved or (
                report.verdict is Verdict.UNCERTAIN
                and report.observation is not None and report.observation.changed)
            if update.kind is UpdateKind.RETRY and plan.active is active and moved:
                active.attempts = 0
            result.steps.append(StepRecord(step, active.id, active.description,
                                            performed, update.kind.value, report.summary(),
                                            report.verdict.value))
        else:
            result.stopped = "max_steps"

        if not result.stopped:
            result.stopped = plan.status.value
        log.info("run ended: %s after %d steps", result.stopped, len(result.steps))
        self._sync_memory(result, synced)
        self._remember(goal, result)
        return result


class _NotifyingList(list):
    """A step list that reports each record as it is appended."""

    def __init__(self, cb: OnStep) -> None:
        super().__init__()
        self._cb = cb

    def append(self, rec) -> None:
        super().append(rec)
        try:
            self._cb(rec)
        except Exception:  # a broken listener must never stop the loop
            log.exception("on_step callback failed")


def _is_tap(action: Action) -> bool:
    from .actions import Tap
    return isinstance(action, Tap)
