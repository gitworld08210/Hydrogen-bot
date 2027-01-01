package com.hydrogen.agent.android

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.core.animation.doOnEnd
import com.hydrogen.agent.BuildConfig
import com.hydrogen.agent.R
import com.hydrogen.agent.app.Settings
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.sin

/**
 * The agent on screen: a small face that floats while it waits for you, and a "dynamic island"
 * at the top while it works, asks or listens. Main thread only.
 */
class Island(
    private val service: AccessibilityService,
    private val settings: Settings,
    private val events: Events,
) {
    interface Events {
        fun onStop()
        fun onBubbleTap()
        fun onBubbleHold()
    }

    private class Choice(val label: String, val color: Int, val run: () -> Unit)

    private val context = ContextThemeWrapper(service, android.R.style.Theme_Material_NoActionBar)
    private val windows = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val islandParams = overlayParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
        .apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }

    private var island: FrameLayout? = null
    private var bubble: View? = null
    private var label: TextView? = null
    private var waves: Waves? = null
    private var status = ""
    private var working = false
    private var expanded = false
    private var resizing: ValueAnimator? = null
    private val collapse = Runnable { if (working) showCompact() }
    private val dismiss = Runnable { close() }

    /** A task is running: shrink into the island. */
    fun working(text: String) {
        status = text
        working = true
        hideBubble()
        showCompact()
    }

    fun update(text: String) {
        status = text
        label?.text = text
    }

    /** Shows the answer for a few seconds, then goes back to the floating face. */
    fun result(success: Boolean, text: String) {
        working = false
        // Never put answers on the lock screen.
        if (locked()) return close()
        hideBubble()
        val card = card((if (success) "✓  " else "✕  ") + text)
        card.setOnClickListener { close() }
        present(card, expanded = true)
        // Longer answers stay longer.
        handler.postDelayed(dismiss, (4000L + 60L * text.length).coerceIn(5000L, 12_000L))
    }

    /** Back to the floating face. */
    fun close() {
        working = false
        handler.removeCallbacks(collapse)
        handler.removeCallbacks(dismiss)
        resizing?.cancel()
        island?.let(windows::removeView)
        island = null
        expanded = false
        label = null
        waves = null
        showBubble()
    }

    /** Before a screenshot: only the small island may stay on screen. */
    fun beforeCapture() {
        if (working && expanded) showCompact()
        if (!working && island != null) close()
        hideBubble()
    }

    suspend fun confirm(question: String): Boolean =
        withTimeoutOrNull(CONFIRM_TIMEOUT) { choose(question, "Allow" to true, "No" to false, stop = true) } ?: false

    suspend fun handOver(instructions: String): Boolean =
        choose("$instructions\n\nDo it yourself, then tap Done.", "Done" to true, null, stop = true)

    suspend fun ask(question: String): String? = suspendCancellableCoroutine { continuation ->
        val input = EditText(context).apply {
            hint = "Type here"
            setTextColor(Color.WHITE)
            setHintTextColor(GREY_TEXT)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        fun answer(value: String?) {
            if (continuation.isActive) continuation.resume(value?.trim()?.ifEmpty { null })
            afterCard()
        }
        input.setOnEditorActionListener { _, _, _ ->
            answer(input.text.toString())
            true
        }
        val buttons = buttons(
            Choice("Send", ACCENT) { answer(input.text.toString()) },
            Choice("Cancel", GREY) { answer(null) },
        )
        present(card(question, input, buttons), expanded = true, focusable = true)
        input.requestFocus()
        handler.postDelayed({
            service.getSystemService(InputMethodManager::class.java).showSoftInput(input, 0)
        }, 300)
        continuation.invokeOnCancellation { handler.post { afterCard() } }
    }

    fun listening(onCancel: () -> Unit) {
        hideBubble()
        val wave = Waves(context)
        wave.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44))
        val heard = text("", 15f, GREY_TEXT)
        val card = card("Listening…", wave, heard, buttons(Choice("Cancel", GREY) { onCancel() }))
        present(card, expanded = true)
        waves = wave
        label = heard
    }

    fun level(rmsDb: Float) {
        waves?.level(rmsDb)
    }

    fun heard(text: String) {
        label?.text = text
    }

    fun showBubble() {
        if (bubble != null || island != null || !settings.showBubble || locked()) return
        val size = dp(54)
        val (width, height) = screenSize()
        val view = face(size).apply {
            elevation = dp(6).toFloat()
            contentDescription = "Hydrogen Agent"
        }
        val params = overlayParams(size, size).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (settings.bubbleLeft) dp(4) else width - size - dp(4)
            y = (height * settings.bubbleHeight).toInt()
        }
        view.setOnTouchListener(Drag(view, params))
        windows.addView(view, params)
        bubble = view
        logPosition(view, "Bubble")
    }

    fun hideBubble() {
        bubble?.let(windows::removeView)
        bubble = null
    }

    private fun locked() = service.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun afterCard() {
        if (working) showCompact() else close()
    }

    private suspend fun choose(title: String, yes: Pair<String, Boolean>, no: Pair<String, Boolean>?, stop: Boolean): Boolean =
        suspendCancellableCoroutine { continuation ->
            fun answer(value: Boolean) {
                if (continuation.isActive) continuation.resume(value)
                afterCard()
            }
            val choices = buildList {
                add(Choice(yes.first, ACCENT) { answer(yes.second) })
                if (no != null) add(Choice(no.first, GREY) { answer(no.second) })
                if (stop) add(Choice("Stop", DANGER) {
                    events.onStop()
                    answer(false)
                })
            }
            present(card(title, buttons(*choices.toTypedArray())), expanded = true)
            continuation.invokeOnCancellation { handler.post { afterCard() } }
        }

    /** The small island: face, activity dots, stop. */
    private fun showCompact() {
        val height = compactHeight()
        val row = row().apply {
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(face(height - dp(8)))
            val gap = cameraGap()
            var short: TextView? = null
            if (gap > 0) {
                // Wrap around a centred camera.
                addView(Space(context), LinearLayout.LayoutParams(gap, 1))
            } else {
                short = text(status, 12f, Color.WHITE).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    maxWidth = dp(140)
                    setPadding(dp(8), 0, dp(2), 0)
                }
                addView(short)
            }
            addView(Dots(context), LinearLayout.LayoutParams(dp(28), dp(14)).apply {
                marginStart = dp(6)
                marginEnd = dp(8)
            })
            addView(stopButton(height - dp(8)))
            setOnClickListener { showDetails() }
            label = short
        }
        present(row, expanded = false)
    }

    /** Tapping the island shows what it is doing; it shrinks again by itself. */
    private fun showDetails() {
        val card = card(status.ifBlank { "Working…" }, buttons(Choice("Stop", DANGER) { events.onStop() }))
        present(card, expanded = true)
        handler.postDelayed(collapse, 3500)
    }

    private fun card(title: String, vararg below: View): LinearLayout {
        val titleView = text(title, 16f, Color.WHITE).apply {
            maxLines = 8
            ellipsize = TextUtils.TruncateAt.END
        }
        label = null
        waves = null
        return column().apply {
            setPadding(dp(16), maxOf(dp(12), statusBarHeight()), dp(16), dp(14))
            addView(row().apply {
                addView(face(dp(44)))
                addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(12)
                })
            })
            below.forEach { view ->
                val height = view.layoutParams?.height ?: LinearLayout.LayoutParams.WRAP_CONTENT
                addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height).apply {
                    topMargin = dp(12)
                })
            }
        }
    }

    private fun present(content: View, expanded: Boolean, focusable: Boolean = false) {
        handler.removeCallbacks(collapse)
        handler.removeCallbacks(dismiss)
        resizing?.cancel()
        this.expanded = expanded
        hideBubble()
        val existing = island
        val frame = existing ?: FrameLayout(context).apply { clipToOutline = true }
        val fromWidth = existing?.width ?: 0
        val fromHeight = existing?.height ?: 0
        val width = if (expanded) screenSize().first - dp(16) else LinearLayout.LayoutParams.WRAP_CONTENT
        frame.removeAllViews()
        frame.addView(content, FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT))
        frame.background = rounded(ISLAND, if (expanded) 30 else 22)
        islandParams.y = maxOf(dp(2), (statusBarHeight() - compactHeight()) / 2)
        islandParams.flags = if (focusable) BASE_FLAGS else BASE_FLAGS or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        islandParams.width = WindowManager.LayoutParams.WRAP_CONTENT
        islandParams.height = WindowManager.LayoutParams.WRAP_CONTENT
        if (existing == null) {
            windows.addView(frame, islandParams)
            island = frame
        } else {
            windows.updateViewLayout(frame, islandParams)
        }

        content.alpha = 0f
        content.animate().alpha(1f).setStartDelay(60).setDuration(160).start()
        if (fromWidth == 0) return
        val unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        val widthSpec = if (expanded) View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY) else unspecified
        content.measure(widthSpec, unspecified)
        val toWidth = content.measuredWidth
        val toHeight = content.measuredHeight
        resizing = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220
            addUpdateListener {
                val fraction = it.animatedValue as Float
                islandParams.width = fromWidth + ((toWidth - fromWidth) * fraction).toInt()
                islandParams.height = fromHeight + ((toHeight - fromHeight) * fraction).toInt()
                if (frame.isAttachedToWindow) windows.updateViewLayout(frame, islandParams)
            }
            doOnEnd {
                islandParams.width = WindowManager.LayoutParams.WRAP_CONTENT
                islandParams.height = WindowManager.LayoutParams.WRAP_CONTENT
                if (frame.isAttachedToWindow) windows.updateViewLayout(frame, islandParams)
            }
            start()
        }
    }

    private inner class Drag(private val view: View, private val params: WindowManager.LayoutParams) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false
        private var held = false
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val hold = Runnable {
            held = true
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            events.onBubbleHold()
        }

        override fun onTouch(touched: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    held = false
                    handler.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        handler.removeCallbacks(hold)
                    }
                    if (dragging && !held && view.isAttachedToWindow) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        windows.updateViewLayout(view, params)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(hold)
                    if (dragging) {
                        snap()
                    } else if (!held && event.actionMasked == MotionEvent.ACTION_UP) {
                        touched.performClick()
                        events.onBubbleTap()
                    }
                }
            }
            return true
        }

        /** Rest against the nearer edge, and remember where. */
        private fun snap() {
            if (!view.isAttachedToWindow) return
            val (width, height) = screenSize()
            val left = params.x + view.width / 2 < width / 2
            params.x = if (left) dp(4) else width - view.width - dp(4)
            windows.updateViewLayout(view, params)
            settings.bubbleLeft = left
            settings.bubbleHeight = (params.y.toFloat() / height).coerceIn(0.05f, 0.85f)
        }
    }

    private fun screenSize(): Pair<Int, Int> = windows.currentWindowMetrics.bounds.let { it.width() to it.height() }

    private fun statusBarHeight(): Int = windows.currentWindowMetrics.windowInsets
        .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top.takeIf { it > 0 } ?: dp(28)

    private fun compactHeight(): Int = statusBarHeight().coerceIn(dp(30), dp(38))

    /** Width of a camera hole in the middle of the status bar, or 0. */
    private fun cameraGap(): Int {
        val cutout = windows.currentWindowMetrics.windowInsets.displayCutout ?: return 0
        val middle = screenSize().first / 2
        val camera = cutout.boundingRects.firstOrNull { it.top <= dp(8) && abs(it.centerX() - middle) < middle / 4 }
        return camera?.let { it.width() + dp(8) } ?: 0
    }

    private fun overlayParams(width: Int, height: Int) = WindowManager.LayoutParams(
        width,
        height,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        BASE_FLAGS or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
    }

    private fun row() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    private fun text(value: String, size: Float, color: Int) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
    }

    private fun face(size: Int) = ImageView(context).apply {
        setImageResource(R.drawable.agent_face)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(context.getColor(R.color.face_background))
        }
        clipToOutline = true
        layoutParams = LinearLayout.LayoutParams(size, size)
    }

    private fun buttons(vararg choices: Choice) = row().apply {
        choices.forEachIndexed { index, choice ->
            val button = text(choice.label, 15f, if (choice.color == ACCENT) Color.BLACK else Color.WHITE).apply {
                gravity = Gravity.CENTER
                background = rounded(choice.color, 22)
                setOnClickListener { choice.run() }
            }
            addView(button, LinearLayout.LayoutParams(0, dp(44), 1f).apply { if (index > 0) marginStart = dp(8) })
            logPosition(button, choice.label)
        }
    }

    private fun stopButton(size: Int) = text("■", 11f, Color.WHITE).apply {
        gravity = Gravity.CENTER
        contentDescription = "Stop"
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(DANGER)
        }
        layoutParams = LinearLayout.LayoutParams(size, size)
        setOnClickListener { events.onStop() }
        logPosition(this, "Stop")
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius * density
    }

    /** The emulator test reads this to know where to tap. Debug builds only. */
    private fun logPosition(view: View, name: String) {
        if (!BuildConfig.DEBUG) return
        view.postDelayed({
            val at = IntArray(2).also(view::getLocationOnScreen)
            Log.i("HydrogenAgent", "button $name at ${at[0] + view.width / 2},${at[1] + view.height / 2}")
        }, 600)
    }

    private fun dp(value: Int) = (value * density).toInt()

    /** Three pulsing dots: "busy". */
    private class Dots(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
        private var phase = 0f
        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            animator.start()
        }

        override fun onDetachedFromWindow() {
            animator.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val radius = height / 4f
            for (i in 0..2) {
                val wave = (sin((phase - i / 6f) * 2 * Math.PI) * 0.5 + 0.5).toFloat()
                paint.alpha = (90 + 165 * wave).toInt()
                canvas.drawCircle(radius + i * (width - 2 * radius) / 2f, height / 2f, radius * (0.65f + 0.35f * wave), paint)
            }
        }
    }

    /** Bars that move with your voice. */
    private class Waves(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ACCENT
            strokeCap = Paint.Cap.ROUND
        }
        private var target = 0.1f
        private var current = 0.1f
        private var time = 0f
        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                time += 0.12f
                current += (target - current) * 0.2f
                invalidate()
            }
        }

        /** Speech recognizers report roughly -2 (quiet) to 10 (loud) dB. */
        fun level(rmsDb: Float) {
            target = ((rmsDb + 2f) / 12f).coerceIn(0.1f, 1f)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            animator.start()
        }

        override fun onDetachedFromWindow() {
            animator.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val bars = 32
            val step = width / bars.toFloat()
            paint.strokeWidth = step * 0.45f
            for (i in 0 until bars) {
                val envelope = 1f - abs(i - bars / 2f) / (bars / 2f) * 0.7f
                val wobble = (sin(time + i * 0.55f) * 0.5f + 0.5f)
                val half = maxOf(paint.strokeWidth / 2, height * 0.45f * current * envelope * (0.35f + 0.65f * wobble))
                val x = step * (i + 0.5f)
                canvas.drawLine(x, height / 2f - half, x, height / 2f + half, paint)
            }
        }
    }

    private companion object {
        const val CONFIRM_TIMEOUT = 60_000L
        const val BASE_FLAGS = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val ISLAND = Color.rgb(10, 10, 14)
        val ACCENT = Color.rgb(138, 180, 255)
        val GREY = Color.rgb(50, 50, 60)
        val GREY_TEXT = Color.rgb(175, 175, 185)
        val DANGER = Color.rgb(239, 68, 68)
    }
}
