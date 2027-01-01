package com.hydrogen.agent.core

import org.json.JSONArray
import org.json.JSONObject

fun element(
    id: Int,
    label: String,
    role: String = "button",
    viewId: String = "",
    clickable: Boolean = true,
    editable: Boolean = false,
    password: Boolean = false,
    focused: Boolean = false,
    top: Int = id * 100,
) = Element(
    id = id,
    role = role,
    label = label,
    bounds = Bounds(0, top, 1000, top + 80),
    viewId = viewId,
    clickable = clickable,
    editable = editable,
    password = password,
    focused = focused,
)

fun screen(vararg elements: Element, pkg: String = "com.example.app", image: ByteArray? = byteArrayOf(1, 2, 3)) =
    Screen(pkg, pkg.substringAfterLast('.'), 1001, 2001, elements.toList(), image)

/** Returns the screens in order, repeating the last one, and records what was done. */
class FakeDevice(private vararg val screens: Screen) : Device {
    val performed = mutableListOf<Action>()
    private var index = 0

    override suspend fun observe(): Screen = screens[minOf(index++, screens.size - 1)]

    override suspend fun perform(action: Action, screen: Screen): String {
        performed.add(action)
        return "Done."
    }
}

/** Plays back tool calls, and keeps a copy of every request. */
class FakeModel(private vararg val calls: Pair<String, String>) : Model {
    val requests = mutableListOf<JSONArray>()
    private var index = 0

    override suspend fun complete(messages: JSONArray, tools: JSONArray): ModelReply {
        requests.add(JSONArray(messages.toString()))
        val (name, args) = calls[minOf(index, calls.size - 1)]
        index++
        val call = ToolCall("call_$index", name, args)
        val message = JSONObject().put("role", "assistant").put("content", JSONObject.NULL)
        return ModelReply(message, "", listOf(call))
    }

    /** The tool results sent back to the model, in order. */
    fun toolResults(): List<String> {
        val last = requests.last()
        return (0 until last.length()).map { last.getJSONObject(it) }
            .filter { it.getString("role") == "tool" }
            .map { it.getString("content") }
    }
}

class FakePrompter(
    private val allow: Boolean = true,
    private val answer: String? = "yes",
) : Prompter {
    val questions = mutableListOf<String>()

    override suspend fun confirm(question: String): Boolean {
        questions.add(question)
        return allow
    }

    override suspend fun ask(question: String): String? = answer.also { questions.add(question) }

    override suspend fun handOver(instructions: String): Boolean = allow.also { questions.add(instructions) }
}
