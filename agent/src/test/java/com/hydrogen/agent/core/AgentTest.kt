package com.hydrogen.agent.core

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTest {
    private val gate = SafetyGate("com.hydrogen.agent")
    private val finish = "finish" to """{"success":true,"summary":"Sent."}"""

    private fun agent(device: Device, model: Model, prompter: Prompter, maxSteps: Int = 10) =
        Agent(device, model, prompter, gate, maxSteps)

    @Test
    fun runsActionsUntilFinish() = runTest {
        val device = FakeDevice(screen(element(1, "Wi-Fi")))
        val model = FakeModel("tap" to """{"element":1,"reason":"open"}""", finish)

        val outcome = agent(device, model, FakePrompter()).run("open wifi")

        assertEquals(Outcome(true, "Sent."), outcome)
        assertEquals(listOf(Action.Tap(Target(element = 1))), device.performed)
        assertEquals(listOf("Done."), model.toolResults())
    }

    @Test
    fun sendNeedsConfirmationAndARefusalStopsIt() = runTest {
        val device = FakeDevice(screen(element(1, "Send"), pkg = "com.whatsapp"))
        val model = FakeModel("tap" to """{"element":1,"reason":"send it"}""", finish)
        val prompter = FakePrompter(allow = false)

        agent(device, model, prompter).run("send hi to mom")

        assertTrue(device.performed.isEmpty())
        assertTrue(prompter.questions.single().startsWith("Tap “Send”"))
        assertTrue(model.toolResults().single().contains("said no"))
    }

    @Test
    fun approvedActionRunsAgainstTheScreenAsItIsNow() = runTest {
        // Same button, different number after the screen redrew.
        val before = screen(element(1, "Send", top = 500), pkg = "com.whatsapp")
        val after = screen(element(1, "Banner", top = 0), element(2, "Send", top = 500), pkg = "com.whatsapp")
        val device = FakeDevice(before, after)
        val model = FakeModel("tap" to """{"element":1,"reason":"send"}""", finish)

        agent(device, model, FakePrompter()).run("send")

        assertEquals(listOf(Action.Tap(Target(element = 2))), device.performed)
    }

    @Test
    fun approvedActionIsDroppedIfTheButtonIsGone() = runTest {
        val before = screen(element(1, "Send"), pkg = "com.whatsapp")
        val after = screen(element(1, "Delete chat"), pkg = "com.whatsapp")
        val device = FakeDevice(before, after)
        val model = FakeModel("tap" to """{"element":1,"reason":"send"}""", finish)

        agent(device, model, FakePrompter()).run("send")

        assertTrue(device.performed.isEmpty())
        assertTrue(model.toolResults().single().contains("screen changed"))
    }

    @Test
    fun enterIsDroppedIfTheMessageChangedWhileAsking() = runTest {
        fun chat(draft: String) =
            screen(element(1, draft, role = "text field", editable = true, focused = true), pkg = "com.whatsapp")
        val device = FakeDevice(chat("see you at 5"), chat("something else"))
        val model = FakeModel("press_key" to """{"key":"enter","reason":"send"}""", finish)

        agent(device, model, FakePrompter()).run("send")

        assertTrue(device.performed.isEmpty())
    }

    @Test
    fun neverTypesIntoPasswordFields() = runTest {
        val device = FakeDevice(screen(element(1, "", role = "password field", editable = true, password = true)))
        val model = FakeModel("type_text" to """{"element":1,"text":"hunter2","reason":"log in"}""", finish)

        agent(device, model, FakePrompter()).run("log in")

        assertTrue(device.performed.isEmpty())
        assertTrue(model.toolResults().single().startsWith("Blocked"))
    }

    @Test
    fun paymentAppScreensAreNeverSentOrTouched() = runTest {
        val device = FakeDevice(screen(element(1, "Pay ₹500"), pkg = "com.phonepe.app"))
        val model = FakeModel("tap" to """{"element":1,"reason":"pay"}""", finish)
        val prompter = FakePrompter()

        agent(device, model, prompter).run("pay rent")

        assertTrue(device.performed.isEmpty())
        assertTrue(prompter.questions.isEmpty())
        val sent = model.requests.first().toString()
        assertFalse(sent.contains("image_url"))
        assertFalse(sent.contains("500"))
    }

    @Test
    fun stopsWhenTheSameActionRepeats() = runTest {
        val device = FakeDevice(screen(element(1, "Refresh")))
        val model = FakeModel("tap" to """{"element":1,"reason":"again"}""")

        val outcome = agent(device, model, FakePrompter(), maxSteps = 30).run("loop")

        assertFalse(outcome.success)
        assertTrue(outcome.summary.contains("repeating"))
        assertEquals(3, device.performed.size)
    }

    @Test
    fun stopsAfterTheStepLimit() = runTest {
        val device = FakeDevice(screen(element(1, "A")))
        val model = FakeModel("wait" to """{"seconds":1}""")

        val outcome = agent(device, model, FakePrompter(), maxSteps = 4).run("wait forever")

        assertFalse(outcome.success)
        assertEquals(4, model.requests.size)
    }

    @Test
    fun keepsOnlyTheLastTwoScreens() = runTest {
        val device = FakeDevice(screen(element(1, "A")))
        val model = FakeModel("wait" to """{"seconds":1}""", "wait" to """{"seconds":1}""", "wait" to """{"seconds":1}""", finish)

        agent(device, model, FakePrompter()).run("task")

        val images = model.requests.last().toString().split("data:image/jpeg").size - 1
        assertEquals(2, images)
    }

    @Test
    fun askUserAnswerGoesBackToTheModel() = runTest {
        val model = FakeModel("ask_user" to """{"question":"Which Rahul?"}""", finish)

        agent(FakeDevice(screen()), model, FakePrompter(answer = "Rahul Sharma")).run("call rahul")

        assertEquals(listOf("The user answered: Rahul Sharma"), model.toolResults())
    }

    @Test
    fun badArgumentsAreReportedNotRun() = runTest {
        val device = FakeDevice(screen(element(1, "A")))
        val model = FakeModel("tap" to """{"reason":"nothing"}""", finish)

        agent(device, model, FakePrompter()).run("task")

        assertTrue(device.performed.isEmpty())
        assertTrue(model.toolResults().single().startsWith("Error"))
    }
}
