package com.example.btbattery

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

internal object MonitorStart {
    private const val LAST_FAILURE = "last_monitor_start_failure"

    fun hasBluetoothPermission(context: Context): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Manifest.permission.BLUETOOTH_CONNECT
        } else {
            Manifest.permission.BLUETOOTH
        }
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    fun request(context: Context, reason: String, refresh: Boolean = false): Boolean {
        val prefs = context.getSharedPreferences(BatteryMonitorService.PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(BatteryMonitorService.KEY_USER_STOPPED, false)) return false
        if (!hasBluetoothPermission(context)) {
            recordFailure(context, reason, "缺少附近设备权限")
            return false
        }
        val intent = Intent(context, BatteryMonitorService::class.java).apply {
            if (refresh) action = BatteryMonitorService.ACTION_REFRESH
        }
        return try {
            ContextCompat.startForegroundService(context, intent)
            true
        } catch (_: SecurityException) {
            recordFailure(context, reason, "系统未授权启动前台监听")
            false
        } catch (_: IllegalStateException) {
            recordFailure(context, reason, "系统限制后台启动，请打开应用恢复监听")
            false
        }
    }

    fun recordFailure(context: Context, reason: String, message: String) {
        val diagnostic = "$reason：$message"
        context.getSharedPreferences(BatteryMonitorService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(LAST_FAILURE, diagnostic).apply()
        BatteryStateHolder.update(BatteryUiState(deviceSubtitle = message, diagnosticLog = diagnostic))
    }

    fun lastFailure(context: Context): String? =
        context.getSharedPreferences(BatteryMonitorService.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(LAST_FAILURE, null)

    fun clearFailure(context: Context) {
        context.getSharedPreferences(BatteryMonitorService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(LAST_FAILURE).apply()
    }
}
