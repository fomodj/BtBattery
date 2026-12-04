package com.example.btbattery

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlin.math.roundToInt

internal data class StatusBarGeometry(val visible: Boolean, val bar: Rect? = null, val leftIcons: Rect? = null)

class StatusBarAccessibilityService : AccessibilityService() {
    companion object {
        internal var geometry: StatusBarGeometry? = null
            private set

        internal var activeService: StatusBarAccessibilityService? = null
            private set

        internal val connected: Boolean get() = activeService != null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var updateQueued = false
    private val barUpdate = Runnable {
        updateQueued = false
        publish(readGeometry())
    }

    override fun onServiceConnected() {
        activeService = this
        handler.post(barUpdate)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            event.packageName?.toString() != "com.android.systemui"
        ) return
        if (!updateQueued) {
            updateQueued = true
            handler.postDelayed(barUpdate, 120)
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(barUpdate)
        if (activeService === this) activeService = null
        publish(null)
        super.onDestroy()
    }

    private fun publish(next: StatusBarGeometry?) {
        if (geometry != next) {
            geometry = next
            BatteryMonitorService.onStatusBarGeometryChanged()
        }
    }

    private fun readGeometry(): StatusBarGeometry? {
        val metrics = resources.displayMetrics
        val maxHeight = (64 * metrics.density).roundToInt()
        val all = windows
        if (all.isEmpty()) return null
        for (window in all) {
            if (window.type != AccessibilityWindowInfo.TYPE_SYSTEM) continue
            val bounds = Rect().also(window::getBoundsInScreen)
            if (bounds.top !in 0..maxHeight || bounds.height() !in 1..maxHeight ||
                bounds.width() < metrics.widthPixels * 0.75f
            ) continue
            val root = window.root ?: continue
            try {
                if (root.packageName?.toString() == "com.android.systemui") {
                    val icons = leftIconBounds(root, bounds, metrics.density)
                    return StatusBarGeometry(true, bounds, icons)
                }
            } finally {
                recycle(root)
            }
        }
        // A system build can omit the bar from the accessibility tree. Let the window insets decide.
        return null
    }

    private fun leftIconBounds(root: AccessibilityNodeInfo, bar: Rect, density: Float): Rect? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        root.addChildrenTo(queue)
        val merged = Rect()
        val bounds = Rect()
        val center = bar.centerX()
        val minSize = (6 * density).roundToInt()
        val maxSize = (112 * density).roundToInt()
        try {
            repeat(120) {
                val node = queue.removeFirstOrNull() ?: return merged.takeUnless { it.isEmpty }
                try {
                    if (!node.isVisibleToUser) return@repeat
                    if (node.childCount > 0) {
                        node.addChildrenTo(queue)
                        return@repeat
                    }
                    node.getBoundsInScreen(bounds)
                    if (bar.contains(bounds) && bounds.right <= center - minSize &&
                        bounds.width() in minSize..maxSize && bounds.height() in minSize..maxSize
                    ) merged.union(bounds)
                } finally {
                    recycle(node)
                }
            }
            return merged.takeUnless { it.isEmpty }
        } finally {
            queue.forEach(::recycle)
        }
    }

    private fun AccessibilityNodeInfo.addChildrenTo(queue: ArrayDeque<AccessibilityNodeInfo>) {
        for (i in 0 until childCount.coerceAtMost(48)) getChild(i)?.let(queue::addLast)
    }

    @Suppress("DEPRECATION")
    private fun recycle(node: AccessibilityNodeInfo) = node.recycle()

}
