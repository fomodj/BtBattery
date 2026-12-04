package com.example.btbattery

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.switchmaterial.SwitchMaterial

class MainActivity : AppCompatActivity() {
    private lateinit var batteryRing: BatteryRingView
    private lateinit var tvDeviceName: TextView
    private lateinit var tvDeviceSub: TextView
    private lateinit var tvDeviceLog: TextView
    private lateinit var tvServiceBadge: TextView
    private lateinit var btnToggleService: MaterialButton
    private lateinit var chipGroupDevices: ChipGroup
    private lateinit var btnOverlayPerm: MaterialButton
    private lateinit var btnAccessibilityPerm: MaterialButton
    private lateinit var switchPreview: SwitchMaterial
    private lateinit var btnBatteryOpt: MaterialButton

    private val prefs by lazy { getSharedPreferences(BatteryMonitorService.PREFS_NAME, MODE_PRIVATE) }
    private var lastChipSignature = ""
    private var refreshAfterPermission = false

    private val requestBluetooth = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        bluetoothRequestPending = false
        if (granted && MonitorStart.hasBluetoothPermission(this)) {
            MonitorStart.request(this, "用户启动", refreshAfterPermission)
        } else {
            MonitorStart.recordFailure(this, "启动监听", "请在应用权限中允许附近设备")
        }
        refreshAfterPermission = false
    }

    private val requestNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        BatteryMonitorService.updatePresentation(switchPreview.isChecked)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        batteryRing = findViewById(R.id.batteryRing)
        tvDeviceName = findViewById(R.id.tvDeviceName)
        tvDeviceSub = findViewById(R.id.tvDeviceSub)
        tvDeviceLog = findViewById(R.id.tvDeviceLog)
        tvServiceBadge = findViewById(R.id.tvServiceBadge)
        btnToggleService = findViewById(R.id.btnToggleService)
        chipGroupDevices = findViewById(R.id.chipGroupDevices)
        btnOverlayPerm = findViewById(R.id.btnOverlayPerm)
        btnAccessibilityPerm = findViewById(R.id.btnAccessibilityPerm)
        switchPreview = findViewById(R.id.switchPreview)
        btnBatteryOpt = findViewById(R.id.btnBatteryOpt)
        setupDisplayControls()
        setupBackgroundControls()
        setupStyleControl()

        findViewById<MaterialButton>(R.id.btnRefresh).setOnClickListener {
            if (isStoppedByUser()) {
                tvDeviceLog.text = "监听已暂停，点击「启动监听」后可刷新。"
            } else {
                startFromUi(refresh = true)
            }
        }
        btnToggleService.setOnClickListener {
            if (BatteryStateHolder.currentState.serviceRunning) {
                prefs.edit().putBoolean(BatteryMonitorService.KEY_USER_STOPPED, true).apply()
                stopService(Intent(this, BatteryMonitorService::class.java))
            } else {
                prefs.edit().putBoolean(BatteryMonitorService.KEY_USER_STOPPED, false).apply()
                startFromUi(refresh = false)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        BatteryStateHolder.setListener(::renderState)
        applyExcludeFromRecents(prefs.getBoolean(BatteryMonitorService.KEY_HIDE_RECENTS, false))
        refreshSystemSettings()
        if (BatteryStateHolder.currentState.serviceRunning) {
            BatteryMonitorService.updatePresentation(switchPreview.isChecked)
        } else if (!isStoppedByUser() && MonitorStart.hasBluetoothPermission(this) && !bluetoothRequestPending) {
            MonitorStart.request(this, "打开应用后恢复")
        }
    }

    override fun onPause() {
        BatteryStateHolder.setListener(null)
        BatteryMonitorService.updatePresentation(false)
        super.onPause()
    }

    private var bluetoothRequestPending = false

    private fun startFromUi(refresh: Boolean) {
        if (MonitorStart.hasBluetoothPermission(this)) {
            MonitorStart.request(this, "用户启动", refresh)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !bluetoothRequestPending) {
            bluetoothRequestPending = true
            refreshAfterPermission = refresh
            requestBluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }

    private fun isStoppedByUser(): Boolean = prefs.getBoolean(BatteryMonitorService.KEY_USER_STOPPED, false)

    private fun setupDisplayControls() {
        btnOverlayPerm.setOnClickListener {
            openSetting(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        btnAccessibilityPerm.setOnClickListener { openSetting(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }

        val switchOverlay = findViewById<SwitchMaterial>(R.id.switchOverlay)
        switchOverlay.isChecked = prefs.getBoolean(BatteryMonitorService.KEY_OVERLAY_ENABLED, true)
        switchOverlay.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(BatteryMonitorService.KEY_OVERLAY_ENABLED, checked).apply()
            BatteryMonitorService.updatePresentation(switchPreview.isChecked)
        }
        switchPreview.isSaveEnabled = false
        switchPreview.setOnCheckedChangeListener { _, checked ->
            BatteryMonitorService.updatePresentation(checked)
        }

        val preferX5 = findViewById<SwitchMaterial>(R.id.switchPreferX5)
        preferX5.isChecked = prefs.getBoolean(BatteryMonitorService.KEY_PREFER_X5, false)
        preferX5.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(BatteryMonitorService.KEY_PREFER_X5, checked).apply()
            refreshWhileRunning()
        }

        findViewById<MaterialButton>(R.id.btnNotifySetting).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
                !prefs.getBoolean("notification_permission_requested", false)
            ) {
                prefs.edit().putBoolean("notification_permission_requested", true).apply()
                requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                openSetting(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                })
            }
        }
    }

    @SuppressLint("BatteryLife")
    private fun setupBackgroundControls() {
        val hideRecents = findViewById<SwitchMaterial>(R.id.switchHideRecents)
        val keepAlive = findViewById<SwitchMaterial>(R.id.switchKeepAlive)
        hideRecents.isChecked = prefs.getBoolean(BatteryMonitorService.KEY_HIDE_RECENTS, false)
        keepAlive.isChecked = prefs.getBoolean(BatteryMonitorService.KEY_KEEP_ALIVE, true)
        hideRecents.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(BatteryMonitorService.KEY_HIDE_RECENTS, checked).apply()
            applyExcludeFromRecents(checked)
        }
        keepAlive.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(BatteryMonitorService.KEY_KEEP_ALIVE, checked).apply()
            refreshWhileRunning()
        }

        btnBatteryOpt.setOnClickListener {
            openSetting(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        findViewById<MaterialButton>(R.id.btnMiuiAutostart).setOnClickListener {
            openSetting(Intent().setComponent(ComponentName(
                "com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"
            )))
        }
        findViewById<MaterialButton>(R.id.btnMiuiPower).setOnClickListener {
            openSetting(Intent().setComponent(ComponentName(
                "com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"
            )).putExtra("package_name", packageName).putExtra("package_label", getString(R.string.app_name)))
        }
        findViewById<MaterialButton>(R.id.btnAppInfo).setOnClickListener { openAppDetails() }
    }

    private fun setupStyleControl() {
        val styles = findViewById<MaterialButtonToggleGroup>(R.id.toggleIconStyle)
        styles.check(when (prefs.getInt(BatteryMonitorService.KEY_ICON_STYLE, BatteryMonitorService.STYLE_BADGE)) {
            BatteryMonitorService.STYLE_RING -> R.id.btnStyleRing
            BatteryMonitorService.STYLE_BATTERY -> R.id.btnStyleBattery
            else -> R.id.btnStyleBadge
        })
        styles.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                val style = when (id) {
                    R.id.btnStyleRing -> BatteryMonitorService.STYLE_RING
                    R.id.btnStyleBattery -> BatteryMonitorService.STYLE_BATTERY
                    else -> BatteryMonitorService.STYLE_BADGE
                }
                prefs.edit().putInt(BatteryMonitorService.KEY_ICON_STYLE, style).apply()
                BatteryMonitorService.updatePresentation(switchPreview.isChecked)
            }
        }
    }

    private fun refreshWhileRunning() {
        if (BatteryStateHolder.currentState.serviceRunning && !isStoppedByUser()) {
            MonitorStart.request(this, "更新设置")
        }
    }

    private fun openSetting(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            openAppDetails()
        } catch (_: SecurityException) {
            openAppDetails()
        }
    }

    private fun openAppDetails() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun applyExcludeFromRecents(hide: Boolean) {
        getSystemService(ActivityManager::class.java)?.appTasks?.forEach { it.setExcludeFromRecents(hide) }
    }

    private fun refreshSystemSettings() {
        btnOverlayPerm.text = if (Settings.canDrawOverlays(this)) "已允许悬浮窗" else "授予悬浮窗权限"
        btnAccessibilityPerm.text = if (StatusBarAccessibilityService.connected) {
            "已启用状态栏对齐"
        } else {
            "开启与系统图标对齐"
        }
        val ignored = getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) == true
        btnBatteryOpt.text = if (ignored) "已加入系统电池优化白名单" else "申请忽略电池优化"
    }

    private fun renderState(state: BatteryUiState) {
        batteryRing.setBatteryLevel(state.batteryLevel)
        tvDeviceName.text = state.deviceName
        tvDeviceSub.text = state.deviceSubtitle
        tvDeviceLog.text = if (state.serviceRunning) state.diagnosticLog else {
            MonitorStart.lastFailure(this) ?: if (isStoppedByUser()) "监听已手动暂停" else state.diagnosticLog
        }
        tvServiceBadge.text = if (state.serviceRunning) "● 监听中" else "○ 已停止"
        btnToggleService.text = if (state.serviceRunning) "停止监听" else "启动监听"
        switchPreview.isEnabled = state.serviceRunning
        renderDeviceChips(state.pairedDevices)
    }

    private fun renderDeviceChips(devices: List<PairedDeviceInfo>) {
        val pinned = prefs.getString(BatteryMonitorService.KEY_PINNED_ADDRESS, "").orEmpty()
        val signature = pinned + devices.toString()
        if (signature == lastChipSignature) return
        lastChipSignature = signature
        chipGroupDevices.removeAllViews()
        addDeviceChip("自动识别", "", pinned.isEmpty())
        devices.forEach { device ->
            val label = buildString {
                if (device.connected) append("● ")
                append(device.name)
                if (device.battery in 0..100) append(" (${device.battery}%)")
            }
            addDeviceChip(label, device.address, pinned == device.address)
        }
    }

    private fun addDeviceChip(label: String, address: String, selected: Boolean) {
        chipGroupDevices.addView(Chip(this).apply {
            id = android.view.View.generateViewId()
            text = label
            isCheckable = true
            isChecked = selected
            setOnClickListener {
                prefs.edit().putString(BatteryMonitorService.KEY_PINNED_ADDRESS, address).apply()
                refreshWhileRunning()
            }
        })
    }
}
