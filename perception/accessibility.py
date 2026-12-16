"""Accessibility-tree perception: `uiautomator dump` XML -> ScreenState.

This is the PRIMARY perception path (D1). The tree comes from Android's
accessibility layer through public APIs — no OS modification — and gives roles,
labels, exact bounds and real checked/enabled state, with no model and no OCR.
On the dev harness it is read over ADB (`uiautomator dump`); on-device the same
tree comes from the AccessibilityService (D18), and this parser's output shape
is what that service will emit.

Vision (pipeline.py) is the fallback for screens where the tree is inadequate:
the dump fails, or the app exposes few or unlabelled nodes (games, canvas or
Flutter-style UIs, some WebViews). `tree_is_adequate` makes that call.

Output is the same `UIElement` / `ScreenState` shape as vision, with
`source="accessibility"`, so the planner, grounder and verifier are unchanged.
"""

from __future__ import annotations

import logging
import re
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from typing import Optional

from .schema import BoundingBox, ElementState, ElementType, ScreenState, UIElement

log = logging.getLogger(__name__)

_BOUNDS = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")
_MAX_LABEL = 80


class TreeError(RuntimeError):
    pass


@dataclass
class _Node:
    cls: str
    text: str
    desc: str
    res_id: str
    package: str
    bounds: Optional[BoundingBox]
    clickable: bool
    long_clickable: bool
    checkable: bool
    checked: bool
    enabled: bool
    selected: bool
    scrollable: bool
    password: bool
    children: list["_Node"] = field(default_factory=list)
    parent: Optional["_Node"] = None

    @property
    def own_label(self) -> str:
        return (self.text or self.desc).strip()

    @property
    def editable(self) -> bool:
        return "EditText" in self.cls or "AutoCompleteTextView" in self.cls

    @property
    def interactable(self) -> bool:
        return self.clickable or self.long_clickable or self.checkable or self.editable


def _flag(n: ET.Element, name: str) -> bool:
    return n.get(name) == "true"


def _bounds(raw: str, w: int, h: int) -> Optional[BoundingBox]:
    m = _BOUNDS.match(raw or "")
    if not m:
        return None
    x1, y1, x2, y2 = (int(v) for v in m.groups())
    # Clip to the screen: nodes scrolled partly off-screen report raw bounds.
    x1, y1, x2, y2 = max(0, x1), max(0, y1), min(w, x2), min(h, y2)
    if x2 - x1 < 2 or y2 - y1 < 2:
        return None          # invisible / scrolled away
    return BoundingBox(x1, y1, x2, y2)


def _build(el: ET.Element, w: int, h: int, parent: Optional[_Node]) -> _Node:
    node = _Node(
        cls=el.get("class", ""), text=el.get("text", ""), desc=el.get("content-desc", ""),
        res_id=el.get("resource-id", ""), package=el.get("package", ""),
        bounds=_bounds(el.get("bounds", ""), w, h),
        clickable=_flag(el, "clickable"), long_clickable=_flag(el, "long-clickable"),
        checkable=_flag(el, "checkable"), checked=_flag(el, "checked"),
        enabled=el.get("enabled", "true") == "true", selected=_flag(el, "selected"),
        scrollable=_flag(el, "scrollable"), password=_flag(el, "password"),
        parent=parent,
    )
    # visible-to-user is present on newer Androids; respect it when it is.
    if el.get("visible-to-user") == "false":
        node.bounds = None
    node.children = [_build(c, w, h, node) for c in el if c.tag == "node"]
    return node


def _screen_size(root: ET.Element) -> tuple[int, int]:
    # Top-level window nodes define the screen. Inner nodes can report bounds
    # past the edge (scrolled content), so they must not stretch it.
    w = h = 0
    for n in (c for c in root if c.tag == "node"):
        m = _BOUNDS.match(n.get("bounds", ""))
        if m:
            _, _, x2, y2 = (int(v) for v in m.groups())
            w, h = max(w, x2), max(h, y2)
    if not w or not h:
        raise TreeError("could not determine screen size from the tree")
    return w, h


def _inside(inner: BoundingBox, outer: BoundingBox) -> bool:
    return (inner.x1 >= outer.x1 and inner.y1 >= outer.y1
            and inner.x2 <= outer.x2 and inner.y2 <= outer.y2)


def _descendant_labels(node: _Node, consumed: set[int]) -> str:
    """Labels of non-interactive descendants: a clickable row with no text of its
    own is labelled by the TextViews inside it. Those descendants are then marked
    consumed so they are not emitted again as separate static text."""
    parts: list[str] = []

    def walk(n: _Node) -> None:
        for c in n.children:
            if c.interactable or c.bounds is None:
                continue          # a nested control keeps its own label
            if c.own_label:
                parts.append(c.own_label)
                consumed.add(id(c))
            walk(c)

    walk(node)
    return " · ".join(dict.fromkeys(parts))[:_MAX_LABEL]


