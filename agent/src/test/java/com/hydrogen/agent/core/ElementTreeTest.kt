package com.hydrogen.agent.core

import org.junit.Assert.assertEquals
import org.junit.Test

private class Node(
    override val label: String = "",
    override val clickable: Boolean = false,
    override val editable: Boolean = false,
    override val password: Boolean = false,
    override val visible: Boolean = true,
    override val children: List<Node> = emptyList(),
) : UiNode {
    override val longClickable = false
    override val checkable = false
    override val scrollable = false
}

class ElementTreeTest {
    private fun listed(root: Node): List<String> {
        val out = mutableListOf<String>()
        ElementTree.walk(root, secret = { out.add("secret") }) { _, label -> out.add(label) }
        return out
    }

    @Test
    fun aRowTakesItsTextButKeepsNestedButtons() {
        val card = Node(
            clickable = true,
            children = listOf(
                Node("Milk 500 ml"),
                Node(children = listOf(Node("₹29"), Node("ADD", clickable = true))),
            ),
        )
        assertEquals(listOf("Milk 500 ml · ₹29", "ADD"), listed(card))
    }

    @Test
    fun plainTextOutsideButtonsIsListed() {
        val root = Node(children = listOf(Node("Title"), Node(children = listOf(Node("Body")))))
        assertEquals(listOf("Title", "Body"), listed(root))
    }

    @Test
    fun hiddenNodesAreSkippedAndPasswordsReported() {
        val root = Node(children = listOf(Node("gone", visible = false), Node(editable = true, password = true)))
        assertEquals(listOf("secret", ""), listed(root))
    }
}
