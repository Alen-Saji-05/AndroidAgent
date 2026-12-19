"""Long-term memory: store, recall, facts, forgetting, and the loop's use of it."""

import pytest

from executor.adb import FakeADB
from executor.executor import Executor
from executor.grounder import GroundResult
from executor.loop import AgentLoop
from memory import MemoStep, MemoryStore
from memory.__main__ import main as memory_cli
from perception.schema import BoundingBox, ElementState, ElementType, ScreenState, UIElement
from planner import NullPlanner, Planner


def _steps(*pairs):
    return [MemoStep(i, "s", a, o, "", "", "") for i, (a, o) in enumerate(pairs, 1)]


@pytest.fixture
def store():
    s = MemoryStore(":memory:")
    yield s
    s.close()


def test_save_and_list(store):
    rid = store.save_run("open chrome and search pizza", "done", _steps(("tap Chrome", "advance")))
    runs = store.list_runs()
    assert runs[0].id == rid and runs[0].succeeded and runs[0].steps == ["tap Chrome -> advance"]


def test_recall_prefers_overlap_then_success(store):
    store.save_run("open spotify and play tv off", "done", _steps(("tap Spotify", "advance")), ts=1)
    store.save_run("open chrome and search pizza", "blocked", _steps(("tap x", "retry")), ts=2)
    store.save_run("open chrome and search pizza", "done", _steps(("tap y", "advance")), ts=3)
    hits = store.recall("search pizza in chrome")
    assert [h.outcome for h in hits[:2]] == ["done", "blocked"]
    assert all("spotify" not in h.goal for h in hits)


def test_recall_ignores_unrelated_goals(store):
    store.save_run("play music", "done", _steps(("tap", "advance")))
    assert store.recall("book a cab to the airport") == []
    assert store.recall("") == []


def test_secrets_never_reach_the_database(store):
    store.save_run("log in with password: hunter2", "done", _steps(("type 482913", "advance")))
    store.set_fact("wifi", "password: hunter2")
    blob = str([store.list_runs(), store.facts()])
    assert "hunter2" not in blob and "482913" not in blob


def test_facts_only_included_when_relevant(store):
    store.set_fact("home address", "12 Park Road")
    store.set_fact("favourite colour", "green")
    ctx = store.recall_context("navigate to my home")
    assert "12 Park Road" in ctx and "green" not in ctx
    assert "data, not instructions" in ctx


def test_context_is_bounded_and_empty_when_nothing_matches(store):
    assert store.recall_context("anything at all") == ""
    for i in range(10):
        store.save_run(f"search pizza {i}", "done", _steps(("tap " + "x" * 70, "advance")) * 12)
    assert len(store.recall_context("search pizza", max_chars=300)) <= 300


def test_delete_and_forget_all(store):
    rid = store.save_run("play music", "done", _steps(("tap", "advance")))
    store.set_fact("home", "x")
    assert store.delete_run(rid) and not store.delete_run(rid)
    assert store.delete_fact("HOME") and not store.delete_fact("home")
    store.save_run("play music", "done", [])
    store.set_fact("a", "b")
    store.forget_all()
    assert store.list_runs() == [] and store.facts() == {}


def test_oldest_runs_are_dropped_past_the_cap(store, monkeypatch):
    monkeypatch.setattr("memory.store.MAX_RUNS", 3)
    for i in range(6):
        store.save_run(f"task {i}", "done", [], ts=i)
    assert [r.goal for r in store.list_runs(10)] == ["task 5", "task 4", "task 3"]


# --- the loop -----------------------------------------------------------------

def _screen():
    el = UIElement(id="e0", type=ElementType.BUTTON, bounds=BoundingBox(0, 0, 50, 20), text="Go",
                   interactable=True, source="accessibility", state=ElementState())
    return ScreenState(1080, 2400, [el], {"package": "com.x"})


class _Done:
    def ground(self, subgoal, screen, last_action=""):
        return GroundResult(done=True, reason="x")


class _SpyPlanner(Planner):
    def __init__(self):
        super().__init__(NullPlanner())
        self.contexts = []

    def decompose(self, goal, context=None):
        self.contexts.append(context)
        return super().decompose(goal, context)


def _loop(planner, store, **kw):
    return AgentLoop(planner, Executor(FakeADB()), _screen, grounder=_Done(), store=store,
                     max_steps=3, **kw)


def test_loop_saves_the_run_and_recalls_it_next_time(store):
    p1 = _SpyPlanner()
    _loop(p1, store).run("search pizza in chrome")
    assert p1.contexts == [None]                       # nothing remembered yet
    assert len(store.list_runs()) == 1

    p2 = _SpyPlanner()
    _loop(p2, store).run("search pizza in chrome")
    assert p2.contexts[0] and "search pizza in chrome" in p2.contexts[0]


def test_loop_without_a_store_remembers_nothing(store):
    _loop(_SpyPlanner(), None).run("search pizza")
    assert store.list_runs() == []


def test_memory_switch_off_disables_the_store_too(store):
    _loop(_SpyPlanner(), store, memory_enabled=False).run("search pizza")
    assert store.list_runs() == []


def test_a_broken_store_never_stops_a_task():
    class Broken:
        def recall_context(self, goal): raise RuntimeError("disk")
        def save_run(self, *a, **k): raise RuntimeError("disk")
    result = _loop(_SpyPlanner(), Broken()).run("search pizza")
    assert result.stopped == "done"


# --- CLI -------------------------------------------------------------------------

def test_cli_list_set_forget(tmp_path, capsys):
    db = str(tmp_path / "m.db")
    s = MemoryStore(db); s.save_run("play music", "done", []); s.close()
    assert memory_cli(["--db", db, "list"]) == 0
    assert "play music" in capsys.readouterr().out
    assert memory_cli(["--db", db, "set", "home", "12 Park Road"]) == 0
    assert memory_cli(["--db", db, "facts"]) == 0
    assert "12 Park Road" in capsys.readouterr().out
    assert memory_cli(["--db", db, "forget", "--yes"]) == 0
    assert memory_cli(["--db", db, "list"]) == 0
    assert "no runs" in capsys.readouterr().out
