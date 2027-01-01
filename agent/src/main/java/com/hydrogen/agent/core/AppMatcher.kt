package com.hydrogen.agent.core

/** Finds the installed app the user or model means by a spoken or typed name. */
object AppMatcher {
    /** [strict] accepts only a name that is, or starts, an app's label: used when no model checks the result. */
    fun <T> find(
        name: String,
        apps: List<T>,
        label: (T) -> String,
        packageName: (T) -> String,
        strict: Boolean = false,
    ): T? {
        val wanted = normalize(name)
        if (wanted.isEmpty()) return null
        // Shortest label first, so "Maps" beats "Maps Go" for "maps".
        val sorted = apps.sortedBy { label(it).length }
        val close = sorted.firstOrNull { normalize(label(it)) == wanted }
            ?: sorted.firstOrNull { normalize(label(it)).startsWith(wanted) }
        if (strict) return close
        return close
            ?: sorted.firstOrNull { normalize(label(it)).contains(wanted) }
            ?: sorted.firstOrNull { packageName(it).equals(name.trim(), ignoreCase = true) }
            ?: sorted.firstOrNull { wanted.length >= 4 && packageName(it).lowercase().contains(wanted) }
    }

    private fun normalize(text: String): String =
        text.lowercase().filter { it.isLetterOrDigit() || Character.getType(it).toByte() == Character.NON_SPACING_MARK }
}
