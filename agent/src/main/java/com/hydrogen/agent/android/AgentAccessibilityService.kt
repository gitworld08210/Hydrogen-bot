package com.hydrogen.agent.android

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ResolveInfo
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.speech.SpeechRecognizer
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.hydrogen.agent.BuildConfig
import com.hydrogen.agent.app.AgentController
import com.hydrogen.agent.app.Settings
import com.hydrogen.agent.core.Action
import com.hydrogen.agent.core.AppMatcher
import com.hydrogen.agent.core.Device
import com.hydrogen.agent.core.Direction
import com.hydrogen.agent.core.Key
import com.hydrogen.agent.core.Outcome
import com.hydrogen.agent.core.Prompter
import com.hydrogen.agent.core.Screen
import com.hydrogen.agent.core.Target
import com.hydrogen.agent.ui.VoiceActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Android's side of the agent: reads the screen, touches it, and talks to the user through the island. */
class AgentAccessibilityService : AccessibilityService(), Device, Prompter, Island.Events {
    private lateinit var reader: ScreenReader
    private lateinit var speech: Speech
    private lateinit var direct: DirectActions
    lateinit var island: Island
        private set
    private var snapshot: Snapshot? = null
    private var expectedPackage: String? = null
    private var appNotShown = false
    private val scope = MainScope()

    @Volatile
    private var lastChange = 0L

    /** The app that last opened a window. */
    @Volatile
    private var lastWindowPackage: String? = null
    private var lastVolumeDown = 0L

