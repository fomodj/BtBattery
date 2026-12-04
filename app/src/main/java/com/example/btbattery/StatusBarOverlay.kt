package com.example.btbattery

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.abs
import kotlin.math.roundToInt

internal class StatusBarOverlay(
    private val context: Context,
    private val onPlacementChanged: () -> Unit
) {
    private val applicationWindowContext by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val primaryDisplay = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            primaryDisplay?.let {
                context.createDisplayContext(it).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            } ?: context
        } else {
            context
        }
    }

    private var attached: BatteryIcon? = null
    private var currentWindow: WindowTarget? = null
    private var rejectedAlignment = false
    private var statusBarWasVisible = false
    private var statusBarHidden = false
    private var lastPlacement: StatusBarPlacement? = null

    fun update(enabled: Boolean, level: Int?, connected: Boolean, preview: Boolean, stale: Boolean): String {
        if (!enabled) return removeAndReport("已关闭")
        if (context.resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT) {
            rejectedAlignment = false
            return removeAndReport("横屏已隐藏")
        }
        if (level == null && !connected && !preview) return removeAndReport("等待耳机连接")
        val label = when {
            level != null && stale -> "~$level"
            level != null -> "$level"
            preview -> "70"
            else -> "–"
        }

        val geometry = StatusBarAccessibilityService.geometry
        val service = StatusBarAccessibilityService.activeService
        val appAllowed = Settings.canDrawOverlays(context)
        if (!appAllowed && service == null) return removeAndReport("请授予悬浮窗权限")
        val appContext = applicationWindowContext
        val appManager = appContext.getSystemService(WindowManager::class.java)
            ?: return removeAndReport("系统窗口暂不可用")
        val screen = screenLayout(appManager)
        val density = context.resources.displayMetrics.density
        val lens = screen.cutout
        val systemBar = geometry?.bar
        val icons = geometry?.leftIcons
        val statusHeight = maxOf(screen.statusHeight, systemBar?.bottom ?: 0, lens?.bottom ?: 0)
        val nativePosition = StatusBarPlacement.aligned(
            screen.width, statusHeight, lens?.left, icons?.right, icons?.centerY(), icons?.height(), density
        )
        val accessibilityManager = service?.getSystemService(WindowManager::class.java)
        val nativeTarget = accessibilityManager?.let { WindowTarget(it, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) }

        if (!rejectedAlignment && nativeTarget != null && nativePosition != null &&
            show(nativeTarget, nativePosition, label, centered = false)
        ) {
            return describe(label, stale, "已在状态栏图标旁显示")
        }
        if (statusBarHidden && !preview && geometry == null) {
            attached?.visibility = View.INVISIBLE
            return "全屏时已隐藏"
        }

        val fallback = StatusBarPlacement.belowBar(screen.width, statusHeight, density)
        val fallbackTarget = if (appAllowed) {
            WindowTarget(appManager, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        } else {
            nativeTarget ?: return removeAndReport("请授予悬浮窗权限")
        }
        if (!show(fallbackTarget, fallback, label, centered = true)) {
            return removeAndReport("系统暂未允许贴片，电量仍可在应用或通知中查看")
        }
        return describe(label, stale, "已在状态栏下方居中显示")
    }

    private fun describe(label: String, stale: Boolean, placement: String): String = when {
        label == "–" -> "$placement · 等待耳机上报"
        stale -> "$placement · ~ 表示上次电量"
        else -> placement
    }

    private fun screenLayout(wm: WindowManager): ScreenLayout {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = wm.maximumWindowMetrics
            val insets = metrics.windowInsets
            val width = metrics.bounds.width()
            val cutout = insets.displayCutout?.boundingRects?.firstOrNull {
                it.top <= (context.resources.displayMetrics.density * 8f).roundToInt() &&
                    it.centerX() in (width / 3)..(width * 2 / 3)
            }
            return ScreenLayout(width, insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top, cutout)
        }
        val size = Point()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealSize(size)
        return ScreenLayout(size.x, 0, null)
    }

    private fun show(target: WindowTarget, placement: StatusBarPlacement, label: String, centered: Boolean): Boolean {
        if (currentWindow != target) detach()
        return try {
            val existing = attached
            if (existing == null) {
                val ownerContext = if (target.type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) {
                    applicationWindowContext
                } else {
                    StatusBarAccessibilityService.activeService ?: context
                }
                val view = BatteryIcon(ownerContext)
                view.setLabel(label)
                ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets ->
                    watchBarVisibility(insets, view)
                    insets
                }
                target.manager.addView(view, params(target.type, placement, centered))
                attached = view
                currentWindow = target
                lastPlacement = placement
                ViewCompat.requestApplyInsets(view)
                checkAlignedBounds(view, placement, centered)
            } else {
                existing.setLabel(label)
                existing.visibility = View.VISIBLE
                if (lastPlacement != placement) {
                    target.manager.updateViewLayout(existing, params(target.type, placement, centered))
                    lastPlacement = placement
                    checkAlignedBounds(existing, placement, centered)
                }
            }
            true
        } catch (_: WindowManager.BadTokenException) {
            detach()
            false
        } catch (_: SecurityException) {
            detach()
            false
        } catch (_: IllegalArgumentException) {
            detach()
            false
        }
    }

    private fun checkAlignedBounds(view: View, expected: StatusBarPlacement, centered: Boolean) {
        if (centered) return
        view.postOnAnimation {
            if (attached !== view || !view.isLaidOut || lastPlacement != expected) return@postOnAnimation
            val position = IntArray(2)
            view.getLocationOnScreen(position)
            val tolerance = 6f * context.resources.displayMetrics.density
            if (abs(position[0] - expected.x) > tolerance || abs(position[1] - expected.y) > tolerance) {
                rejectedAlignment = true
                onPlacementChanged()
            }
        }
    }

    private fun watchBarVisibility(insets: WindowInsetsCompat, view: View) {
        val type = WindowInsetsCompat.Type.statusBars()
        if (insets.getInsetsIgnoringVisibility(type).top <= 0) return
        val visible = insets.isVisible(type)
        if (visible) statusBarWasVisible = true
        val hidden = statusBarWasVisible && !visible
        if (statusBarHidden == hidden) return
        statusBarHidden = hidden
        view.post { if (attached === view) onPlacementChanged() }
    }

    fun remove() {
        rejectedAlignment = false
        statusBarWasVisible = false
        statusBarHidden = false
        detach()
    }

    private fun detach() {
        val view = attached
        val target = currentWindow
        attached = null
        currentWindow = null
        lastPlacement = null
        if (view != null && target != null) {
            try {
                target.manager.removeViewImmediate(view)
            } catch (_: IllegalArgumentException) {
                // The system can detach a window when its permission or service is removed.
            }
        }
    }

    private fun removeAndReport(reason: String): String {
        remove()
        return reason
    }

    private fun params(type: Int, placement: StatusBarPlacement, centered: Boolean): WindowManager.LayoutParams {
        val appOverlay = type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val opacity = if (appOverlay && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(InputManager::class.java)?.maximumObscuringOpacityForTouch ?: 0.8f
        } else {
            1f
        }
        return WindowManager.LayoutParams(
            placement.width,
            placement.height,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or if (centered) Gravity.CENTER_HORIZONTAL else Gravity.LEFT
            x = if (centered) 0 else placement.x
            y = placement.y
            alpha = opacity
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setFitInsetsTypes(0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private data class WindowTarget(val manager: WindowManager, val type: Int)
    private data class ScreenLayout(val width: Int, val statusHeight: Int, val cutout: android.graphics.Rect?)

    private class BatteryIcon(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
        }
        private var label = ""

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun setLabel(value: String) {
            if (label != value) {
                label = value
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (label.isBlank() || width == 0 || height == 0) return
            canvas.save()
            canvas.scale(width / 34f, height / 16f)
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(220, 24, 24, 24)
            canvas.drawRoundRect(1f, 1.6f, 30.2f, 14.4f, 3f, 3f, paint)
            paint.color = Color.WHITE
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.15f
            canvas.drawRoundRect(1f, 1.6f, 30.2f, 14.4f, 3f, 3f, paint)
            paint.style = Paint.Style.FILL
            canvas.drawRoundRect(31.5f, 5.6f, 33.6f, 10.4f, 0.8f, 0.8f, paint)
            paint.textSize = if (label.length > 3) 9f else 10.6f
            val centerBaseline = 8f - (paint.ascent() + paint.descent()) / 2f
            canvas.drawText(label, 15.6f, centerBaseline, paint)
            canvas.restore()
        }
    }
}
