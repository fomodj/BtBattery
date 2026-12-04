package com.example.btbattery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BatteryReadingsTest {
    private val readings = BatteryReadings()

    @Test
    fun disconnectInvalidatesLiveValueButKeepsHistory() {
        readings.record("headset", 80, BatterySource.BLE, 100)
        readings.disconnected("headset")

        assertNull(readings.current("headset", 101))
        assertNull(readings.lastInConnection("headset"))
        assertEquals(80, readings.last("headset")?.level)

        readings.record("headset", 95, BatterySource.SYSTEM_EVENT, 110)
        assertEquals(95, readings.current("headset", 110)?.level)
    }

    @Test
    fun oldValuesExpireAndCannotOverrideNewReadings() {
        readings.record("headset", 65, BatterySource.BLE, 100)
        readings.record("headset", 80, BatterySource.SYSTEM_SNAPSHOT, 99)
        readings.record("other", 30, BatterySource.HFP, 100)

        assertEquals(65, readings.current("headset", 100)?.level)
        assertEquals(30, readings.current("other", 100)?.level)
        assertNull(readings.current("headset", 100 + BatteryReadings.FRESH_FOR_MS))
        assertEquals(BatterySource.BLE, readings.last("headset")?.source)
        assertEquals(65, readings.lastInConnection("headset")?.level)
    }
}
