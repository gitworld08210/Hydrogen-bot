package com.hydrogen.agent.core

/** A rectangle in real screen pixels. */
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val area: Long get() = maxOf(0, right - left).toLong() * maxOf(0, bottom - top)
    fun contains(x: Int, y: Int): Boolean = x >= left && x < right && y >= top && y < bottom
}

/** One thing on screen, from the accessibility tree. [label] is never a password. */
data class Element(
    val id: Int,
    val role: String,
    val label: String,
    val bounds: Bounds,
    val hint: String = "",
    val viewId: String = "",
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checked: Boolean? = null,
    val selected: Boolean = false,
    val focused: Boolean = false,
    val password: Boolean = false,
    val enabled: Boolean = true,
)

/** What the agent can see at one moment. */
class Screen(
    val packageName: String,
    val appName: String,
    val width: Int,
    val height: Int,
    val elements: List<Element>,
    /** JPEG with password fields blacked out, or null when the screen can't be captured. */
    val screenshot: ByteArray? = null,
) {
    fun element(id: Int): Element? = elements.firstOrNull { it.id == id }

    /** The smallest element under a screen point, preferring one that reacts to taps. */
    fun elementAt(x: Int, y: Int): Element? {
        val under = elements.filter { it.bounds.contains(x, y) }
        return under.filter { it.clickable || it.editable }.minByOrNull { it.bounds.area }
            ?: under.minByOrNull { it.bounds.area }
    }

    /** Converts the model's 0-1000 coordinates to screen pixels. */
    fun toPixels(x: Int, y: Int): Pair<Int, Int> =
        (x.coerceIn(0, 1000) * (width - 1) / 1000) to (y.coerceIn(0, 1000) * (height - 1) / 1000)

    /** The element list the model reads next to the screenshot. */
    fun describe(): String = buildString {
        appendLine("App: $appName ($packageName)")
        if (elements.isEmpty()) appendLine("No readable elements. Use the screenshot and x/y.")
        for (e in elements.take(MAX_ELEMENTS)) {
            append('[').append(e.id).append("] ").append(e.role)
            if (!e.password && e.label.isNotEmpty()) append(" \"").append(oneLine(e.label)).append('"')
            if (e.hint.isNotEmpty() && e.hint != e.label) append(" hint=\"").append(oneLine(e.hint)).append('"')
            append(" @(").append(scale(e.bounds.centerX, width)).append(',')
                .append(scale(e.bounds.centerY, height)).append(')')
            when (e.checked) {
                true -> append(" on")
                false -> append(" off")
                null -> {}
            }
            if (e.selected) append(" selected")
            if (e.focused) append(" focused")
            if (e.scrollable) append(" scrollable")
            if (!e.enabled) append(" disabled")
            appendLine()
        }
        if (elements.size > MAX_ELEMENTS) {
            appendLine("(${elements.size - MAX_ELEMENTS} more elements not shown; scroll to see them)")
        }
    }

    private fun scale(value: Int, size: Int): Int =
        if (size <= 1) 0 else (value * 1000 / (size - 1)).coerceIn(0, 1000)

    private fun oneLine(text: String): String {
        val flat = text.replace(Regex("\\s+"), " ").replace('"', '\'').trim()
        return if (flat.length <= MAX_LABEL) flat else flat.take(MAX_LABEL) + "…"
    }

    private companion object {
        const val MAX_ELEMENTS = 150
        const val MAX_LABEL = 100
    }
}
