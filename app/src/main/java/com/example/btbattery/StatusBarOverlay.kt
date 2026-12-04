package com.example.btbattery

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.hardware.input.InputManager
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

internal class StatusBarOverlay(private val context: Context) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private var container: FrameLayout? = null
    private var icon: BatteryIcon? = null
    private var placement: StatusBarPlacement? = null
    private var seenVisibleBar = false
    private var hiddenByInsets = false
    private var previewActive = false

    fun update(enabled: Boolean, level: Int?, connected: Boolean, preview: Boolean, stale: Boolean): String {
        if (!enabled) return removeAndReport("已关闭")
        if (!Settings.canDrawOverlays(context)) return removeAndReport("请授予悬浮窗权限")
        if (context.resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT) {
            return removeAndReport("横屏已隐藏")
        }
        if (level == null && !connected && !preview) return removeAndReport("等待耳机连接")
        val wm = windowManager ?: return removeAndReport("系统窗口暂不可用")

        previewActive = preview
        val label = when {
            level != null && stale -> "~$level"
            level != null -> "$level"
            preview -> "70"
            else -> "–"
        }
        val metrics = context.resources.displayMetrics
        val geometry = StatusBarAccessibilityService.geometry
        val target = StatusBarPlacement.calculate(metrics.widthPixels, geometry?.leftIcons?.right, metrics.density)

        return try {
            val window = container
            val image = icon
            if (window == null || image == null) {
                val newIcon = BatteryIcon(context).apply { setLabel(label) }
                val newWindow = FrameLayout(context).apply {
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                    addView(newIcon, iconParams(target))
                }
                ViewCompat.setOnApplyWindowInsetsListener(newWindow) { _, insets ->
                    updateVisibility(insets, newIcon)
                    insets
                }
                wm.addView(newWindow, windowParams(target))
                container = newWindow
                icon = newIcon
                placement = target
                ViewCompat.requestApplyInsets(newWindow)
            } else {
                image.setLabel(label)
                if (placement != target) {
                    image.layoutParams = iconParams(target)
                    wm.updateViewLayout(window, windowParams(target))
                    placement = target
                }
            }
            val hidden = hiddenByInsets && geometry == null && !preview
            icon?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
            when {
                hidden -> "全屏时已隐藏"
                label == "–" -> "状态栏 · 等待耳机上报"
                stale -> "状态栏 · ~ 表示上次电量"
                else -> "已在状态栏显示"
            }
        } catch (_: WindowManager.BadTokenException) {
            removeAndReport("系统暂未允许贴片")
        } catch (_: SecurityException) {
            removeAndReport("系统暂未允许贴片")
        } catch (_: IllegalArgumentException) {
            removeAndReport("系统暂未允许贴片")
        }
    }

    private fun updateVisibility(insets: WindowInsetsCompat, image: BatteryIcon) {
        val type = WindowInsetsCompat.Type.statusBars()
        if (insets.getInsetsIgnoringVisibility(type).top <= 0) return
        val visible = insets.isVisible(type)
        if (visible) seenVisibleBar = true
        hiddenByInsets = seenVisibleBar && !visible
        image.visibility = if (hiddenByInsets && StatusBarAccessibilityService.geometry == null && !previewActive) {
            View.INVISIBLE
        } else {
            View.VISIBLE
        }
    }

    fun remove() {
        val window = container
        container = null
        icon = null
        placement = null
        seenVisibleBar = false
        hiddenByInsets = false
        if (window == null) return
        try {
            windowManager?.removeViewImmediate(window)
        } catch (_: IllegalArgumentException) {
            // The system can detach a window when overlay permission is revoked.
        }
    }

    private fun removeAndReport(reason: String): String {
        remove()
        return reason
    }

    private fun iconParams(target: StatusBarPlacement) =
        FrameLayout.LayoutParams(target.width, target.iconHeight).apply {
            topMargin = target.topMargin
        }

    private fun windowParams(target: StatusBarPlacement): WindowManager.LayoutParams {
        val touchOpacity = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(InputManager::class.java)?.maximumObscuringOpacityForTouch ?: 0.8f
        } else {
            1f
        }
        return WindowManager.LayoutParams(
            target.width,
            target.windowHeight,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = target.x
            y = 0
            alpha = touchOpacity
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setFitInsetsTypes(0)
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }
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
            canvas.translate(0f, height * 0.15f)
            canvas.scale(width / 34f, height * 0.7f / 16f)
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
