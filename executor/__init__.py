"""Executor + Phase 0 control loop: drive a real device over ADB.

The dev harness that ties perception + planner into a working perceive -> plan
-> ground -> execute -> verify loop, without the Android app. On-device the same
Action model will be issued via AccessibilityService instead of ADB.

    from executor import AgentLoop, Executor, SubprocessADB, adb_perceive
"""

from .actions import (
    Action, KeyPress, LaunchApp, LongPress, Swipe, Tap, TypeText, Wait,
    KEY_BACK, KEY_HOME, KEY_ENTER,
)
from .adb import ADBClient, ADBError, FakeADB, SubprocessADB, find_adb
from .executor import Executor
from .grounding import ground
from .grounder import (
    Grounder, GrounderError, GroqGrounder, HeuristicGrounder, default_grounder,
)
from .loop import AgentLoop, ConfirmCb, Perceive, RunResult, StepRecord, deny

__all__ = [
    "Action", "KeyPress", "LaunchApp", "LongPress", "Swipe", "Tap", "TypeText", "Wait",
    "KEY_BACK", "KEY_HOME", "KEY_ENTER",
    "ADBClient", "ADBError", "FakeADB", "SubprocessADB", "find_adb",
    "Executor", "ground",
    "Grounder", "GrounderError", "GroqGrounder", "HeuristicGrounder", "default_grounder",
    "AgentLoop", "ConfirmCb", "Perceive", "RunResult", "StepRecord", "deny",
    "adb_perceive", "hybrid_perceive",
]


def adb_perceive(adb, parser, *, save_dir=None):
    """Build a `perceive` callable: ADB screencap -> perception ScreenState.

    Imported lazily inside so `executor` stays importable without torch/perception
    installed (tests inject their own stub perceive instead).
    """
    import io
    from pathlib import Path
    import numpy as np
    import cv2

    counter = {"n": 0}

    def perceive():
        png = adb.screencap()
        arr = cv2.imdecode(np.frombuffer(png, np.uint8), cv2.IMREAD_COLOR)
        if arr is None:
            raise RuntimeError("failed to decode device screenshot")
        if save_dir:
            counter["n"] += 1
            p = Path(save_dir) / f"screen_{counter['n']:03d}.png"
            p.parent.mkdir(parents=True, exist_ok=True)
            cv2.imwrite(str(p), arr)
        return parser.parse(arr)

    return perceive


def hybrid_perceive(adb, vision_parser_factory, *, mode="auto", save_dir=None):
    """Build a `perceive` callable: accessibility tree first, vision as fallback.

    mode:
      "auto"   — tree when it is adequate, else vision (the default; D1, D26).
      "tree"   — tree only; raise if the dump fails.
      "vision" — screenshot + detector + OCR only (the pre-D26 behaviour).

    Vision is the FALLBACK for screens with a missing or poorly labelled tree
    (games, canvas UIs, some WebViews). The vision parser is built lazily, so a
    run that never needs it never loads torch or OCR models.
    """
    import logging
    from perception.accessibility import TreeError, parse_tree, tree_is_adequate
    from .adb import ADBError

    log = logging.getLogger(__name__)
    vision = {"perceive": None}

    def vision_perceive():
        if vision["perceive"] is None:
            vision["perceive"] = adb_perceive(adb, vision_parser_factory(), save_dir=save_dir)
        state = vision["perceive"]()
        state.metadata.setdefault("source", "vision")
        return state

    def perceive():
        if mode == "vision":
            return vision_perceive()
        try:
            state = parse_tree(adb.dump_ui())
        except (ADBError, TreeError) as e:
            if mode == "tree":
                raise
            log.info("accessibility tree unavailable (%s); using vision", e)
            state = vision_perceive()
            state.metadata["fallback_reason"] = str(e)[:120]
            return state
        ok, why = tree_is_adequate(state)
        if ok or mode == "tree":
            log.info("perceived via accessibility tree (%s)", why)
            return state
        # Explicit vision fallback: the tree does not describe this screen well.
        log.info("accessibility tree inadequate (%s); using vision", why)
        state = vision_perceive()
        state.metadata["fallback_reason"] = why
        return state

    return perceive
