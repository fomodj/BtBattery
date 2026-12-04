package com.example.btbattery

import kotlin.math.roundToInt

internal data class StatusBarPlacement(val x: Int, val y: Int, val width: Int, val height: Int) {
    // Insets are screen coordinates. Missing or implausible icon bounds use the centered fallback.
    companion object {
        fun aligned(
            displayWidth: Int,
            statusHeight: Int,
            cutoutLeft: Int?,
            iconsRight: Int?,
            iconsCenterY: Int?,
            iconsHeight: Int?,
            density: Float
        ): StatusBarPlacement? {
            fun dp(value: Float) = (value * density).roundToInt()
            val right = iconsRight ?: return null
            val center = iconsCenterY ?: return null
            val height = (iconsHeight ?: dp(14f)).coerceIn(dp(13f), dp(16f))
            val width = (height * 2.1f).roundToInt()
            val minTop = dp(3f)
            val maxTop = statusHeight - height - minTop
            val rightLimit = minOf(cutoutLeft ?: displayWidth / 2, displayWidth / 2) - dp(6f)
            val x = right + dp(6f)
            if (right < dp(22f) || x + width > rightLimit || maxTop < minTop ||
                center !in minTop until statusHeight
            ) return null
            return StatusBarPlacement(x, (center - height / 2).coerceIn(minTop, maxTop), width, height)
        }

        fun belowBar(displayWidth: Int, topInset: Int, density: Float): StatusBarPlacement {
            fun dp(value: Float) = (value * density).roundToInt()
            val width = dp(38f).coerceAtMost(displayWidth - dp(24f)).coerceAtLeast(1)
            val safeTop = topInset.coerceAtLeast(dp(40f)) + dp(6f)
            return StatusBarPlacement((displayWidth - width) / 2, safeTop, width, dp(19f))
        }
    }
}
