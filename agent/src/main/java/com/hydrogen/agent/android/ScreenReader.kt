package com.hydrogen.agent.android

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.hydrogen.agent.core.Bounds
import com.hydrogen.agent.core.Element
import com.hydrogen.agent.core.ElementTree
import com.hydrogen.agent.core.Screen
import com.hydrogen.agent.core.SensitiveApps
import com.hydrogen.agent.core.UiNode
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/** A [Screen] plus the live nodes behind its element numbers. */
class Snapshot(val screen: Screen, val nodes: Map<Int, AccessibilityNodeInfo>)

class ScreenReader(private val service: AccessibilityService) {
    private var lastShot = 0L

    /** [beforeShot] and [afterShot] hide and restore our own overlay around the screenshot. */
    suspend fun read(beforeShot: suspend () -> Unit, afterShot: suspend () -> Unit): Snapshot {
        val metrics = service.resources.displayMetrics
        val size = Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        var tree = readTree(size)
        // An app that is still opening has no window yet, or an empty one. Games and canvases keep an
        // empty window, so wait less for those.
        var tries = 0
        while (tree.second.elements.isEmpty() && !SensitiveApps.isSensitive(tree.first)) {
            if (tries++ >= if (tree.first.isEmpty()) 12 else 4) break
            delay(500)
            tree = readTree(size)
        }
        val (packageName, walk) = tree

        val hidden = SensitiveApps.isSensitive(packageName)
        val screenshot = if (hidden) {
            null
        } else {
            beforeShot()
            try {
                capture(walk.secrets, size)
            } finally {
                afterShot()
            }
        }
        val screen = Screen(
            packageName = packageName,
            appName = appName(packageName),
            width = size.width(),
            height = size.height(),
            elements = if (hidden) emptyList() else walk.elements,
            screenshot = screenshot,
        )
        return Snapshot(screen, if (hidden) emptyMap() else walk.nodes)
    }

    /** The foreground app and everything readable on screen. */
    private fun readTree(size: Rect): Pair<String, Walk> {
        val roots = visibleWindows(size).mapNotNull { it.root }.ifEmpty { listOfNotNull(service.rootInActiveWindow) }
        // In split screen, a payment app in any window hides the whole screen.
        val packages = roots.map { it.packageName?.toString().orEmpty() }
        val packageName = packages.firstOrNull(SensitiveApps::isSensitive) ?: packages.lastOrNull().orEmpty()
        val walk = Walk(size)
        // Topmost window first, so the most relevant elements get the lowest numbers.
        roots.asReversed().forEach(walk::visit)
        return packageName to walk
    }

    /** App windows plus large system panels (notification shade, system dialogs), bottom layer first. */
    private fun visibleWindows(size: Rect): List<AccessibilityWindowInfo> = service.windows
        .filter { window ->
            when (window.type) {
                AccessibilityWindowInfo.TYPE_APPLICATION -> true
                AccessibilityWindowInfo.TYPE_SYSTEM -> {
                    val bounds = Rect()
                    window.getBoundsInScreen(bounds)
                    bounds.height() > size.height() / 4
                }
                else -> false
            }
        }
        .sortedBy { it.layer }

