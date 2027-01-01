package com.hydrogen.agent.android

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.hydrogen.agent.BuildConfig
import com.hydrogen.agent.R
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Floating status pill and question cards drawn over other apps. Call from the main thread. */
class Overlay(service: AccessibilityService, private val onStop: () -> Unit) {
    private val context = ContextThemeWrapper(service, android.R.style.Theme_Material_Light)
    private val windows = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private var pill: View? = null
    private var status: TextView? = null
    private var card: View? = null

    fun showStatus(text: String) {
        if (pill == null) {
            val label = TextView(context).apply {
                setTextColor(Color.WHITE)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(220)
            }
            val stop = Button(context).apply {
                this.text = "Stop"
                setOnClickListener { onStop() }
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(4), dp(6), dp(4))
                background = rounded(DARK)
                addView(face(36), LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) })
                addView(label)
                addView(stop, LinearLayout.LayoutParams(dp(72), dp(44)).apply { marginStart = dp(8) })
            }
            windows.addView(row, params(Gravity.TOP or Gravity.CENTER_HORIZONTAL, focusable = false).apply { y = dp(28) })
            pill = row
            status = label
            logPosition(stop, "Stop")
        }
        status?.text = text
    }

    /** Hidden while we take screenshots and touch the screen, so it never gets in the way. */
    fun setVisible(visible: Boolean) {
        pill?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    fun remove() {
        removeCard()
        pill?.let(windows::removeView)
        pill = null
        status = null
    }

    suspend fun confirm(question: String): Boolean = withTimeoutOrNull(CONFIRM_TIMEOUT) {
        buttons(question, Gravity.BOTTOM, "Allow" to { true }, "Don't allow" to { false }, "Stop task" to { onStop(); false })
    } ?: false

    /** At the top, so it doesn't cover the buttons or keyboard the user needs. */
    suspend fun handOver(instructions: String): Boolean = buttons(
        "$instructions\n\nDo it yourself, then tap Done.",
        Gravity.TOP,
        "Done" to { true },
        "Stop task" to { false },
    )

    suspend fun ask(question: String): String? = suspendCancellableCoroutine { continuation ->
        val input = EditText(context).apply {
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        fun answer(value: String?) {
            removeCard()
            if (continuation.isActive) continuation.resume(value)
        }
        input.setOnEditorActionListener { _, _, _ ->
            answer(input.text.toString())
            true
        }
        val row = row(
            "Send" to { answer(input.text.toString()) },
            "Cancel" to { answer(null) },
        )
        // At the top, so the keyboard stays free.
        show(listOf(title(question), input, row), Gravity.TOP, focusable = true)
        input.requestFocus()
        input.postDelayed({
            context.getSystemService(InputMethodManager::class.java).showSoftInput(input, 0)
        }, 300)
        continuation.invokeOnCancellation { input.post { removeCard() } }
    }

    private suspend fun buttons(text: String, position: Int, vararg choices: Pair<String, () -> Boolean>): Boolean =
        suspendCancellableCoroutine { continuation ->
            val actions = choices.map { (label, choose) ->
                label to {
                    removeCard()
                    val value = choose()
                    if (continuation.isActive) continuation.resume(value)
                }
            }
            val view = show(listOf(title(text), row(*actions.toTypedArray())), position, focusable = false)
            continuation.invokeOnCancellation { view.post { removeCard() } }
        }

    private fun show(children: List<View>, position: Int, focusable: Boolean): View {
        removeCard()
        // The status pill would cover the top of the app, for example who you are messaging.
        pill?.visibility = View.GONE
        // Dark, so it stands out on light apps too.
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(12))
            background = rounded(DARK)
            addView(face(48), LinearLayout.LayoutParams(dp(48), dp(48)).apply { bottomMargin = dp(10) })
            children.forEach { addView(it) }
        }
        windows.addView(box, params(position, focusable))
        card = box
        return box
    }

    private fun removeCard() {
        card?.let(windows::removeView)
        card = null
        pill?.visibility = View.VISIBLE
    }

    private fun title(text: String) = TextView(context).apply {
        this.text = text
        textSize = 17f
        setTextColor(Color.WHITE)
        setPadding(0, 0, 0, dp(12))
    }

    /** The emulator test reads this to know where to tap. Debug builds only. */
    private fun logPosition(button: View, label: String) {
        if (!BuildConfig.DEBUG) return
        button.postDelayed({
            val at = IntArray(2).also(button::getLocationOnScreen)
            Log.i("HydrogenAgent", "button $label at ${at[0] + button.width / 2},${at[1] + button.height / 2}")
        }, 500)
    }

    private fun row(vararg actions: Pair<String, () -> Unit>) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        actions.forEach { (label, onClick) ->
            val button = Button(context).apply {
                text = label
                setOnClickListener { onClick() }
            }
            addView(button)
            logPosition(button, label)
        }
    }

    private fun params(position: Int, focusable: Boolean) = WindowManager.LayoutParams(
        // Cards fill the width; the pill (centred) only takes what it needs.
        if (position == Gravity.TOP || position == Gravity.BOTTOM) WindowManager.LayoutParams.MATCH_PARENT
        else WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        if (focusable) {
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        },
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = position
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
    }

    private fun face(size: Int) = ImageView(context).apply {
        setImageResource(R.drawable.agent_face)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(context.getColor(R.color.face_background))
        }
        clipToOutline = true
        minimumWidth = dp(size)
        minimumHeight = dp(size)
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = 18 * density
    }

    private fun dp(value: Int) = (value * density).toInt()

    private companion object {
        const val CONFIRM_TIMEOUT = 60_000L
        val DARK = Color.argb(240, 24, 24, 30)
    }
}
