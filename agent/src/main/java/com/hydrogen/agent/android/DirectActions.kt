package com.hydrogen.agent.android

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import com.hydrogen.agent.core.Action
import java.util.Locale

/**
 * One-step shortcuts into other apps. Much faster and more reliable than tapping through screens.
 * None of them sends, pays or calls by itself: a message is only typed, a number only dialled.
 */
class DirectActions(private val context: Context) {
    /** Whether the last [run] brought up another app. */
    var opened = false
        private set

    fun run(action: Action): String {
        opened = false
        return perform(action)
    }

    private fun perform(action: Action): String = when (action) {
        is Action.YouTubeSearch -> youtube(action.query)
        is Action.WebSearch -> open(
            Intent(Intent.ACTION_VIEW, link("https://www.google.com/search", "q", action.query)),
            "Opened Google results for \"${action.query}\".",
        )
        is Action.Navigate -> open(
            Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(action.destination))),
            "Started directions to ${action.destination}.",
            fallback = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(action.destination))),
        )
        is Action.SetAlarm -> open(
            Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, action.hour)
                .putExtra(AlarmClock.EXTRA_MINUTES, action.minute)
                .putExtra(AlarmClock.EXTRA_MESSAGE, action.label)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true),
            "Alarm set for %02d:%02d.".format(action.hour, action.minute),
        )
        is Action.SetTimer -> open(
            Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, action.seconds)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true),
            "Timer started for ${action.seconds} seconds.",
        )
        is Action.WhatsAppMessage -> whatsApp(action.contact, action.text)
        is Action.Dial -> dial(action.who)
        else -> "Nothing to do."
    }

    private fun youtube(query: String): String {
        val results = Intent(Intent.ACTION_VIEW, link("https://www.youtube.com/results", "search_query", query))
        return open(
            Intent(results).setPackage("com.google.android.youtube"),
            "YouTube results for \"$query\" are open. Tap a video to play it.",
            fallback = results,
        )
    }

    private fun whatsApp(contact: String, message: String): String {
        val number = when (val found = phoneNumber(contact)) {
            is Found.Number -> found.number
            is Found.Problem -> return found.note
        }
        val digits = international(number).filter(Char::isDigit)
        val chat = Intent(Intent.ACTION_VIEW, link("https://wa.me/$digits", "text", message))
        return open(
            Intent(chat).setPackage("com.whatsapp"),
            "Opened the WhatsApp chat with $contact with the message typed. Check it's the right chat, then tap Send.",
            fallback = Intent(chat).setPackage("com.whatsapp.w4b"),
        )
    }

    private fun dial(who: String): String {
        val number = when (val found = phoneNumber(who)) {
            is Found.Number -> found.number
            is Found.Problem -> return found.note
        }
        return open(
            Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)),
            "The dialer shows $who. Tap the call button to call.",
        )
    }

    private sealed interface Found {
        data class Number(val number: String) : Found
        data class Problem(val note: String) : Found
    }

    /** Looks contacts up on the phone; numbers never go to the model. */
    private fun phoneNumber(who: String): Found {
        if (who.count(Char::isDigit) >= 7 && who.all { it.isDigit() || it in "+ -()" }) return Found.Number(who)
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return Found.Problem("No permission to read contacts. Open the app and search for $who there instead.")
        }
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(who))
        val columns = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        val matches = LinkedHashMap<String, String>()
        context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(0) ?: continue
                matches.putIfAbsent(name, cursor.getString(1) ?: continue)
            }
        }
        val exact = matches.entries.firstOrNull { it.key.equals(who, ignoreCase = true) }
        return when {
            exact != null -> Found.Number(exact.value)
            matches.size == 1 -> Found.Number(matches.values.first())
            matches.isEmpty() -> Found.Problem("No contact called $who. Search inside the app instead.")
            else -> Found.Problem("Several contacts match: ${matches.keys.take(6).joinToString()}. Ask the user which one.")
        }
    }

    /** WhatsApp needs the country code, which people often leave out. */
    private fun international(number: String): String {
        val telephony = context.getSystemService(TelephonyManager::class.java)
        val country = telephony?.networkCountryIso?.uppercase().orEmpty().ifBlank { Locale.getDefault().country }
        return PhoneNumberUtils.formatNumberToE164(number, country) ?: number
    }

    private fun link(base: String, name: String, value: String): Uri =
        Uri.parse(base).buildUpon().appendQueryParameter(name, value).build()

    private fun open(intent: Intent, done: String, fallback: Intent? = null): String = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        // Alarms and timers are set without showing the clock.
        opened = !intent.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, false)
        done
    } catch (e: ActivityNotFoundException) {
        if (fallback != null) open(fallback, done) else "No app on this phone can do that."
    }
}
