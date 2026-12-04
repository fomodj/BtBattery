package com.example.btbattery

import kotlin.math.roundToInt

internal data class StatusBarPlacement(val x: Int, val topMargin: Int, val width: Int, val iconHeight: Int) {
    val windowHeight: Int get() = topMargin + iconHeight

    companion object {
        fun calculate(displayWidth: Int, leftIconsRight: Int?, density: Float): StatusBarPlacement {
            fun dp(value: Float) = (value * density).roundToInt()
            // Keep the same screen-relative origin and content offset as the original 4.1 overlay.
            val iconHeight = dp(20f)
            val width = (iconHeight * 1.38f).toInt()
            val maxX = ((displayWidth * 0.43f).toInt() - width).coerceAtLeast(dp(8f))
            val fallback = dp(64f).coerceAtMost(maxX)
            val followed = leftIconsRight?.takeIf { it >= dp(22f) }?.plus(dp(4f))
                ?.takeIf { it in fallback..maxX }
            return StatusBarPlacement(followed ?: fallback, dp(12f), width, iconHeight)
        }
    }
}
