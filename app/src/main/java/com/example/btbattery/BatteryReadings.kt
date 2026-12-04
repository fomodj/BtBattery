package com.example.btbattery

internal enum class BatterySource(val label: String, val priority: Int) {
    SYSTEM_SNAPSHOT("系统电量查询", 0),
    HFP("耳机 HFP 上报", 1),
    BLE("BLE 电量服务", 2),
    SYSTEM_EVENT("系统电量广播", 3)
}

internal data class BatteryReading(val level: Int, val source: BatterySource, val receivedAt: Long)

internal class BatteryReadings {
    private val active = mutableMapOf<String, BatteryReading>()
    private val history = mutableMapOf<String, BatteryReading>()

    fun record(address: String, level: Int, source: BatterySource, now: Long) {
        if (level !in 0..100) return
        val current = active[address]
        if (current != null && (now < current.receivedAt ||
                now == current.receivedAt && source.priority < current.source.priority)
        ) return
        val reading = BatteryReading(level, source, now)
        active[address] = reading
        history[address] = reading
    }

    fun current(address: String, now: Long): BatteryReading? =
        active[address]?.takeIf { now - it.receivedAt < FRESH_FOR_MS }

    fun lastInConnection(address: String): BatteryReading? = active[address]

    fun last(address: String): BatteryReading? = history[address]

    fun disconnected(address: String) {
        active.remove(address)
    }

    fun clearActive() = active.clear()

    companion object {
        const val FRESH_FOR_MS = 5 * 60 * 1000L
    }
}