    private val buttonCallback = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(controller: AccessibilityButtonController) = onBubbleTap()
    }

    /** Nothing floats, and nothing listens, on the lock screen. */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (AgentController.state.value.running) return
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                speech.stop()
                island.close()
                island.hideBubble()
            } else {
                island.showBubble()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        reader = ScreenReader(this)
        speech = Speech(this)
        direct = DirectActions(this)
        island = Island(this, Settings(this), this)
        accessibilityButtonController.registerAccessibilityButtonCallback(buttonCallback)
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_USER_PRESENT) }
        registerReceiver(screenReceiver, filter)
        instance = this
        if (!locked()) island.showBubble()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        AgentController.stop()
        scope.cancel()
        speech.stop()
        accessibilityButtonController.unregisterAccessibilityButtonCallback(buttonCallback)
        unregisterReceiver(screenReceiver)
        island.close()
        island.hideBubble()
        instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Used to tell when the screen has settled after an action.
        if (event?.packageName != packageName) lastChange = SystemClock.uptimeMillis()
        val from = event?.packageName?.toString()
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && from != packageName &&
            from != "com.android.systemui"
        ) {
            lastWindowPackage = from
        }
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

    // The floating face and island.

    override fun onStop() = AgentController.stop()

    override fun onBubbleTap() {
        if (AgentController.state.value.running || locked()) return
        if (speech.available()) listen() else openVoiceActivity()
    }

    override fun onBubbleHold() {
        if (AgentController.state.value.running || locked()) return
        scope.launch {
            val task = island.ask("What should I do?") ?: return@launch
            startTask(task)
        }
    }

    fun listen() {
        island.listening(onCancel = {
            speech.stop()
            island.close()
        })
        speech.start(
            onLevel = island::level,
            onPartial = island::heard,
            onResult = { task ->
                island.close()
                startTask(task)
            },
            onError = { error ->
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    island.close()
                    openVoiceActivity()
                } else {
                    island.result(false, "I didn't catch that. Tap me and try again.")
                }
            },
        )
    }

    private fun startTask(task: String) {
        AgentController.start(this, task, goHome = false)?.let { island.result(false, it) }
    }

    private fun openVoiceActivity() {
        startActivity(Intent(this, VoiceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun locked() = getSystemService(KeyguardManager::class.java).isKeyguardLocked

    // Asking the user.

    override suspend fun confirm(question: String): Boolean = withContext(Dispatchers.Main) { island.confirm(question) }

    override suspend fun ask(question: String): String? = withContext(Dispatchers.Main) { island.ask(question) }

    override suspend fun handOver(instructions: String): Boolean =
        withContext(Dispatchers.Main) { island.handOver(instructions) }

    // Seeing and touching.

    override suspend fun observe(): Screen {
        val fresh = reader.read(beforeShot = { clearForCapture() }, afterShot = {})
        snapshot = fresh
        return fresh.screen
    }

    private suspend fun clearForCapture() = withContext(Dispatchers.Main) {
        island.beforeCapture()
        delay(60)
    }

    override suspend fun perform(action: Action, screen: Screen): String {
        val nodes = snapshot?.takeIf { it.screen === screen }?.nodes.orEmpty()
        expectedPackage = null
        lastWindowPackage = null
        val started = SystemClock.uptimeMillis()
        var note = execute(action, screen, nodes)
        val opensApp = when (action) {
            is Action.OpenApp, is Action.OpenUrl -> true
            is Action.YouTubeSearch, is Action.WebSearch, is Action.WhatsAppMessage,
            is Action.Dial, is Action.Navigate -> direct.opened
            else -> false
        }
        appNotShown = opensApp && !awaitNewApp(screen.packageName) && expectedPackage != null
        if (appNotShown) {
            note = "Tried to open it, but it didn't come to the front. Some phones need a permission for " +
                "Hydrogen Agent to open apps from the background (App info). Check the screen."
        }
        settle(started)
        return note
    }

    /** For instant commands, which don't look at the screen first. */
    suspend fun performInstant(action: Action): Outcome {
        withContext(Dispatchers.Main) { island.hideBubble() }
        val metrics = resources.displayMetrics
        val current = rootInActiveWindow?.packageName?.toString().orEmpty()
        val screen = Screen(current, current, metrics.widthPixels, metrics.heightPixels, emptyList())
        val note = perform(action, screen)
        val done = if (action is Action.OpenApp) !appNotShown else note == "Done." || note == "Scrolled."
        return Outcome(done, note)
    }

    /** Whether an instant command can run without the model. */
    fun canRunInstantly(action: Action): Boolean = action !is Action.OpenApp || findApp(action.name, strict = true) != null

    /** Apps take a while to appear after launching: wait until the foreground app changes (at most 10 seconds). */
    private suspend fun awaitNewApp(before: String): Boolean {
        val wanted = expectedPackage
        val start = SystemClock.uptimeMillis()
        var shown = false
        while (!shown && SystemClock.uptimeMillis() - start < 10_000) {
            val active = rootInActiveWindow?.packageName?.toString()
            val opened = lastWindowPackage
            shown = if (wanted != null) {
                active == wanted || opened == wanted
            } else {
                (active != null && active != before) || (opened != null && opened != before)
            }
            if (!shown) delay(150)
        }
        if (BuildConfig.DEBUG) {
            Log.i("HydrogenAgent", "app $wanted shown=$shown after ${SystemClock.uptimeMillis() - start}ms")
        }
        return shown
    }

    /**
     * Waits for the screen to react to an action, then for a short quiet moment. Capped at 2.5 s, because
     * video feeds and animations never go completely quiet.
     */
    private suspend fun settle(started: Long) {
        while (lastChange < started && SystemClock.uptimeMillis() - started < 1200) delay(50)
        delay(200)
        while (SystemClock.uptimeMillis() - lastChange < 400 && SystemClock.uptimeMillis() - started < 2500) delay(80)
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
            else -> direct.run(action)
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

    private fun findApp(name: String, strict: Boolean = false): ResolveInfo? {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcher, 0)
        return AppMatcher.find(
            name,
            apps,
            { it.loadLabel(packageManager).toString() },
            { it.activityInfo.packageName },
            strict,
        )
    }

    private fun openApp(name: String): String {
        val match = findApp(name) ?: return "No app called \"$name\" is installed."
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
