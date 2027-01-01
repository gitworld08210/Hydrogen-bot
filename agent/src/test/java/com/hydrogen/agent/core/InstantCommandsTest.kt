package com.hydrogen.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstantCommandsTest {
    private fun open(name: String) = Action.OpenApp(name)

    @Test
    fun opensAppsInEnglishHindiAndHinglish() {
        assertEquals(open("youtube"), InstantCommands.parse("hello open YouTube"))
        assertEquals(open("youtube"), InstantCommands.parse("YouTube kholo."))
        assertEquals(open("whatsapp"), InstantCommands.parse("WhatsApp app khol do"))
        assertEquals(open("youtube"), InstantCommands.parse("यूट्यूब खोलो।"))
        assertEquals(open("camera"), InstantCommands.parse("Hydrogen launch camera app"))
    }

    @Test
    fun movesAround() {
        assertEquals(Action.Press(Key.BACK), InstantCommands.parse("peeche jao"))
        assertEquals(Action.Press(Key.HOME), InstantCommands.parse("Go home!"))
        assertEquals(Action.Scroll(Direction.DOWN, null), InstantCommands.parse("neeche karo"))
    }

    @Test
    fun longerRequestsGoToTheModel() {
        for (task in listOf(
            "open youtube and play lofi",
            "youtube kholo aur gaana chalao",
            "open whatsapp, message mom",
            "send hi to mom on whatsapp",
            "what's the weather",
        )) {
            assertNull(task, InstantCommands.parse(task))
        }
    }
}
