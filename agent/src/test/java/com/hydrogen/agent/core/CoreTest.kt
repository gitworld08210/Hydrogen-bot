package com.hydrogen.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    @Test
    fun describeNeverShowsPasswordText() {
        val text = screen(element(1, "secret123", role = "password field", password = true)).describe()
        assertFalse(text.contains("secret123"))
        assertTrue(text.contains("[1] password field"))
    }

    @Test
    fun describeUsesTheSameCoordinatesTheModelSends() {
        val screen = screen(element(1, "OK", top = 960))
        assertTrue(screen.describe().contains("[1] button \"OK\" @(500,500)"))
        assertEquals(500 to 1000, screen.toPixels(500, 500))
    }

    @Test
    fun parsesToolCalls() {
        assertEquals(Action.Tap(Target(element = 3)), Tools.parse("tap", """{"element":"3","reason":"r"}""").action)
        assertEquals(Action.Scroll(Direction.DOWN, null), Tools.parse("scroll", """{"direction":"down"}""").action)
        assertEquals(Action.Press(Key.BACK), Tools.parse("press_key", """{"key":"back"}""").action)
        assertTrue(Tools.parse("tap", """{"x":1,"y":2,"irreversible":true}""").irreversible)
    }

    @Test
    fun rejectsBadToolCalls() {
        for ((name, args) in listOf(
            "tap" to """{"x":1}""",
            "tap" to "not json",
            "type_text" to """{"element":1}""",
            "press_key" to """{"key":"power"}""",
            "open_app" to """{"name":"  "}""",
            "reboot" to "{}",
        )) {
            assertThrows("$name $args", BadCall::class.java) { Tools.parse(name, args) }
        }
    }

    @Test
    fun everyToolInTheSchemaCanBeParsed() {
        val sample = """{"element":1,"x":1,"y":1,"text":"a","direction":"up","key":"back","name":"a",""" +
            """"url":"https://a.b","seconds":1,"question":"q","instructions":"i","success":true,"summary":"s",""" +
            """"query":"q","contact":"c","who":"w","hour":7,"minute":30,"destination":"d"}"""
        for (i in 0 until Tools.schema.length()) {
            Tools.parse(Tools.schema.getJSONObject(i).getJSONObject("function").getString("name"), sample)
        }
    }

    @Test
    fun alarmTimesMustBeReal() {
        assertEquals(Action.SetAlarm(7, 30, ""), Tools.parse("set_alarm", """{"hour":7,"minute":30}""").action)
        for (args in listOf("""{"hour":24,"minute":0}""", """{"hour":7,"minute":60}""", """{"minute":5}""")) {
            assertThrows(args, BadCall::class.java) { Tools.parse("set_alarm", args) }
        }
    }

    @Test
    fun findsAppsByName() {
        val apps = listOf("Maps Go" to "com.google.android.apps.mapslite", "Maps" to "com.google.android.apps.maps",
            "WhatsApp Business" to "com.whatsapp.w4b", "WhatsApp" to "com.whatsapp", "YouTube" to "com.google.android.youtube")
        fun find(name: String) = AppMatcher.find(name, apps, { it.first }, { it.second })?.first
        assertEquals("Maps", find("maps"))
        assertEquals("WhatsApp", find("whats app"))
        assertEquals("YouTube", find("you tube"))
        assertEquals("WhatsApp Business", find("business"))
        assertNull(find("spotify"))
        // Without a model to check the result, only a name that starts the label counts.
        assertNull(AppMatcher.find("tube", apps, { it.first }, { it.second }, strict = true))
        assertEquals("YouTube", AppMatcher.find("you", apps, { it.first }, { it.second }, strict = true)?.first)
        assertNull(find(""))
    }
}
