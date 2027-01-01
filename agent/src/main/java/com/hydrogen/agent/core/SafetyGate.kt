package com.hydrogen.agent.core

import java.net.URI

sealed interface Verdict {
    data object Allow : Verdict
    data class Confirm(val why: String) : Verdict
    data class Deny(val why: String) : Verdict
}

/** Apps whose screens are never sent to the model and never touched. */
object SensitiveApps {
    private val packages = setOf(
        // UPI, wallets and payments
        "com.google.android.apps.nbu.paisa.user", "com.phonepe.app", "net.one97.paytm", "in.org.npci.upiapp",
        "com.dreamplug.androidapp", "com.mobikwik_new", "com.freecharge.android",
        "com.google.android.apps.walletnfcrel", "com.samsung.android.spay", "com.paypal.android.p2pmobile",
        // Banks whose package name does not say "bank"
        "com.sbi.lotusintouch", "com.sbi.upi", "com.snapwork.hdfc", "com.csam.icici.bank.imobile",
        "com.axis.mobile", "com.msf.kbank.mobile", "com.bankofbaroda.mconnect", "com.chase.sig.android",
        "com.wf.wellsfargomobile", "com.infonow.bofa",
        // Password managers and one-time-code apps
        "com.x8bit.bitwarden", "com.onepassword.android", "com.agilebits.onepassword", "com.lastpass.lpandroid",
        "proton.android.pass", "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.authy.authy",
    )
    private val keywords = Regex("bank|wallet|keepass|password|authenticator|upiapp|\\.upi(\\.|$)", RegexOption.IGNORE_CASE)

    fun isSensitive(packageName: String): Boolean = packageName in packages || keywords.containsMatchIn(packageName)
}

/**
 * Checks every action before it runs. The model's own opinion only ever adds a confirmation;
 * it never removes one. The word lists follow Freefall's (MIT), reduced to English and Hindi.
 */
class SafetyGate(private val ownPackage: String) {

    fun check(step: Step, screen: Screen): Verdict {
        val action = step.action
        if (action is Action.OpenUrl) return checkLink(action.url)
        if (!touchesScreen(action)) return Verdict.Allow
        if (screen.packageName == ownPackage) {
            return Verdict.Deny("This is the agent's own screen. Open another app or press home.")
        }
        if (SensitiveApps.isSensitive(screen.packageName)) {
            return Verdict.Deny("${screen.appName} is a payment, bank or password app. Use hand_over.")
        }

        val element = targetElement(action, screen)
        if (action is Action.TypeText && element?.password == true) {
            return Verdict.Deny("That is a password field. Use hand_over so the user types it.")
        }
        if (step.irreversible) return Verdict.Confirm("This can't be undone.")

        return when (action) {
            is Action.Tap, is Action.LongPress -> checkPress(step, screen, element)
            is Action.TypeText -> when {
                !action.submit -> Verdict.Allow
                sendsMessage(screen, element) -> Verdict.Confirm("Enter sends the message.")
                WEB_ADDRESS.containsMatchIn(action.text) -> Verdict.Confirm("Opens a web address.")
                else -> Verdict.Allow
            }
            is Action.Press ->
                if (sendsMessage(screen, element)) Verdict.Confirm("Enter sends the message.") else Verdict.Allow
            else -> Verdict.Allow
        }
    }

    private fun checkPress(step: Step, screen: Screen, element: Element?): Verdict {
        if (screen.packageName in SYSTEM_PROMPTS) return Verdict.Confirm("This answers a system permission or install prompt.")
        val names = element?.let(::names).orEmpty()
        if (names.isNotEmpty()) {
            return if (names.any(::isRisky)) Verdict.Confirm("It may send, pay, delete or change something.")
            else Verdict.Allow
        }
        // Nothing names what is under the finger: fall back to the model's stated reason.
        return if (isRisky(step.reason)) Verdict.Confirm("It may send, pay, delete or change something.") else Verdict.Allow
    }

