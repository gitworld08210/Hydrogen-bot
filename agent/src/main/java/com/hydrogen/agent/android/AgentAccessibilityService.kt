package com.hydrogen.agent.android

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.hydrogen.agent.app.AgentController
import com.hydrogen.agent.core.Action
import com.hydrogen.agent.core.AppMatcher
import com.hydrogen.agent.core.Device
import com.hydrogen.agent.core.Direction
import com.hydrogen.agent.core.Key
import com.hydrogen.agent.core.Prompter
import com.hydrogen.agent.core.Screen
import com.hydrogen.agent.core.Target
import com.hydrogen.agent.ui.VoiceActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Android's side of the agent: reads the screen, touches it, and asks the user things. */
class AgentAccessibilityService : AccessibilityService(), Device, Prompter {
    private lateinit var reader: ScreenReader
    private lateinit var overlay: Overlay
    private var snapshot: Snapshot? = null
    private var expectedPackage: String? = null

    @Volatile
    private var lastChange = 0L
    private var lastVolumeDown = 0L

    private val buttonCallback = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(controller: AccessibilityButtonController) {
            if (AgentController.state.value.running) return
            startActivity(Intent(this@AgentAccessibilityService, VoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        reader = ScreenReader(this)
        overlay = Overlay(this) { AgentController.stop() }
        accessibilityButtonController.registerAccessibilityButtonCallback(buttonCallback)
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        AgentController.stop()
        accessibilityButtonController.unregisterAccessibilityButtonCallback(buttonCallback)
        overlay.remove()
        instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Used to tell when the screen has settled after an action.
        if (event?.packageName != packageName) lastChange = SystemClock.uptimeMillis()
    }

    override fun onInterrupt() {}

    /** Volume down twice stops the agent, even if the on-screen button is out of reach. */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN || event.action != KeyEvent.ACTION_DOWN) return false
        if (!AgentController.state.value.running) return false
        val now = SystemClock.uptimeMillis()
        val double = now - lastVolumeDown < 700
        lastVolumeDown = now
        if (double) AgentController.stop()
        return double
    }

    suspend fun showStatus(text: String) = withContext(Dispatchers.Main) { overlay.showStatus(text) }

    /** Main thread only. */
    fun showStatusNow(text: String) = overlay.showStatus(text)

    suspend fun removeOverlay() = withContext(Dispatchers.Main) { overlay.remove() }

    override suspend fun confirm(question: String): Boolean = withContext(Dispatchers.Main) { overlay.confirm(question) }

    override suspend fun ask(question: String): String? = withContext(Dispatchers.Main) { overlay.ask(question) }

    override suspend fun handOver(instructions: String): Boolean =
        withContext(Dispatchers.Main) { overlay.handOver(instructions) }

    override suspend fun observe(): Screen {
        val fresh = reader.read(beforeShot = { hideOverlay() }, afterShot = { showOverlay() })
        snapshot = fresh
        return fresh.screen
    }

    override suspend fun perform(action: Action, screen: Screen): String {
        val nodes = snapshot?.takeIf { it.screen === screen }?.nodes.orEmpty()
        expectedPackage = null
        hideOverlay()
        try {
            val started = SystemClock.uptimeMillis()
            var note = execute(action, screen, nodes)
            if (action is Action.OpenApp || action is Action.OpenUrl) {
                val appeared = awaitNewApp(screen.packageName)
                if (!appeared && expectedPackage != null) {
                    note = "Tried to open it, but it didn't come to the front. Some phones need a permission for " +
                        "Hydrogen Agent to open apps from the background (App info). Check the screen."
                }
            }
            settle(started)
            return note
        } finally {
            showOverlay()
        }
    }

    private suspend fun hideOverlay() = withContext(Dispatchers.Main) {
        overlay.setVisible(false)
        delay(80)
    }

    private suspend fun showOverlay() = withContext(Dispatchers.Main) { overlay.setVisible(true) }

