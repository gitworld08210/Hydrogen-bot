package com.hydrogen.agent.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

enum class Direction { UP, DOWN, LEFT, RIGHT }

enum class Key { BACK, HOME, RECENTS, NOTIFICATIONS, ENTER }

/** Where a touch goes: an element number, or 0-1000 screen coordinates. */
data class Target(val element: Int? = null, val x: Int? = null, val y: Int? = null)

sealed interface Action {
    data class Tap(val target: Target) : Action
    data class LongPress(val target: Target) : Action
    data class TypeText(val text: String, val element: Int?, val submit: Boolean) : Action
    data class Scroll(val direction: Direction, val element: Int?) : Action
    data class Press(val key: Key) : Action
    data class OpenApp(val name: String) : Action
    data class OpenUrl(val url: String) : Action
    data class Wait(val seconds: Int) : Action
    data class AskUser(val question: String) : Action
    data class HandOver(val instructions: String) : Action
    data class Finish(val success: Boolean, val summary: String) : Action
}

/** One tool call. [irreversible] is the model's own warning; the safety gate checks more than this. */
data class Step(val action: Action, val reason: String = "", val irreversible: Boolean = false)

class BadCall(message: String) : Exception(message)

/** The functions offered to the model, and how their arguments are read. */
object Tools {
    private const val MAX_TEXT = 2000

    val schema: JSONArray by lazy {
        val reason = "reason" to string("Why, in a few words")
        val irreversible = "irreversible" to boolean("True if this sends, pays, buys, orders, deletes, posts or calls")
        val element = "element" to integer("Element number from the list")
        val x = "x" to integer("0-1000 across the screenshot, only if no element fits")
        val y = "y" to integer("0-1000 down the screenshot, only if no element fits")
        JSONArray()
            .put(tool("tap", "Tap an element or point.", listOf(element, x, y, reason, irreversible), listOf("reason")))
            .put(tool("long_press", "Long press an element or point.", listOf(element, x, y, reason), listOf("reason")))
            .put(
                tool(
                    "type_text",
                    "Replace the text of a text field. Uses the focused field if no element is given.",
                    listOf(
                        "text" to string("Text to put in the field"),
                        element,
                        "submit" to boolean("Press Enter afterwards"),
                        reason,
                        irreversible,
                    ),
                    listOf("text", "reason"),
                ),
            )
            .put(
                tool(
                    "scroll",
                    "Scroll to see more. down shows content further down, right shows content further right.",
                    listOf("direction" to choice("Direction", Direction.entries.map { it.name.lowercase() }), element, reason),
                    listOf("direction", "reason"),
                ),
            )
            .put(
                tool(
                    "press_key",
                    "Press a phone key.",
                    listOf("key" to choice("Key", Key.entries.map { it.name.lowercase() }), reason),
                    listOf("key", "reason"),
                ),
            )
            .put(tool("open_app", "Open an installed app by name.", listOf("name" to string("App name"), reason), listOf("name", "reason")))
            .put(tool("open_url", "Open an https, geo, mailto or tel link.", listOf("url" to string("Link"), reason), listOf("url", "reason")))
            .put(tool("wait", "Wait for loading.", listOf("seconds" to integer("1-10"), reason), listOf("seconds")))
            .put(tool("ask_user", "Ask the user a question you need answered.", listOf("question" to string("Question")), listOf("question")))
            .put(
                tool(
                    "hand_over",
                    "Let the user do a step themselves: passwords, PINs, OTPs, payments, captchas.",
                    listOf("instructions" to string("What the user should do")),
                    listOf("instructions"),
                ),
            )
            .put(
                tool(
                    "finish",
                    "End the task.",
                    listOf("success" to boolean("Was the task completed?"), "summary" to string("Short answer for the user, in their language")),
                    listOf("success", "summary"),
                ),
            )
    }

    fun parse(name: String, arguments: String): Step {
        val args = try {
            JSONObject(arguments.ifBlank { "{}" })
        } catch (e: JSONException) {
            throw BadCall("arguments are not valid JSON")
        }
        val action = when (name) {
            "tap" -> Action.Tap(target(args))
            "long_press" -> Action.LongPress(target(args))
            "type_text" -> {
                if (!args.has("text") || args.isNull("text")) throw BadCall("text is required")
                val text = args.optString("text")
                if (text.length > MAX_TEXT) throw BadCall("text is longer than $MAX_TEXT characters")
                Action.TypeText(text, number(args, "element"), args.optBoolean("submit"))
            }
            "scroll" -> Action.Scroll(choose(args, "direction", Direction.entries), number(args, "element"))
            "press_key" -> Action.Press(choose(args, "key", Key.entries))
            "open_app" -> Action.OpenApp(required(args, "name"))
            "open_url" -> Action.OpenUrl(required(args, "url"))
            "wait" -> Action.Wait((number(args, "seconds") ?: 2).coerceIn(1, 10))
            "ask_user" -> Action.AskUser(required(args, "question"))
            "hand_over" -> Action.HandOver(required(args, "instructions"))
            "finish" -> Action.Finish(args.optBoolean("success"), args.optString("summary").ifBlank { "Done." })
            else -> throw BadCall("unknown tool $name")
        }
        return Step(action, args.optString("reason"), args.optBoolean("irreversible"))
    }

    private fun required(args: JSONObject, key: String): String {
        val value = if (args.isNull(key)) "" else args.optString(key).trim()
        if (value.isEmpty()) throw BadCall("$key is required")
        return value
    }

    private fun number(args: JSONObject, key: String): Int? {
        if (!args.has(key) || args.isNull(key)) return null
        return (args.get(key) as? Number)?.toInt() ?: args.optString(key).trim().toIntOrNull()
    }

    private fun target(args: JSONObject): Target {
        val target = Target(number(args, "element"), number(args, "x"), number(args, "y"))
        if (target.element == null && (target.x == null || target.y == null)) {
            throw BadCall("give an element number, or both x and y")
        }
        return target
    }

    private fun <T : Enum<T>> choose(args: JSONObject, key: String, values: List<T>): T {
        val value = args.optString(key)
        return values.firstOrNull { it.name.equals(value, ignoreCase = true) }
            ?: throw BadCall("$key must be one of ${values.joinToString { it.name.lowercase() }}")
    }

    private fun string(description: String) = JSONObject().put("type", "string").put("description", description)

    private fun integer(description: String) = JSONObject().put("type", "integer").put("description", description)

    private fun boolean(description: String) = JSONObject().put("type", "boolean").put("description", description)

    private fun choice(description: String, values: List<String>) = string(description).put("enum", JSONArray(values))

    private fun tool(
        name: String,
        description: String,
        properties: List<Pair<String, JSONObject>>,
        required: List<String>,
    ): JSONObject {
        val props = JSONObject()
        properties.forEach { (key, value) -> props.put(key, value) }
        val parameters = JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(required))
        val function = JSONObject().put("name", name).put("description", description).put("parameters", parameters)
        return JSONObject().put("type", "function").put("function", function)
    }
}
