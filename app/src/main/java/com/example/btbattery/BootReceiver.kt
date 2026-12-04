package com.example.btbattery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reason = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> "开机恢复"
            Intent.ACTION_MY_PACKAGE_REPLACED -> "更新后恢复"
            else -> return
        }
        val prefs = context.getSharedPreferences(BatteryMonitorService.PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(BatteryMonitorService.KEY_KEEP_ALIVE, true)) {
            MonitorStart.request(context, reason)
        }
    }
}
