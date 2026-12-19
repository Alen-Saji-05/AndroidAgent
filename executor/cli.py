"""Run a full task against a connected device over ADB.

    .venv/Scripts/python.exe -m executor.cli "open settings and turn on wifi"

Ties the whole system together: ADB screencap -> perception -> planner (Gemini)
-> grounding -> ADB input -> verify. Needs a device with USB debugging on, adb
on PATH (or ANDROID_HOME set), and the perception weights + a Gemini key for the
real thing. Sensitive subgoals prompt for confirmation on the terminal.

This is the dev harness. It is intentionally cautious: it prints each grounded
action and, by default, pauses for confirmation on sensitive steps.

`connect_device` and `build_loop` are shared with `executor.server` (the
companion-app bridge), so both entry points run the exact same agent.
"""

from __future__ import annotations

import argparse
import logging
import os
import sys

# Load .env (GEMINI_API_KEY, GEMINI_MODEL, ADB_PATH) so the CLI works with no flags.
try:
    from dotenv import find_dotenv, load_dotenv
    load_dotenv(find_dotenv(usecwd=True), override=False)
except ImportError:
    pass

from .adb import ADBError, SubprocessADB, find_adb


def _confirm(subgoal) -> bool:
    print(f"\n  [CONFIRM] sensitive step {subgoal.id}: {subgoal.description}")
    detail = getattr(subgoal, "confirm_detail", "")
    if detail:
        print(f"  contact: {detail}")
    try:
        return input("  proceed? [y/N] ").strip().lower() in ("y", "yes")
    except EOFError:
        return False


def _choose_contact(candidates):
    """Several contacts fit the name: the user picks, we never guess."""
    print("\n  Which contact do you mean?")
    for i, c in enumerate(candidates, 1):
        print(f"    {i}. {c.shown()}")
    try:
        n = int(input("  number (blank to cancel): ").strip())
    except (ValueError, EOFError):
        return None
    return candidates[n - 1] if 1 <= n <= len(candidates) else None


def add_agent_args(ap: argparse.ArgumentParser) -> None:
    """Options shared by the CLI and the companion-app server."""
    ap.add_argument("--serial", help="target device serial (adb -s); default ADB_SERIAL")
    ap.add_argument("--adb-path", help="full path to adb.exe if it is not on PATH")
    ap.add_argument("--weights", default="weights/icon_detect.pt")
    ap.add_argument("--max-steps", type=int, default=25)
    ap.add_argument("--dry-run", action="store_true",
                    help="ground and print actions but do NOT send them to the device")
    ap.add_argument("--yes", action="store_true",
                    help="auto-approve sensitive steps (DANGEROUS; off by default)")
    ap.add_argument("--save-screens", metavar="DIR", help="save each captured screenshot here")
    ap.add_argument("--grounder", choices=["auto", "llm", "heuristic"], default="auto",
                    help="how to pick actions: 'llm' (Groq), 'heuristic', or 'auto' "
                         "(Groq if GROQ_API_KEY is set, else heuristic)")
    ap.add_argument("--verifier", choices=["auto", "llm", "heuristic"], default="auto",
                    help="how to check each step: 'llm' (Groq), 'heuristic', or 'auto' "
                         "(Groq if GROQ_API_KEY is set, else heuristic)")
    ap.add_argument("--perception", choices=["auto", "tree", "vision"], default="auto",
                    help="screen reading: accessibility tree with vision fallback (auto), "
                         "tree only, or vision only")
    ap.add_argument("--remember", action="store_true",
                    help="long-term memory (opt-in): recall similar past runs and save this one "
                         "to a local file; manage it with `python -m memory`")
    ap.add_argument("--contacts", action="store_true",
                    help="resolve people named in a command ('call Mom') against the phone's "
                         "contacts, read over ADB and matched locally; calls/sends always ask first")
    ap.add_argument("-v", "--verbose", action="store_true")


