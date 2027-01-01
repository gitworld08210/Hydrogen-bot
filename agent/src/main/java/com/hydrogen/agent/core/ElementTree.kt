package com.hydrogen.agent.core

/** The parts of an accessibility node that decide what the model sees. */
interface UiNode {
    val visible: Boolean
    val clickable: Boolean
    val longClickable: Boolean
    val editable: Boolean
    val checkable: Boolean
    val scrollable: Boolean
    val password: Boolean

    /** Text or content description; always "" for password fields. */
    val label: String
    val children: List<UiNode>
}

private val UiNode.actionable get() = clickable || longClickable || editable || checkable
private val UiNode.interactive get() = actionable || scrollable

object ElementTree {
    private const val MAX_DEPTH = 50
    private const val MAX_NODES = 3000

    /**
     * Walks the tree and calls [add] for each node worth listing, with the name to show.
     * A clickable row usually keeps its name in child text views: the row takes that name and the
     * texts aren't listed again, but buttons nested inside the row still are.
     * [secret] is called for every password field on screen, so it can be blacked out.
     */
    fun <N : UiNode> walk(root: N, secret: (N) -> Unit, add: (N, String) -> Unit) {
        var visited = 0

        @Suppress("UNCHECKED_CAST")
        fun visit(node: N, depth: Int, named: Boolean) {
            if (depth > MAX_DEPTH || visited++ > MAX_NODES) return
            if (node.visible && node.password) secret(node)
            var namesChildren = named
            // Inside a row that already took the text, only things you can act on are listed.
            if (!named || node.interactive) {
                var label = node.label
                namesChildren = false
                if (node.actionable && label.isEmpty() && !node.password && !node.scrollable) {
                    label = childText(node)
                    namesChildren = label.isNotEmpty()
                }
                if (node.visible && (node.interactive || label.isNotEmpty())) add(node, label)
            }
            for (child in node.children) visit(child as N, depth + 1, namesChildren)
        }
        visit(root, 0, false)
    }

    /** Up to four texts from the parts of [node] that can't be acted on by themselves. */
    private fun childText(node: UiNode): String {
        val parts = mutableListOf<String>()
        fun collect(parent: UiNode, depth: Int) {
            if (depth > 4) return
            for (child in parent.children) {
                if (parts.size >= 4) return
                if (child.interactive || !child.visible) continue
                if (child.label.isNotEmpty()) parts.add(child.label)
                collect(child, depth + 1)
            }
        }
        collect(node, 0)
        return parts.joinToString(" · ")
    }
}
