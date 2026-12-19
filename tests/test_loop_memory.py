"""The loop feeds working memory and passes its summary to the grounder."""

from executor.grounder import GroundResult
from executor.loop import AgentLoop
from perception.schema import BoundingBox, ElementState, ElementType, ScreenState, UIElement
from planner import NullPlanner, Planner


def _screen(text):
    el = UIElement(id="e0", type=ElementType.BUTTON, bounds=BoundingBox(0, 0, 50, 20), text=text,
                   interactable=True, source="accessibility", state=ElementState())
    return ScreenState(1080, 2400, [el], {"package": "com.x"})


class _SpyGrounder:
    def __init__(self):
        self.seen = []

    def ground(self, subgoal, screen, last_action=""):
        self.seen.append(last_action)
        return GroundResult(done=True, reason="spy")


def test_memory_is_created_per_run_and_off_switch_works():
    from executor.actions import Wait
    from executor.executor import Executor
    from executor.adb import FakeADB

    def build(enabled):
        return AgentLoop(Planner(NullPlanner()), Executor(FakeADB()), lambda: _screen("Go"),
                         grounder=_SpyGrounder(), memory_enabled=enabled, max_steps=3)

    on = build(True)
    on.run("open the thing")
    assert on.memory is not None and on.memory.goal == "open the thing"

    off = build(False)
    off.run("open the thing")
    assert off.memory is None
