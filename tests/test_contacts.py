"""Contacts: local matching, ambiguity, aliases, and the loop's approval guarantee."""

from executor.adb import FakeADB
from executor.executor import Executor
from executor.grounder import GroundResult
from executor.loop import AgentLoop
from memory import (Contact, ContactBook, MemoryStore, has_contact_intent, is_reaching_step,
                    load_adb_contacts)
from memory.contacts import parse_contacts_query
from perception.schema import BoundingBox, ElementState, ElementType, ScreenState, UIElement
from planner import NullPlanner, Planner
from planner.schema import Plan, PlanStatus, Subgoal

BOOK = ContactBook([
    Contact("Rahul Kumar", ["+919876543210"]),
    Contact("Rahul Menon", ["+919811122233"]),
    Contact("Mother", ["+919800000001", "+919800000002"]),
    Contact("Anita Sharma", ["+911234567890"]),
    Contact("José Álvarez", ["+34600111222"]),
], aliases={"mom": "Mother"})


def test_intent_gate():
    assert has_contact_intent("call Anita") and has_contact_intent("text Rahul I'm late")
    assert not has_contact_intent("open chrome and search pizza")


def test_no_match_without_intent_even_if_a_name_appears():
    assert BOOK.resolve("search for anita sharma on chrome").kind == "none"


def test_full_name_is_exact():
    r = BOOK.resolve("call Rahul Kumar")
    assert r.kind == "one" and r.contact.name == "Rahul Kumar"


def test_first_name_alone_is_ambiguous_with_two_rahuls():
    r = BOOK.resolve("message Rahul hello")
    assert r.kind == "ambiguous" and {c.name for c in r.contacts} == {"Rahul Kumar", "Rahul Menon"}


def test_first_name_alone_is_fine_when_unique():
    assert BOOK.resolve("call Anita").contact.name == "Anita Sharma"


def test_alias_set_by_the_user():
    assert BOOK.resolve("call mom").contact.name == "Mother"


def test_alias_beats_ambiguity_and_is_not_inferred():
    assert BOOK.resolve("call my mother").contact.name == "Mother"      # by name
    assert ContactBook(BOOK.contacts).resolve("call mom").kind == "none"  # no alias, no guess


def test_misheard_name_one_typo_and_accents():
    assert BOOK.resolve("call Anitha").contact.name == "Anita Sharma"
    assert BOOK.resolve("call Jose").contact.name == "José Álvarez"


def test_unknown_name_is_none():
    assert BOOK.resolve("call Zachary").kind == "none"


def test_duplicate_rows_merge_into_one_contact():
    b = ContactBook([Contact("Anita", ["1"]), Contact("anita", ["2"]), Contact("Anita", ["1"])])
    assert len(b) == 1 and b.contacts[0].numbers == ["1", "2"]


def test_shown_has_name_and_numbers_for_the_user_only():
    assert BOOK.resolve("call mother").contact.shown() == "Mother · +919800000001 / +919800000002"


def test_reaching_steps():
    assert is_reaching_step("Tap the Call button") and is_reaching_step("Send the message")
    assert not is_reaching_step("Open the Phone app") and not is_reaching_step("Type the text")


def test_parse_and_load_over_adb():
    out = ("Row: 0 display_name=Mom, data1=+91 98765 43210\n"
           "Row: 1 display_name=Bob, data1=(555) 010-9999\nnoise\n")
    got = parse_contacts_query(out)
    assert [(c.name, c.numbers) for c in got] == [("Mom", ["+919876543210"]), ("Bob", ["5550109999"])]

    class _A:
        def shell(self, *a): return out
    assert len(load_adb_contacts(_A())) == 2

    class _Bad:
        def shell(self, *a): raise RuntimeError("denied")
    assert load_adb_contacts(_Bad()) == []


def test_aliases_in_store_are_kept_apart_from_facts(tmp_path):
    s = MemoryStore(":memory:")
    s.set_alias("Mom", "Mother")
    assert s.aliases() == {"mom": "Mother"} and s.facts() == {}
    assert "Mother" not in s.recall_context("call mom")        # never recalled into a prompt
    assert s.delete_alias("MOM") and s.aliases() == {}
    s.set_alias("dad", "Father"); s.forget_all()
    assert s.aliases() == {}


# --- the loop ----------------------------------------------------------------------

def _screen():
    el = UIElement(id="e0", type=ElementType.BUTTON, bounds=BoundingBox(0, 0, 50, 20), text="Go",
                   interactable=True, source="accessibility", state=ElementState())
    return ScreenState(1080, 2400, [el], {"package": "com.x"})


class _Done:
    def ground(self, subgoal, screen, last_action=""):
        return GroundResult(done=True, reason="x")


class _Planner(Planner):
    """Plans: open Phone, then Call (the model did NOT flag it sensitive)."""
    def __init__(self):
        super().__init__(NullPlanner())
        self.contexts = []

    def decompose(self, goal, context=None):
        self.contexts.append(context)
        return Plan(goal, [Subgoal("s0", "Open the Phone app"), Subgoal("s1", "Tap the Call button")],
                    status=PlanStatus.IN_PROGRESS)


def _loop(book, confirm, choose=None, planner=None):
    return AgentLoop(planner or _Planner(), Executor(FakeADB()), _screen, grounder=_Done(),
                     confirm_cb=confirm, contacts=book, choose_contact=choose, max_steps=6)


def test_planner_gets_the_name_never_the_number():
    p = _Planner()
    _loop(BOOK, lambda s: True, planner=p).run("call Anita")
    assert 'Anita Sharma' in p.contexts[0]
    assert "1234567890" not in p.contexts[0]


def test_call_step_is_gated_even_if_the_model_did_not_flag_it():
    asked = []

    def deny(sg):
        asked.append((sg.description, getattr(sg, "confirm_detail", "")))
        return False

    r = _loop(BOOK, deny).run("call Anita")
    assert r.stopped == "denied"
    assert asked == [("Tap the Call button", "Anita Sharma · +911234567890")]


def test_approved_call_runs_and_is_asked_only_once():
    asked = []
    r = _loop(BOOK, lambda sg: asked.append(sg.id) or True).run("call Anita")
    assert r.stopped == "done" and asked == ["s1"]


def test_ambiguous_name_stops_unless_the_user_chooses():
    p = _Planner()
    r = _loop(BOOK, lambda s: True, planner=p).run("message Rahul hi")
    assert r.stopped == "ambiguous" and r.plan is None and p.contexts == []

    seen = []
    pick = lambda cs: seen.append([c.name for c in cs]) or cs[1]
    p2 = _Planner()
    _loop(BOOK, lambda s: True, choose=pick, planner=p2).run("message Rahul hi")
    assert sorted(seen[0]) == ["Rahul Kumar", "Rahul Menon"]
    assert "Rahul" in p2.contexts[0]


def test_no_contacts_means_the_loop_is_unchanged():
    asked = []
    r = _loop(None, lambda sg: asked.append(sg.id) or True).run("call Anita")
    assert r.stopped == "done" and asked == []
