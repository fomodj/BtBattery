package com.example.btbattery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusBarPlacementTest {
    @Test
    fun missingCoordinatesUseOriginalStatusBarPosition() {
        val slot = StatusBarPlacement.calculate(1200, null, 3f)
        assertEquals(StatusBarPlacement(x = 192, topMargin = 36, width = 82, iconHeight = 60), slot)
        assertEquals(96, slot.windowHeight)
    }

    @Test
    fun followsLeftIconsWithoutChangingVerticalPosition() {
        val slot = StatusBarPlacement.calculate(1200, 300, 3f)
        assertEquals(312, slot.x)
        assertEquals(36, slot.topMargin)
        assertTrue(slot.x + slot.width <= (1200 * 0.43f).toInt())
    }

    @Test
    fun invalidEdgesNeverShiftTheBadgeToTheCornerOrIntoTheCutout() {
        val fallback = StatusBarPlacement.calculate(1200, null, 3f)
        assertEquals(fallback, StatusBarPlacement.calculate(1200, 0, 3f))
        assertEquals(fallback, StatusBarPlacement.calculate(1200, 100, 3f))
        assertEquals(fallback, StatusBarPlacement.calculate(1200, 550, 3f))
    }
}
