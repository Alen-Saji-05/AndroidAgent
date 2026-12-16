package com.group17.agent.core

/*
 * Accessibility tree -> Screen. Port of perception/accessibility.py (D26).
 *
 * Works on RawNode, a plain snapshot of AccessibilityNodeInfo taken by the
 * service, so the parsing rules are unit-testable without a device.
 */

data class RawNode(
    val cls: String,
    val text: String = "",
    val desc: String = "",
    val packageName: String = "",
    val bounds: Bounds?,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val enabled: Boolean = true,
    val editable: Boolean = false,
    val password: Boolean = false,
    val visible: Boolean = true,
    val children: List<RawNode> = emptyList(),
) {
    val ownLabel get() = text.ifBlank { desc }.trim()
    val isEditable get() = editable || "EditText" in cls || "AutoCompleteTextView" in cls
    val interactable get() = clickable || longClickable || checkable || isEditable
}

object TreeParser {
    private const val MAX_LABEL = 80

    fun parse(root: RawNode, screenW: Int, screenH: Int): Screen {
        val picked = mutableListOf<Triple<RawNode, String, RawNode?>>()   // node, label, parent
        val consumed = HashSet<RawNode>()

        fun visit(n: RawNode, parent: RawNode?) {
            val b = clip(n, screenW, screenH)
            if (b != null && n.interactable) {
                var label = n.ownLabel.ifBlank { descendantLabels(n, consumed, screenW, screenH) }
                if (n.password) label = if (label.isNotBlank()) "(password field)" else ""
                picked += Triple(n, label, parent)
            } else if (b != null && n.ownLabel.isNotBlank() && n !in consumed) {
                picked += Triple(n, n.ownLabel, parent)
            }
            n.children.forEach { visit(it, n) }
        }
        visit(root, null)

        var kept = picked.filter { (n, _, _) -> n.interactable || n !in consumed }
        // Captions inside a control and already in its label are duplicates.
        val controls = kept.filter { it.first.interactable && it.second.isNotBlank() }
            .map { clip(it.first, screenW, screenH)!! to it.second.lowercase() }
        kept = kept.filter { (n, label, _) ->
            n.interactable || controls.none { (b, cl) ->
                clip(n, screenW, screenH)!!.inside(b) && label.lowercase() in cl
            }
        }
        val sorted = kept.sortedWith(compareBy({ clip(it.first, screenW, screenH)!!.y1 },
                                                { clip(it.first, screenW, screenH)!!.x1 }))
        val elements = sorted.mapIndexed { i, (n, label, parent) ->
            UiElement(
                id = "e$i", type = typeOf(n, label, parent),
                bounds = clip(n, screenW, screenH)!!, text = label.take(MAX_LABEL),
                interactable = n.interactable && n.enabled, enabled = n.enabled,
                checked = if (n.checkable) n.checked else null,
            )
        }
        return Screen(screenW, screenH, elements, root.packageName)
    }

    private fun clip(n: RawNode, w: Int, h: Int): Bounds? {
        if (!n.visible) return null
        val b = n.bounds ?: return null
        val c = Bounds(maxOf(0, b.x1), maxOf(0, b.y1), minOf(w, b.x2), minOf(h, b.y2))
        return if (c.width < 2 || c.height < 2) null else c
    }

    /** A clickable row with no text is labelled by its non-interactive descendants. */
    private fun descendantLabels(n: RawNode, consumed: MutableSet<RawNode>, w: Int, h: Int): String {
        val parts = LinkedHashSet<String>()
        fun walk(x: RawNode) {
            for (c in x.children) {
                if (c.interactable || clip(c, w, h) == null) continue
                if (c.ownLabel.isNotBlank()) { parts += c.ownLabel; consumed += c }
                walk(c)
            }
        }
        walk(n)
        return parts.joinToString(" · ").take(MAX_LABEL)
    }

    private fun typeOf(n: RawNode, label: String, parent: RawNode?): ElementType {
        val c = n.cls
        return when {
            n.isEditable -> ElementType.TEXT_FIELD
            "CheckBox" in c -> ElementType.CHECKBOX
            "Switch" in c || "ToggleButton" in c -> ElementType.TOGGLE
            "RadioButton" in c -> ElementType.RADIO
            "SeekBar" in c || "Slider" in c -> ElementType.SLIDER
            "Spinner" in c -> ElementType.DROPDOWN
            !n.interactable -> if ("Image" in c) ElementType.IMAGE else ElementType.TEXT
            n.checkable -> ElementType.TOGGLE
            "Tab" in c || (parent?.cls?.contains("Tab") == true) -> ElementType.TAB
            parent != null && listOf("RecyclerView", "ListView", "GridView").any { it in parent.cls } ->
                ElementType.LIST_ITEM
            "Image" in c && n.text.isBlank() -> ElementType.ICON
            "Button" in c || label.isNotBlank() -> ElementType.BUTTON
            else -> ElementType.ICON
        }
    }

    /** Same thresholds as tree_is_adequate in Python. */
    fun adequate(s: Screen): Pair<Boolean, String> {
        val inter = s.elements.filter { it.interactable }
        val labelled = inter.filter { it.text.isNotBlank() }
        return when {
            s.elements.isEmpty() -> false to "empty tree"
            labelled.size < 2 -> false to "only ${labelled.size} labelled control(s)"
            inter.size >= 6 && labelled.size.toDouble() / inter.size < 0.4 ->
                false to "poorly labelled: ${labelled.size}/${inter.size} controls have labels"
            else -> true to "${labelled.size}/${inter.size} controls labelled"
        }
    }

    /** Planner digest, as planner/digest.py. */
    fun digest(s: Screen, max: Int = 60): String {
        if (s.elements.isEmpty()) return "(screen appears empty or unreadable)"
        val lines = s.elements.take(max).map { e ->
            val label = if (e.text.isNotBlank()) " \"${e.text}\"" else ""
            val flag = if (e.interactable) "" else " (read-only)"
            val state = when (e.checked) { null -> ""; true -> " [checked]"; false -> " [unchecked]" }
            "[${e.id}] ${e.type.value}$label$flag$state"
        }
        return "Screen ${s.width}x${s.height}, ${s.elements.size} elements:\n" + lines.joinToString("\n")
    }

    /** Grounder digest with tap centre and vertical zone, as digest_for_grounding. */
    fun groundingDigest(s: Screen, max: Int = 80): String {
        if (s.elements.isEmpty()) return "(no elements detected)"
        val lines = s.elements.take(max).map { e ->
            val frac = if (s.height > 0) e.bounds.centerY.toDouble() / s.height else 0.0
            val zone = if (frac < 0.2) "top" else if (frac > 0.85) "bottom" else "mid"
            val label = if (e.text.isNotBlank()) " \"${e.text}\"" else ""
            val tag = if (e.interactable) "" else " (read-only)"
            "[${e.id}] ${e.type.value}$label$tag @(${e.bounds.centerX},${e.bounds.centerY},$zone)"
        }
        return "Screen ${s.width}x${s.height}:\n" + lines.joinToString("\n")
    }
}
