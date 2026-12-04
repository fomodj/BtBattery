package com.example.btbattery

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.hardware.input.InputManager
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.roundToInt

internal class StatusBarOverlay(
    private val context: Context,
    private val onInsetsChanged: () -> Unit
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private var attached: BatteryIcon? = null
    private var lastLayout: OverlayLayout? = null
    private var insets: WindowInsetsCompat? = null

    fun update(enabled: Boolean, level: Int?): String {
        when {
            !enabled -> return removeAndReport("已关闭")
            !Settings.canDrawOverlays(context) -> return removeAndReport("缺少悬浮窗权限")
            context.resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT ->
                return removeAndReport("横屏已隐藏")
            level == null -> return removeAndReport("等待有效电量")
        }

        val wm = windowManager ?: return removeAndReport("无法取得窗口管理器")
        val displayBounds: Rect
        val baseInsets: WindowInsetsCompat?
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = wm.maximumWindowMetrics
            displayBounds = metrics.bounds
            baseInsets = WindowInsetsCompat.toWindowInsetsCompat(metrics.windowInsets)
        } else {
            @Suppress("DEPRECATION")
            displayBounds = Rect().also { wm.defaultDisplay.getRectSize(it) }
            baseInsets = null
        }

        val systemBar = StatusBarAccessibilityService.geometry
        val currentInsets = insets
        val statusType = WindowInsetsCompat.Type.statusBars()
        val statusHeight = currentInsets?.getInsetsIgnoringVisibility(statusType)?.top?.takeIf { it > 0 }
            ?: baseInsets?.getInsetsIgnoringVisibility(statusType)?.top?.takeIf { it > 0 }
        val cutouts = currentInsets?.displayCutout?.boundingRects?.takeIf { it.isNotEmpty() }
            ?: baseInsets?.displayCutout?.boundingRects.orEmpty()
        val topCutout = cutouts.firstOrNull { it.top <= dp(8) && it.centerX() in
            (displayBounds.width() / 3)..(displayBounds.width() * 2 / 3) }
        val leftIcons = systemBar?.leftIcons
        val systemBarBounds = systemBar?.bar

        val iconHeight = leftIcons?.height()?.coerceIn(dp(10), dp(15)) ?: dp(12)
        val iconWidth = (iconHeight * 1.95f).roundToInt()
        val edgeGap = dp(4)
        val endOfSlot = topCutout?.left?.minus(dp(7))
            ?: (displayBounds.width() / 2 - dp(8))
        val proposedX = leftIcons?.right?.plus(edgeGap) ?: topCutout?.let { endOfSlot - iconWidth }
        val fits = proposedX != null && proposedX >= dp(8) && proposedX + iconWidth <= endOfSlot
        val yCenter = leftIcons?.centerY()
            ?: topCutout?.centerY()
            ?: systemBarBounds?.centerY()
            ?: statusHeight?.div(2)
        val barVisible = (currentInsets?.isVisible(statusType) ?: true) || systemBar?.visible == true
        val show = barVisible && fits && yCenter != null
        val layout = if (show) {
            OverlayLayout(proposedX!!, (yCenter!! - iconHeight / 2).coerceAtLeast(0), iconWidth, iconHeight, true)
        } else {
            // Keep a transparent window attached so visibility and cutout changes can be observed.
            OverlayLayout(0, 0, 1, 1, false)
        }

        return try {
            val icon = attached
            if (icon == null) {
                val newIcon = BatteryIcon(context)
                newIcon.setLevel(level)
                ViewCompat.setOnApplyWindowInsetsListener(newIcon) { view, next ->
                    if (insets != next) {
                        insets = next
                        view.post { if (attached === view) onInsetsChanged() }
                    }
                    next
                }
                wm.addView(newIcon, createParams(layout))
                attached = newIcon
                lastLayout = layout
                ViewCompat.requestApplyInsets(newIcon)
            } else {
                icon.setLevel(level)
                if (layout != lastLayout) {
                    wm.updateViewLayout(icon, createParams(layout))
                    lastLayout = layout
                }
            }
            when {
                !barVisible -> "全屏时已隐藏"
                !fits -> "顶部暂无可用位置，电量仍在通知中"
                !show -> "正在获取状态栏位置"
                leftIcons != null -> "已对齐系统状态栏图标"
                else -> "已按屏幕挖孔自动对齐"
            }
        } catch (_: SecurityException) {
            removeAndReport("系统阻止了悬浮窗")
        } catch (_: WindowManager.BadTokenException) {
            removeAndReport("系统未接收悬浮窗")
        } catch (_: IllegalArgumentException) {
            removeAndReport("系统已移除悬浮窗")
        }
    }

    fun remove() {
        val icon = attached ?: return
        attached = null
        lastLayout = null
        insets = null
        if (icon.isAttachedToWindow) {
            try {
                windowManager?.removeViewImmediate(icon)
            } catch (_: IllegalArgumentException) {
                // The window can already be detached when overlay permission is revoked.
            }
        }
    }

    private fun removeAndReport(reason: String): String {
        remove()
        return reason
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    private fun createParams(layout: OverlayLayout): WindowManager.LayoutParams {
        val touchOpacity = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(InputManager::class.java)?.maximumObscuringOpacityForTouch ?: 0.8f
        } else {
            1f
        }
        return WindowManager.LayoutParams(
            layout.width,
            layout.height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = layout.x
            y = layout.y
            alpha = if (layout.visible) touchOpacity else 0f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private data class OverlayLayout(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val visible: Boolean
    )

    private class BatteryIcon(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
        }
        private var level = -1

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun setLevel(value: Int) {
            if (level != value) {
                level = value
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (level !in 0..100 || width < 2 || height < 2) return
            canvas.save()
            canvas.scale(width / 24f, height / 12f)
            val darkUi = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
            val foreground = if (darkUi) Color.WHITE else Color.BLACK
            val outline = if (darkUi) Color.BLACK else Color.WHITE
            paint.style = Paint.Style.STROKE
            paint.color = outline
            paint.strokeWidth = 2.6f
            canvas.drawRoundRect(1.5f, 1.5f, 21.3f, 10.5f, 2f, 2f, paint)
            paint.color = foreground
            paint.strokeWidth = 1.3f
            canvas.drawRoundRect(1.5f, 1.5f, 21.3f, 10.5f, 2f, 2f, paint)
            paint.style = Paint.Style.FILL
            canvas.drawRoundRect(22.6f, 4.25f, 23.9f, 7.75f, 0.65f, 0.65f, paint)
            paint.textSize = 7.2f
            paint.color = outline
            paint.strokeWidth = 1.5f
            paint.style = Paint.Style.STROKE
            canvas.drawText(level.toString(), 11.4f, 8.5f, paint)
            paint.color = foreground
            paint.style = Paint.Style.FILL
            canvas.drawText(level.toString(), 11.4f, 8.5f, paint)
            canvas.restore()
        }
    }
}
