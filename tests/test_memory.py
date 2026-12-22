"""Working memory: redaction, screen fingerprints, loop detection, summary bounds."""

from memory import RunMemory, fingerprint, redact_text, short_digest
from memory.run_memory import WINDOW
from perception.schema import (BoundingBox, ElementState, ElementType, ScreenState,
                               UIElement)


def _el(i, text, interactable=True, etype=ElementType.BUTTON):
    return UIElement(id=f"e{i}", type=etype, bounds=BoundingBox(0, i * 10, 50, i * 10 + 8),
                     text=text, interactable=interactable, source="accessibility",
                     state=ElementState())


def _screen(*texts, package="com.x", extra=None):
    els = [_el(i, t) for i, t in enumerate(texts)]
    if extra:
        els += extra
    return ScreenState(1080, 2400, els, {"package": package})


# --- redaction -----------------------------------------------------------------

def test_redacts_otp_card_and_password():
    assert "482913" not in redact_text("Your code is 482913")
    assert "4111" not in redact_text("card 4111 1111 1111 1111 exp")
    assert "hunter2" not in redact_text("password: hunter2")
    assert "+91 98765 43210" not in redact_text("call +91 98765 43210")


def test_redaction_keeps_ordinary_text_and_years():
    assert redact_text("Open Chrome and search 2024 results") == "Open Chrome and search 2024 results"


def test_redaction_truncates():
    assert len(redact_text("a" * 500, 40)) <= 40


# --- fingerprint -----------------------------------------------------------------

def test_fingerprint_ignores_ids_coordinates_and_volatile_digits():
    a = _screen("Search", "Home", "12:01")
    b = _screen("Home", "Search", "12:02")        # reordered, clock changed
    assert fingerprint(a) == fingerprint(b)


def test_fingerprint_differs_across_screens_and_packages():
    assert fingerprint(_screen("Search", "Home")) != fingerprint(_screen("Pay", "Cancel"))
    assert fingerprint(_screen("Search", package="a")) != fingerprint(_screen("Search", package="b"))


def test_fingerprint_ignores_long_content_labels():
    a = _screen("Search", "Breaking: something happened today in the city")
    b = _screen("Search", "A completely different headline appears right here")
    assert fingerprint(a) == fingerprint(b)


def test_digest_is_redacted_and_short():
    d = short_digest(_screen("Send 482913", "OK"))
    assert "482913" not in d and "OK" in d


# --- run memory -------------------------------------------------------------------

def test_loop_detected_after_three_visits_to_same_screen():
    m = RunMemory("goal")
    s1, s2 = _screen("A"), _screen("B")
    for s in (s1, s2, s1, s2, s1):
        m.observe(s)
    assert m.looping()
    assert "same screen" in m.loop_note()


def test_staying_on_one_screen_is_not_a_loop():
    m = RunMemory("goal")
    s = _screen("A")
    for _ in range(5):
        m.observe(s)           # no change: one visit
    assert not m.looping() and m.loop_note() == ""


def test_window_and_summary_are_bounded():
    m = RunMemory("goal")
    for i in range(30):
        m.record(i, "sub", "tap " + "x" * 200, "retry")
    assert len(m.steps) == WINDOW
    assert len(m.summary(max_chars=120)) <= 120


def test_stored_steps_are_redacted():
    m = RunMemory("pay with password: hunter2")
    m.record(1, "enter code 482913", "type 482913", "advance")
    assert "hunter2" not in m.goal
    assert "482913" not in m.steps[0].action and "482913" not in m.steps[0].subgoal