    private fun appName(packageName: String): String = runCatching {
        val manager = service.packageManager
        manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault(packageName)

    private inner class Walk(private val size: Rect) {
        val elements = mutableListOf<Element>()
        val nodes = HashMap<Int, AccessibilityNodeInfo>()
        val secrets = mutableListOf<Rect>()

        fun visit(root: AccessibilityNodeInfo) =
            ElementTree.walk(Node(root, size), secret = { secrets.add(it.bounds) }) { node, label -> add(node, label) }

        private fun add(node: Node, label: String) {
            val info = node.info
            val id = elements.size + 1
            val bounds = node.bounds
            elements.add(
                Element(
                    id = id,
                    role = role(info),
                    label = label,
                    bounds = Bounds(bounds.left, bounds.top, bounds.right, bounds.bottom),
                    hint = info.hintText?.toString().orEmpty(),
                    viewId = info.viewIdResourceName.orEmpty(),
                    clickable = info.isClickable,
                    editable = info.isEditable,
                    scrollable = info.isScrollable,
                    checked = if (info.isCheckable) info.isChecked else null,
                    selected = info.isSelected,
                    focused = info.isFocused,
                    password = info.isPassword,
                    enabled = info.isEnabled,
                ),
            )
            nodes[id] = info
        }

        private fun role(node: AccessibilityNodeInfo): String {
            val type = node.className?.toString().orEmpty().substringAfterLast('.')
            return when {
                node.isPassword -> "password field"
                node.isEditable -> "text field"
                type.contains("Switch") -> "switch"
                type.contains("CheckBox") -> "checkbox"
                type.contains("RadioButton") -> "radio button"
                type.contains("Button") -> "button"
                node.isScrollable -> "list"
                node.isClickable -> "button"
                type.contains("Image") -> "image"
                else -> "text"
            }
        }
    }

    /** [AccessibilityNodeInfo] as the element list sees it. Never reads the text of password fields. */
    private class Node(val info: AccessibilityNodeInfo, private val screen: Rect) : UiNode {
        val bounds = Rect().also(info::getBoundsInScreen)
        override val visible = info.isVisibleToUser && bounds.intersect(screen) && !bounds.isEmpty
        override val clickable get() = info.isClickable
        override val longClickable get() = info.isLongClickable
        override val editable get() = info.isEditable
        override val checkable get() = info.isCheckable
        override val scrollable get() = info.isScrollable
        override val password get() = info.isPassword
        override val label: String by lazy {
            if (info.isPassword) return@lazy ""
            val text = info.text?.toString()?.trim().orEmpty()
            val description = info.contentDescription?.toString()?.trim().orEmpty()
            if (info.isEditable && info.isShowingHintText) description else text.ifEmpty { description }
        }
        override val children: List<Node> by lazy {
            (0 until info.childCount).mapNotNull { i -> info.getChild(i)?.let { Node(it, screen) } }
        }
    }

    private suspend fun capture(secrets: List<Rect>, size: Rect): ByteArray? {
        // Android 11 allows one screenshot per second.
        val wait = lastShot + 1000 - SystemClock.uptimeMillis()
        if (wait > 0) delay(wait)
        var bitmap = takeScreenshot()
        if (bitmap == null) {
            delay(1000)
            bitmap = takeScreenshot()
        }
        lastShot = SystemClock.uptimeMillis()
        bitmap ?: return null

        val canvas = Canvas(bitmap)
        val black = Paint().apply { color = Color.BLACK }
        val scaleX = bitmap.width.toFloat() / size.width()
        val scaleY = bitmap.height.toFloat() / size.height()
        secrets.forEach {
            canvas.drawRect(it.left * scaleX, it.top * scaleY, it.right * scaleX, it.bottom * scaleY, black)
        }

        val longest = maxOf(bitmap.width, bitmap.height)
        val image = if (longest > MAX_SIDE) {
            val ratio = MAX_SIDE.toFloat() / longest
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * ratio).toInt(), (bitmap.height * ratio).toInt(), true)
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        image.compress(Bitmap.CompressFormat.JPEG, 70, out)
        return out.toByteArray()
    }

    private suspend fun takeScreenshot(): Bitmap? = suspendCancellableCoroutine { continuation ->
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            service.mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val buffer = result.hardwareBuffer
                    val bitmap = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                        ?.copy(Bitmap.Config.ARGB_8888, true)
                    buffer.close()
                    continuation.resume(bitmap)
                }

                override fun onFailure(errorCode: Int) = continuation.resume(null)
            },
        )
    }

    private companion object {
        const val MAX_SIDE = 1280
    }
}