def _type(node: _Node, label: str) -> ElementType:
    c = node.cls
    if node.editable:
        return ElementType.TEXT_FIELD
    if "CheckBox" in c:
        return ElementType.CHECKBOX
    if "Switch" in c or "ToggleButton" in c:
        return ElementType.TOGGLE
    if "RadioButton" in c:
        return ElementType.RADIO
    if "SeekBar" in c or "Slider" in c:
        return ElementType.SLIDER
    if "Spinner" in c:
        return ElementType.DROPDOWN
    if not node.interactable:
        return ElementType.IMAGE if "Image" in c else ElementType.TEXT
    if node.checkable:
        return ElementType.TOGGLE
    if "Tab" in c or (node.parent is not None and "Tab" in node.parent.cls):
        return ElementType.TAB
    parent_cls = node.parent.cls if node.parent is not None else ""
    if "RecyclerView" in parent_cls or "ListView" in parent_cls or "GridView" in parent_cls:
        return ElementType.LIST_ITEM
    if "Image" in c and not node.text:
        return ElementType.ICON
    if "Button" in c or label:
        return ElementType.BUTTON
    return ElementType.ICON


def parse_tree(xml: str) -> ScreenState:
    """uiautomator XML -> ScreenState (source="accessibility")."""
    xml = xml[xml.find("<?xml"):] if "<?xml" in xml else xml   # drop any shell noise
    try:
        root = ET.fromstring(xml)
    except ET.ParseError as e:
        raise TreeError(f"unparseable UI dump: {e}") from e
    w, h = _screen_size(root)
    tops = [_build(n, w, h, None) for n in root if n.tag == "node"]

    consumed: set[int] = set()
    picked: list[tuple[_Node, str]] = []

    def visit(n: _Node) -> None:
        if n.bounds is not None and n.interactable:
            label = n.own_label or _descendant_labels(n, consumed)
            if n.password:
                label = label and "(password field)"   # never surface a password
            picked.append((n, label))
        elif n.bounds is not None and n.own_label and id(n) not in consumed:
            picked.append((n, n.own_label))
        for c in n.children:
            visit(c)

    for t in tops:
        visit(t)

    # A static label already consumed by its parent control may have been
    # visited before the parent claimed it; drop those.
    picked = [(n, lbl) for n, lbl in picked if n.interactable or id(n) not in consumed]
    # Static text drawn inside a control and already part of its label (bottom
    # nav: the "Home" caption sits beside the clickable, not inside it) is a
    # duplicate that only lengthens the planner's digest.
    controls = [(n.bounds, lbl.lower()) for n, lbl in picked if n.interactable and lbl]
    picked = [(n, lbl) for n, lbl in picked
              if n.interactable or not any(_inside(n.bounds, b) and lbl.lower() in cl
                                           for b, cl in controls)]
    picked.sort(key=lambda p: (p[0].bounds.y1, p[0].bounds.x1))

    elements: list[UIElement] = []
    for i, (n, label) in enumerate(picked):
        elements.append(UIElement(
            id=f"e{i}", type=_type(n, label), bounds=n.bounds,
            text=label[:_MAX_LABEL], interactable=n.interactable and n.enabled,
            confidence=1.0, source="accessibility",
            state=ElementState(enabled=n.enabled, selected=n.selected,
                               checked=n.checked if n.checkable else None),
        ))

    packages = [t.package for t in tops if t.package]
    return ScreenState(width=w, height=h, elements=elements, metadata={
        "source": "accessibility",
        "package": packages[-1] if packages else "",
        "node_count": sum(1 for _ in root.iter("node")),
    })


def tree_is_adequate(state: ScreenState) -> tuple[bool, str]:
    """Is this tree good enough to act on, or should we fall back to vision?

    Falling back costs ~6s of vision perception, so only do it when the tree is
    clearly not describing the screen.
    """
    inter = [e for e in state.elements if e.interactable]
    labelled = [e for e in inter if e.text.strip()]
    if not state.elements:
        return False, "empty tree"
    if len(labelled) < 2:
        return False, f"only {len(labelled)} labelled control(s)"
    if len(inter) >= 6 and len(labelled) / len(inter) < 0.4:
        return False, f"poorly labelled: {len(labelled)}/{len(inter)} controls have labels"
    return True, f"{len(labelled)}/{len(inter)} controls labelled"