    /**
     * A row that took its children's text reads "title · preview · time". Check the title and every short
     * part ("₹250 · Place order"), but not sentences, so a chat preview doesn't ask. Icons only have an id.
     */
    private fun names(element: Element): List<String> {
        val parts = element.label.split(" · ").filterIndexed { i, part -> i == 0 || part.trim().split(' ').size <= 3 }
        return parts.filter { it.isNotBlank() }.ifEmpty { listOf(element.viewId.substringAfterLast('/')) }
            .filter { it.isNotBlank() }
    }

    private fun checkLink(url: String): Verdict = when (runCatching { URI(url.trim()).scheme?.lowercase() }.getOrNull()) {
        // A web link can carry private data to any server (a trick in on-screen text could ask for that).
        "http", "https" -> Verdict.Confirm("Check the link: it can send information to that website.")
        // These only open a map, an unsent email draft or the dialer.
        "geo", "mailto", "tel" -> Verdict.Allow
        else -> Verdict.Deny("Only http, https, geo, mailto and tel links.")
    }

    private fun touchesScreen(action: Action): Boolean = when (action) {
        is Action.Tap, is Action.LongPress, is Action.TypeText, is Action.Scroll -> true
        is Action.Press -> action.key == Key.ENTER
        else -> false
    }

    private fun targetElement(action: Action, screen: Screen): Element? {
        fun at(target: Target): Element? = target.element?.let(screen::element)
            ?: if (target.x != null && target.y != null) {
                val (x, y) = screen.toPixels(target.x, target.y)
                screen.elementAt(x, y)
            } else {
                null
            }
        val focused = { screen.elements.firstOrNull { it.focused } }
        return when (action) {
            is Action.Tap -> at(action.target)
            is Action.LongPress -> at(action.target)
            is Action.TypeText -> action.element?.let(screen::element) ?: focused()
            is Action.Press -> focused()
            else -> null
        }
    }

    private fun sendsMessage(screen: Screen, field: Element?): Boolean {
        if (screen.packageName !in MESSAGING_APPS) return false
        val name = "${field?.label} ${field?.hint} ${field?.viewId}".lowercase()
        return "search" !in name
    }

    companion object {
        private val SYSTEM_PROMPTS = setOf(
            "com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.android.packageinstaller", "com.google.android.packageinstaller",
        )
        private val MESSAGING_APPS = setOf(
            "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "com.google.android.apps.messaging",
            "com.samsung.android.messaging", "com.instagram.android", "com.facebook.orca", "com.snapchat.android",
            "org.thoughtcrime.securesms", "com.google.android.gm", "com.microsoft.office.outlook",
            "com.twitter.android", "com.linkedin.android",
        )
        private val WEB_ADDRESS = Regex("(https?://|www\\.|\\b[a-z0-9-]+\\.[a-z]{2,}/)", RegexOption.IGNORE_CASE)
        private val BACKS_OUT = Regex("(cancel|no|not now|don['’]?t.*|deny|back|close|dismiss)", RegexOption.IGNORE_CASE)

        // Devanagari words are matched as substrings: \b only understands Latin letters.
        private val RISKY = Regex(
            "\\b(send|pay|payment|buy|purchase|order|checkout|check out|delete|remove|erase|clear all|reset|format|" +
                "uninstall|install|confirm|submit|post|publish|share|call|transfer|withdraw|subscribe|unsubscribe|" +
                "sign in|log in|login|sign out|log out|allow|grant|activate|agree|accept|book|reserve|donate|reply|forward|" +
                "bhej|bhejo|bhejein|hatao|mitao|kharido|kharidein|bhugtan)\\b" +
                "|भेज|हटा|मिटा|डिलीट|खरीद|भुगतान|सबमिट|जमा करें|पासवर्ड|लॉग इन|लॉगिन|साइन इन|ऑर्डर|कॉल करें|अनुमति",
            RegexOption.IGNORE_CASE,
        )

        fun isRisky(text: String): Boolean {
            val clean = text.replace('_', ' ').trim()
            return !BACKS_OUT.matches(clean) && RISKY.containsMatchIn(clean)
        }
    }
}