    /** Apps take a while to appear after launching: wait until the foreground app changes (at most 8 seconds). */
    private suspend fun awaitNewApp(before: String): Boolean {
        val wanted = expectedPackage
        val start = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - start < 8000) {
            val current = rootInActiveWindow?.packageName?.toString()
            if (current != null && (current == wanted || (wanted == null && current != before))) return true
            delay(200)
        }
        return false
    }

    /** Waits for the screen to react to an action (up to 2 s), then to stop changing (6 s at most). */
    private suspend fun settle(started: Long) {
        while (lastChange < started && SystemClock.uptimeMillis() - started < 2000) delay(50)
        delay(300)
        while (SystemClock.uptimeMillis() - lastChange < 700 && SystemClock.uptimeMillis() - started < 6000) delay(100)
    }

    private suspend fun execute(action: Action, screen: Screen, nodes: Map<Int, AccessibilityNodeInfo>): String {
        fun node(id: Int): AccessibilityNodeInfo? = nodes[id]?.takeIf { it.refresh() }
        return when (action) {
            is Action.Tap -> touch(action.target, screen, ::node, long = false)
            is Action.LongPress -> touch(action.target, screen, ::node, long = true)
            is Action.TypeText -> type(action, ::node)
            is Action.Scroll -> scroll(action.direction, action.element?.let(::node), screen)
            is Action.Press -> press(action.key)
            is Action.OpenApp -> openApp(action.name)
            is Action.OpenUrl -> openUrl(action.url)
            else -> "Nothing to do."
        }
    }

    private suspend fun touch(
        target: Target,
        screen: Screen,
        node: (Int) -> AccessibilityNodeInfo?,
        long: Boolean,
    ): String {
        val element = target.element
        if (element != null) {
            val found = node(element) ?: return "Element $element is gone. Look at the new screen."
            val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
            var candidate: AccessibilityNodeInfo? = found
            var depth = 0
            while (candidate != null && depth++ < 4) {
                val accepts = if (long) candidate.isLongClickable else candidate.isClickable
                if (accepts && candidate.performAction(action)) return "Done."
                candidate = candidate.parent
            }
            val bounds = Rect().also(found::getBoundsInScreen)
            return gesture(bounds.centerX(), bounds.centerY(), long)
        }
        val (x, y) = screen.toPixels(target.x ?: 0, target.y ?: 0)
        return gesture(x, y, long)
    }

    private suspend fun gesture(x: Int, y: Int, long: Boolean): String {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        return if (dispatch(path, if (long) 700L else 60L)) "Done." else "The touch didn't go through."
    }

    private fun type(action: Action.TypeText, node: (Int) -> AccessibilityNodeInfo?): String {
        val field = action.element?.let { node(it) ?: return "Element $it is gone. Look at the new screen." }
            ?: findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: return "No text field is focused. Tap the field first."
        if (field.isPassword) return "That is a password field. Use hand_over."
        if (!field.isEditable) return "That element can't be typed into. Tap the text field first."
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, action.text)
        }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return "The app didn't accept the text."
        if (!action.submit) return "Typed."
        val entered = field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        return if (entered) "Typed and pressed Enter." else "Typed, but Enter didn't work. Tap the send or search button."
    }

    private suspend fun scroll(direction: Direction, node: AccessibilityNodeInfo?, screen: Screen): String {
        val area = node?.let { Rect().also(it::getBoundsInScreen) }
            ?: Rect(0, screen.height / 8, screen.width, screen.height * 7 / 8)
        val x = area.exactCenterX()
        val y = area.exactCenterY()
        val dx = area.width() * 0.35f
        val dy = area.height() * 0.35f
        // The finger moves opposite to the direction we want to see.
        val path = Path()
        when (direction) {
            Direction.DOWN -> { path.moveTo(x, y + dy); path.lineTo(x, y - dy) }
            Direction.UP -> { path.moveTo(x, y - dy); path.lineTo(x, y + dy) }
            Direction.RIGHT -> { path.moveTo(x + dx, y); path.lineTo(x - dx, y) }
            Direction.LEFT -> { path.moveTo(x - dx, y); path.lineTo(x + dx, y) }
        }
        return if (dispatch(path, 350L)) "Scrolled." else "Scrolling didn't work."
    }

    private suspend fun dispatch(path: Path, millis: Long): Boolean = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { continuation ->
            val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, millis)).build()
            val sent = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(description: GestureDescription?) = continuation.resume(true)

                    override fun onCancelled(description: GestureDescription?) = continuation.resume(false)
                },
                null,
            )
            if (!sent) continuation.resume(false)
        }
    }

    private fun press(key: Key): String {
        val ok = when (key) {
            Key.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
            Key.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
            Key.RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            Key.NOTIFICATIONS -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            Key.ENTER -> findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) == true
        }
        return if (ok) "Done." else "That key didn't work here."
    }

    private fun openApp(name: String): String {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcher, 0)
        val match = AppMatcher.find(name, apps, { it.loadLabel(packageManager).toString() }, { it.activityInfo.packageName })
            ?: return "No app called \"$name\" is installed."
        val intent = packageManager.getLaunchIntentForPackage(match.activityInfo.packageName)
            ?: return "That app can't be opened."
        expectedPackage = match.activityInfo.packageName
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Opened ${match.loadLabel(packageManager)}."
    }

    private fun openUrl(url: String): String {
        val uri = Uri.parse(url.trim())
        val action = if (uri.scheme.equals("tel", ignoreCase = true)) Intent.ACTION_DIAL else Intent.ACTION_VIEW
        return try {
            startActivity(Intent(action, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "Opened."
        } catch (e: ActivityNotFoundException) {
            "No app can open that link."
        }
    }

    companion object {
        @Volatile
        var instance: AgentAccessibilityService? = null
            private set
    }
}
