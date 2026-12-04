package com.example.btbattery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusBarPlacementTest {
    @Test
    fun unknownOrClippedCoordinatesCannotPlaceBadgeAtOrigin() {
        assertNull(StatusBarPlacement.aligned(1080, 105, 503, null, null, null, 3f))
        assertNull(StatusBarPlacement.aligned(1080, 105, 503, 0, 1, 40, 3f))
        assertNull(StatusBarPlacement.aligned(1080, 105, 503, 420, 51, 40, 3f))
        assertNull(StatusBarPlacement.aligned(1080, 32, 503, 300, 0, 40, 3f))
        val fallback = StatusBarPlacement.belowBar(1080, 0, 3f)
        assertEquals(540, fallback.x + fallback.width / 2)
        assertTrue(fallback.y > 3 * 40)
    }

    @Test
    fun alignmentLeavesGapBeforeCenterCutout() {
        val slot = requireNotNull(StatusBarPlacement.aligned(1080, 105, 503, 302, 44, 40, 3f))
        assertEquals(320, slot.x)
        assertTrue(slot.x + slot.width <= 503 - 18)
        assertTrue(slot.y >= 9 && slot.y + slot.height <= 105 - 9)
    }

    @Test
    fun fallbackCentersBelowTheActualTopInset() {
        val slot = StatusBarPlacement.belowBar(1080, 150, 3f)
        assertEquals(540, slot.x + slot.width / 2)
        assertEquals(168, slot.y)
    }
}