def connect_device(args) -> SubprocessADB | int:
    """Find adb, connect (wireless if ADB_SERIAL is ip:port), return a client or exit code."""
    serial = args.serial or os.environ.get("ADB_SERIAL")
    adb_path = args.adb_path or find_adb()
    if not adb_path:
        print("error: adb not found. Pass --adb-path, install platform-tools, or set ANDROID_HOME.",
              file=sys.stderr)
        return 2
    try:
        adb = SubprocessADB(serial=serial, adb_path=adb_path)
        devices = adb.devices()
        # Wireless serial (ip:port) not yet connected: try `adb connect` first.
        if serial and ":" in serial and serial not in devices:
            print(f"connecting to {serial} over Wi-Fi...")
            if adb.connect():
                devices = adb.devices()
    except ADBError as e:
        print(f"error: {e}", file=sys.stderr)
        return 2
    if not devices:
        print("error: no device. Connect via USB with debugging on, or set ADB_SERIAL / "
              "--serial to ip:port for wireless (pair once with `adb pair`).",
              file=sys.stderr)
        return 2

    # If the configured serial (e.g. a wireless ip:port that has since dropped)
    # is not actually connected, fall back to a connected device rather than fail.
    if serial and serial not in devices:
        fallback = devices[0] if len(devices) == 1 else None
        print(f"warning: '{serial}' is not connected; using "
              f"{fallback or 'the first available device'} instead.", file=sys.stderr)
        serial = fallback
        adb = SubprocessADB(serial=serial, adb_path=adb_path)

    print(f"using: {serial or devices[0]}  (connected: {', '.join(devices)})")
    return adb


def build_loop(args, adb, *, confirm=None, on_step=None):
    """Assemble perception + planner + grounder + executor into an AgentLoop."""
    # Heavy imports deferred until we know a device is present.
    from perception import ScreenParser
    from planner import Planner
    from .executor import Executor
    from .loop import AgentLoop
    from . import hybrid_perceive

    if args.dry_run:
        class _NoSend(Executor):
            def execute(self, action):
                from .actions import Wait
                if not isinstance(action, Wait):
                    print(f"  [DRY-RUN] would execute: {action.describe()}")
        executor = _NoSend(adb, settle_seconds=0)
    else:
        executor = Executor(adb)

    perceive = hybrid_perceive(
        adb, lambda: ScreenParser(detector=_detector(args.weights)),
        mode=getattr(args, "perception", "auto"), save_dir=args.save_screens)
    if confirm is None:
        confirm = (lambda _s: True) if args.yes else _confirm

    from .grounder import GroqGrounder, HeuristicGrounder, default_grounder
    if args.grounder == "llm":
        grounder = GroqGrounder()
    elif args.grounder == "heuristic":
        grounder = HeuristicGrounder()
    else:
        grounder = default_grounder()
    from verifier import GroqVerifier, HeuristicVerifier, default_verifier
    choice = getattr(args, "verifier", "auto")
    verifier = (GroqVerifier() if choice == "llm" else
                HeuristicVerifier() if choice == "heuristic" else default_verifier())
    print(f"grounder: {type(grounder).__name__} | verifier: {type(verifier).__name__}")

    store = None
    if getattr(args, "remember", False):
        from memory import MemoryStore
        store = MemoryStore()
        print(f"memory: on ({store.path})")
    book = None
    if getattr(args, "contacts", False):
        from memory import ContactBook, load_adb_contacts
        found = load_adb_contacts(adb)
        aliases = store.aliases() if store is not None else {}
        book = ContactBook(found, aliases)
        print(f"contacts: {len(book)} read on this device (matched locally, never sent to a model)")
    return AgentLoop(Planner(), executor, perceive, grounder=grounder,
                     confirm_cb=confirm, max_steps=args.max_steps, on_step=on_step,
                     verifier=verifier, store=store, contacts=book,
                     choose_contact=_choose_contact)


def print_result(result) -> None:
    print("\n--- transcript ---")
    for r in result.steps:
        print(f"  {r.step:>2}. [{r.subgoal_id}] {r.subgoal}")
        print(f"      action: {r.action or '(none)'}   -> {r.update}")
        if r.note:
            print(f"      verify: {r.note}" if r.verdict else f"      note:   {r.note}")
    plan = result.plan.status.value if result.plan else "none"
    print(f"\nended: {result.stopped} | plan: {plan} | steps: {len(result.steps)}")
    if result.stopped == "ambiguous":
        print("note:  more than one contact fits that name and none was chosen, so nothing ran")
    if result.timings:
        print(f"time:  {result.timing_summary()}")


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="executor", description="Run a task on a device via ADB.")
    ap.add_argument("goal", help="natural-language task, e.g. 'open settings and turn on wifi'")
    add_agent_args(ap)
    args = ap.parse_args(argv)

    logging.basicConfig(level=logging.INFO if args.verbose else logging.WARNING,
                        format="%(levelname)s %(name)s: %(message)s")

    adb = connect_device(args)
    if isinstance(adb, int):
        return adb

    result = build_loop(args, adb).run(args.goal)
    print_result(result)
    return 0 if result.stopped in ("done",) else 1


def _detector(weights):
    from perception.detector import DetectorConfig, IconDetector
    return IconDetector(weights=weights, config=DetectorConfig())


if __name__ == "__main__":
    raise SystemExit(main())
