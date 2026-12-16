"""Accessibility-tree perception: parser, adequacy check, hybrid perceive, ADB dump.

Synthetic XML only — no device, and nothing captured from a real phone.
"""

import subprocess
from types import SimpleNamespace

import pytest

from executor import FakeADB, hybrid_perceive
from executor.adb import ADBError, SubprocessADB
from perception.accessibility import TreeError, parse_tree, tree_is_adequate
from perception.schema import ElementType, ScreenState


def node(cls, bounds, text="", desc="", children="", **flags):
    attrs = " ".join(f'{k.replace("_", "-")}="{str(v).lower()}"' for k, v in flags.items())
    return (f'<node class="android.widget.{cls}" text="{text}" content-desc="{desc}" '
            f'package="com.example.cab" bounds="{bounds}" {attrs}>{children}</node>')


def tree(*nodes):
    root = node("FrameLayout", "[0,0][1080,2400]", children="".join(nodes))
    return f"<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">{root}</hierarchy>"


CAB = tree(
    node("TextView", "[40,100][600,180]", text="Book a ride"),
    node("EditText", "[40,300][1040,420]", text="", clickable=True, focusable=True),
    # clickable row with no text of its own: labelled by its child TextViews
    node("LinearLayout", "[0,500][1080,700]", clickable=True, children=(
        node("TextView", "[40,520][500,580]", text="Mini") +
        node("TextView", "[40,600][500,660]", text="₹250"))),
    node("CheckBox", "[40,800][1040,900]", text="Share trip", checkable=True, checked=True,
         clickable=True),
    node("EditText", "[40,1000][1040,1100]", text="hunter2", password=True, clickable=True),
    node("ImageButton", "[960,100][1040,180]", desc="Menu", clickable=True),
    node("Button", "[40,2200][1040,2350]", text="Confirm booking", clickable=True),
    node("Button", "[40,2600][1040,2700]", text="Off screen", clickable=True),  # below screen
    node("Button", "[40,1200][1040,1300]", text="Hidden", clickable=True, visible_to_user=False),
)


def by_text(state, text):
    return next(e for e in state.elements if e.text == text)


# ----- parser -----------------------------------------------------------------
def test_parses_types_labels_and_bounds():
    s = parse_tree(CAB)
    assert (s.width, s.height) == (1080, 2400)
    assert s.metadata["source"] == "accessibility" and s.metadata["package"] == "com.example.cab"
    confirm = by_text(s, "Confirm booking")
    assert confirm.type is ElementType.BUTTON and confirm.center == (540, 2275)
    assert confirm.source == "accessibility" and confirm.confidence == 1.0
    assert by_text(s, "Menu").type is ElementType.ICON          # content-desc label
    assert by_text(s, "Book a ride").interactable is False


def test_row_labelled_by_children_without_duplicates():
    s = parse_tree(CAB)
    row = by_text(s, "Mini · ₹250")
    assert row.interactable
    assert not any(e.text in ("Mini", "₹250") for e in s.elements)


def test_real_checked_state_and_text_field():
    s = parse_tree(CAB)
    cb = by_text(s, "Share trip")
    assert cb.type is ElementType.CHECKBOX and cb.state.checked is True
    fields = [e for e in s.elements if e.type is ElementType.TEXT_FIELD]
    assert len(fields) == 2


def test_password_text_never_surfaced():
    s = parse_tree(CAB)
    assert not any("hunter2" in e.text for e in s.elements)
    assert any(e.text == "(password field)" for e in s.elements)


def test_offscreen_and_invisible_dropped():
    texts = {e.text for e in parse_tree(CAB).elements}
    assert "Off screen" not in texts and "Hidden" not in texts


def test_reading_order_ids():
    s = parse_tree(CAB)
    ys = [e.bounds.y1 for e in s.elements]
    assert ys == sorted(ys) and [e.id for e in s.elements] == [f"e{i}" for i in range(len(ys))]


def test_caption_inside_control_not_duplicated():
    xml = tree(node("FrameLayout", "[0,2200][270,2400]", desc="Home", clickable=True),
               node("TextView", "[60,2330][210,2380]", text="Home"),
               node("TextView", "[40,100][600,180]", text="Home"))   # elsewhere: kept
    homes = [e for e in parse_tree(xml).elements if e.text == "Home"]
    assert len(homes) == 2 and sum(e.interactable for e in homes) == 1


def test_garbage_raises_tree_error():
    with pytest.raises(TreeError):
        parse_tree("ERROR: could not get idle state.")


# ----- adequacy ---------------------------------------------------------------
def test_adequacy():
    assert tree_is_adequate(parse_tree(CAB))[0]
    assert not tree_is_adequate(ScreenState(1080, 2400, []))[0]
    unlabelled = tree(*[node("View", f"[0,{i*100}][100,{i*100+90}]", clickable=True)
                        for i in range(8)], node("Button", "[0,900][100,990]", text="OK",
                                                  clickable=True))
    ok, why = tree_is_adequate(parse_tree(unlabelled))
    assert not ok and "label" in why


# ----- hybrid perceive --------------------------------------------------------
class _Vision:
    def __init__(self):
        self.built = 0

    def factory(self):
        self.built += 1
        return SimpleNamespace(parse=lambda img: ScreenState(1080, 2400, []))


@pytest.fixture
def no_decode(monkeypatch):
    import cv2, numpy as np
    monkeypatch.setattr(cv2, "imdecode", lambda *a, **k: np.zeros((10, 10, 3), np.uint8))


def test_tree_used_and_vision_never_built():
    v = _Vision()
    s = hybrid_perceive(FakeADB(ui_xml=CAB), v.factory)()
    assert s.metadata["source"] == "accessibility" and v.built == 0


def test_falls_back_to_vision_when_dump_fails(no_decode):
    v = _Vision()
    s = hybrid_perceive(FakeADB(ui_xml=None), v.factory)()
    assert s.metadata["source"] == "vision" and v.built == 1
    assert "fallback_reason" in s.metadata


def test_falls_back_when_tree_inadequate(no_decode):
    v = _Vision()
    sparse = tree(node("View", "[0,0][1080,2400]", clickable=True))
    s = hybrid_perceive(FakeADB(ui_xml=sparse), v.factory)()
    assert s.metadata["source"] == "vision"


def test_tree_mode_raises_instead_of_falling_back():
    with pytest.raises(ADBError):
        hybrid_perceive(FakeADB(ui_xml=None), _Vision().factory, mode="tree")()


def test_vision_mode_skips_tree(no_decode):
    adb = FakeADB(ui_xml=CAB)
    hybrid_perceive(adb, _Vision().factory, mode="vision")()
    assert ("dump_ui",) not in adb.commands


# ----- SubprocessADB.dump_ui ---------------------------------------------------
def _adb(monkeypatch, out):
    monkeypatch.setattr(subprocess, "run",
                        lambda cmd, **kw: SimpleNamespace(returncode=0, stdout=out.encode(), stderr=b""))
    return SubprocessADB(serial="R58M", adb_path="adb")


def test_dump_ui_returns_xml(monkeypatch):
    assert _adb(monkeypatch, CAB).dump_ui().startswith("<?xml")


def test_dump_ui_error_raises(monkeypatch):
    with pytest.raises(ADBError):
        _adb(monkeypatch, "ERROR: could not get idle state.").dump_ui()
