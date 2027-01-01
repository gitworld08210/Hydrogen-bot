package com.hydrogen.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyGateTest {
    private val gate = SafetyGate("com.hydrogen.agent")

    private fun tap(id: Int, reason: String = "", irreversible: Boolean = false) =
        Step(Action.Tap(Target(element = id)), reason, irreversible)

    private fun verdict(step: Step, screen: Screen) = gate.check(step, screen)

    @Test
    fun riskyButtonsAskFirst() {
        for (label in listOf("Send", "Pay now", "Place order", "Delete", "Uninstall", "भेजें", "अभी भुगतान करें", "Bhejo")) {
            val result = verdict(tap(1), screen(element(1, label)))
            assertTrue("$label should ask", result is Verdict.Confirm)
        }
    }

    @Test
    fun ordinaryButtonsDoNotAsk() {
        for (label in listOf("Search", "Cancel", "Wi-Fi", "Settings", "Recent calls", "Next", "Don't allow")) {
            assertEquals("$label should not ask", Verdict.Allow, verdict(tap(1), screen(element(1, label))))
        }
    }

    @Test
    fun iconButtonsAreReadFromTheirId() {
        val send = element(1, "", viewId = "com.app:id/send_button")
        assertTrue(verdict(tap(1), screen(send)) is Verdict.Confirm)
    }

    @Test
    fun chatPreviewsDoNotMakeARowRisky() {
        val row = element(1, "Mom · call me and send the photo · 9:41")
        assertEquals(Verdict.Allow, verdict(tap(1), screen(row, pkg = "com.whatsapp")))
    }

    @Test
    fun aRiskyButtonInsideARowStillAsks() {
        val bar = element(1, "2 items · ₹250 · Place order")
        assertTrue(verdict(tap(1), screen(bar)) is Verdict.Confirm)
    }

    @Test
    fun unnamedTargetsUseTheStatedReason() {
        val blank = element(1, "")
        assertTrue(verdict(tap(1, reason = "tap pay"), screen(blank)) is Verdict.Confirm)
        assertEquals(Verdict.Allow, verdict(tap(1, reason = "open menu"), screen(blank)))
    }

    @Test
    fun coordinatesAreCheckedAgainstWhatIsUnderThem() {
        // Element 1 covers y=100..180 on a 1001x2001 screen: y 0-1000 maps to 0..2000.
        val step = Step(Action.Tap(Target(x = 500, y = 70)), "tap here")
        assertTrue(verdict(step, screen(element(1, "Send"))) is Verdict.Confirm)
    }

    @Test
    fun theModelCanOnlyAddConfirmations() {
        assertTrue(verdict(tap(1, irreversible = true), screen(element(1, "OK"))) is Verdict.Confirm)
        assertTrue(verdict(tap(1, irreversible = false), screen(element(1, "Send"))) is Verdict.Confirm)
    }

    @Test
    fun enterInAChatAsksButInSearchDoesNot() {
        val chat = screen(element(1, "Message", editable = true), pkg = "com.whatsapp")
        val search = screen(element(1, "Search…", editable = true), pkg = "com.whatsapp")
        val type = Step(Action.TypeText("hi", element = 1, submit = true))
        assertTrue(verdict(type, chat) is Verdict.Confirm)
        assertEquals(Verdict.Allow, verdict(type, search))
        assertEquals(Verdict.Allow, verdict(type, screen(element(1, "Search", editable = true), pkg = "com.android.chrome")))
    }

    @Test
    fun systemPromptsAlwaysAsk() {
        val prompt = screen(element(1, "While using the app"), pkg = "com.google.android.permissioncontroller")
        assertTrue(verdict(tap(1), prompt) is Verdict.Confirm)
    }

    @Test
    fun deniesSensitiveAppsOwnScreenAndBadLinks() {
        for (pkg in listOf("com.phonepe.app", "com.sbi.upi", "in.co.examplebank.mobile", "com.hydrogen.agent")) {
            assertTrue(pkg, verdict(tap(1), screen(element(1, "OK"), pkg = pkg)) is Verdict.Deny)
        }
        assertTrue(verdict(Step(Action.OpenUrl("intent://x#Intent;end")), screen()) is Verdict.Deny)
        assertTrue(verdict(Step(Action.OpenUrl("upi://pay?am=500")), screen()) is Verdict.Deny)
        assertEquals(Verdict.Allow, verdict(Step(Action.OpenUrl("geo:0,0?q=cafe")), screen()))
    }

    @Test
    fun directToolsOnlyPrepareSoTheyDoNotAsk() {
        for (action in listOf(
            Action.YouTubeSearch("lofi"), Action.WebSearch("weather"), Action.WhatsAppMessage("Mom", "hi"),
            Action.Dial("Mom"), Action.SetAlarm(7, 0, ""), Action.SetTimer(60), Action.Navigate("station"),
        )) {
            assertEquals("$action", Verdict.Allow, verdict(Step(action), screen(pkg = "com.phonepe.app")))
        }
    }

    @Test
    fun webAddressesAskFirst() {
        assertTrue(verdict(Step(Action.OpenUrl("https://evil.example/?otp=123456")), screen()) is Verdict.Confirm)
        val bar = screen(element(1, "Address", editable = true), pkg = "com.android.chrome")
        assertTrue(verdict(Step(Action.TypeText("evil.example/?d=secret", 1, submit = true)), bar) is Verdict.Confirm)
        assertEquals(Verdict.Allow, verdict(Step(Action.TypeText("pizza near me", 1, submit = true)), bar))
    }

    @Test
    fun leavingASensitiveAppIsAllowed() {
        val bank = screen(pkg = "com.phonepe.app")
        assertEquals(Verdict.Allow, verdict(Step(Action.Press(Key.HOME)), bank))
        assertEquals(Verdict.Allow, verdict(Step(Action.OpenApp("WhatsApp")), bank))
    }
}
