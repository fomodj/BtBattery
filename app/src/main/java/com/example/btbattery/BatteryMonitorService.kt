package com.example.btbattery

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.*
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateFormat
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Date
import java.util.Locale

@SuppressLint("MissingPermission")
class BatteryMonitorService : Service() {
    companion object {
        const val CHANNEL_ID = "bt_battery_channel_v3"
        const val NOTIFY_ID = 1001
        const val ACTION_REFRESH = "com.example.btbattery.ACTION_REFRESH"

        const val PREFS_NAME = "bt_battery_prefs"
        const val KEY_ICON_STYLE = "icon_style_v3"
        const val KEY_PINNED_ADDRESS = "pinned_device_address"
        const val KEY_PREFER_X5 = "prefer_x5"
        const val KEY_OVERLAY_ENABLED = "overlay_enabled"
        const val KEY_HIDE_RECENTS = "hide_from_recents"
        const val KEY_KEEP_ALIVE = "keep_alive_enabled"
        const val KEY_USER_STOPPED = "user_manually_stopped"

        const val STYLE_BADGE = 0
        const val STYLE_RING = 1
        const val STYLE_BATTERY = 2

        private const val ACTION_BATTERY_CHANGED = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
        private const val EXTRA_BATTERY_LEVEL = "android.bluetooth.device.extra.BATTERY_LEVEL"
        private const val BLE_RETRY_MS = 5 * 60 * 1000L
        private const val DISPLAY_REFRESH_MS = 60_000L
        private var instance: BatteryMonitorService? = null

        internal fun onStatusBarGeometryChanged() {
            instance?.publishUi()
        }

        internal fun updatePresentation(preview: Boolean) {
            instance?.let { service ->
                service.preview = preview
                service.publishUi()
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences(PREFS_NAME, MODE_PRIVATE) }
    private val adapter get() = getSystemService(BluetoothManager::class.java)?.adapter
    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private val readings = BatteryReadings()
    private val profiles = mutableMapOf<Int, BluetoothProfile>()
    private val requestedProfiles = mutableSetOf<Int>()
    private val retryAt = mutableMapOf<String, Long>()
    private val bleStatus = mutableMapOf<String, String>()
    private val lastSystemLevel = mutableMapOf<String, Int>()
    private val previouslyDisconnected = mutableSetOf<String>()
    private var connectedAddresses = emptySet<String>()
    private var targetAddress: String? = null
    private var ui = BatteryUiState()
    private var preview = false
    private var ready = false
    private var receiversRegistered = false
    private var foregroundStarted = false
    private var manualRead = false
    private var lastNotification: Triple<String, Int, Int>? = null
    private val overlay by lazy { StatusBarOverlay(this, ::publishUi) }
    private val gattReader by lazy {
        GattBatteryReader(this, handler) { address, level, status ->
            if (ready && address == targetAddress && address in connectedAddresses) {
                if (level != null) readings.record(address, level, BatterySource.BLE, SystemClock.elapsedRealtime())
                bleStatus[address] = status
                scheduleRefresh()
            }
        }
    }

    private val refresh = Runnable { refreshDevices() }
    private val settleRefresh = Runnable { refreshDevices() }
    private val periodicRefresh = object : Runnable {
        override fun run() {
            if (!ready) return
            refreshDevices()
            handler.postDelayed(this, DISPLAY_REFRESH_MS)
        }
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (!ready) {
                adapter?.closeProfileProxy(profile, proxy)
                return
            }
            profiles[profile] = proxy
            scheduleRefresh()
        }

        override fun onServiceDisconnected(profile: Int) {
            profiles.remove(profile)
            requestedProfiles.remove(profile)
            scheduleRefresh()
        }
    }

    private val audioCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = scheduleRefresh(settle = true)
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = scheduleRefresh(settle = true)
    }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!ready || !MonitorStart.hasBluetoothPermission(this@BatteryMonitorService)) {
                scheduleRefresh()
                return
            }
            when (intent.action) {
                ACTION_BATTERY_CHANGED -> {
                    val device = getDeviceExtra(intent)
                    val level = intent.getIntExtra(EXTRA_BATTERY_LEVEL, -1)
                    if (device != null && level in 0..100) {
                        lastSystemLevel[device.address] = level
                        readings.record(device.address, level, BatterySource.SYSTEM_EVENT, SystemClock.elapsedRealtime())
                    }
                }
                BluetoothHeadset.ACTION_VENDOR_SPECIFIC_HEADSET_EVENT -> recordHfpReading(intent)
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) == BluetoothAdapter.STATE_ON) {
                        requestAudioProfiles()
                    }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    if (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR) == BluetoothDevice.BOND_NONE) {
                        getDeviceExtra(intent)?.address?.let(::invalidateConnection)
                    }
                }
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                "android.bluetooth.action.LE_AUDIO_CONNECTION_STATE_CHANGED" -> {
                    if (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_DISCONNECTED) {
                        getDeviceExtra(intent)?.address?.let { address ->
                            // A different connected audio profile can keep this device active.
                            if (profiles.values.none { it.connectedDevices.any { device -> device.address == address } }) {
                                invalidateConnection(address)
                            }
                        }
                    }
                }
            }
            scheduleRefresh(settle = true)
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (!MonitorStart.hasBluetoothPermission(this) || prefs.getBoolean(KEY_USER_STOPPED, false)) {
            if (!prefs.getBoolean(KEY_USER_STOPPED, false)) {
                MonitorStart.recordFailure(this, "启动监听", "缺少附近设备权限")
            }
            stopSelf()
            return
        }
        createNotificationChannel()
        try {
            showIdleNotification("等待耳机连接")
        } catch (_: SecurityException) {
            MonitorStart.recordFailure(this, "启动监听", "系统未授权启动前台监听")
            stopSelf()
            return
        } catch (_: IllegalStateException) {
            MonitorStart.recordFailure(this, "启动监听", "系统限制后台启动，请打开应用恢复监听")
            stopSelf()
            return
        }

        ready = true
        instance = this
        MonitorStart.clearFailure(this)
        try {
            registerBluetoothReceivers()
            audioManager?.registerAudioDeviceCallback(audioCallback, handler)
            requestAudioProfiles()
            handler.postDelayed(periodicRefresh, DISPLAY_REFRESH_MS)
        } catch (_: SecurityException) {
            stopForPermission()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!ready) return START_NOT_STICKY
        if (intent?.action == ACTION_REFRESH) manualRead = true
        refreshDevices()
        return if (prefs.getBoolean(KEY_KEEP_ALIVE, true)) START_STICKY else START_NOT_STICKY
    }

    private fun registerBluetoothReceivers() {
        val connections = IntentFilter().apply {
            addAction(ACTION_BATTERY_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                addAction("android.bluetooth.action.LE_AUDIO_CONNECTION_STATE_CHANGED")
            }
        }
        ContextCompat.registerReceiver(this, bluetoothReceiver, connections, ContextCompat.RECEIVER_EXPORTED)
        receiversRegistered = true
        val vendor = IntentFilter(BluetoothHeadset.ACTION_VENDOR_SPECIFIC_HEADSET_EVENT).apply {
            addCategory(BluetoothHeadset.VENDOR_SPECIFIC_HEADSET_EVENT_COMPANY_ID_CATEGORY + ".76")
        }
        ContextCompat.registerReceiver(this, bluetoothReceiver, vendor, ContextCompat.RECEIVER_EXPORTED)
    }

    private fun requestAudioProfiles() {
        val bluetooth = adapter ?: return
        val profileIds = mutableListOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) profileIds.add(BluetoothProfile.LE_AUDIO)
        profileIds.filterNot { it in requestedProfiles }.forEach { profile ->
            if (bluetooth.getProfileProxy(this, profileListener, profile)) requestedProfiles.add(profile)
        }
    }

    private fun scheduleRefresh(settle: Boolean = false) {
        if (!ready) return
        handler.removeCallbacks(refresh)
        handler.postDelayed(refresh, 120)
        if (settle) {
            handler.removeCallbacks(settleRefresh)
            handler.postDelayed(settleRefresh, 900)
        }
    }

    private fun invalidateConnection(address: String) {
        readings.disconnected(address)
        previouslyDisconnected.add(address)
        retryAt.remove(address)
        bleStatus.remove(address)
        if (gattReader.isReading(address)) gattReader.cancel()
    }

    private fun recordHfpReading(intent: Intent) {
        val cmd = intent.getStringExtra(BluetoothHeadset.EXTRA_VENDOR_SPECIFIC_HEADSET_EVENT_CMD)
        if (!cmd?.removePrefix("+").equals("IPHONEACCEV", ignoreCase = true)) return
        val address = getDeviceExtra(intent)?.address ?: return
        @Suppress("DEPRECATION")
        val args = intent.extras?.get(BluetoothHeadset.EXTRA_VENDOR_SPECIFIC_HEADSET_EVENT_ARGS) as? Array<*> ?: return
        val count = args.firstOrNull()?.toString()?.toIntOrNull() ?: return
        if (count <= 0 || count > (args.size - 1) / 2) return
        repeat(count) { index ->
            val key = args[index * 2 + 1]?.toString()?.toIntOrNull()
            val level = args[index * 2 + 2]?.toString()?.toIntOrNull()
            if (key == 1 && level != null && level in 0..9) {
                readings.record(address, (level + 1) * 10, BatterySource.HFP, SystemClock.elapsedRealtime())
                return
            }
        }
    }

    private fun refreshDevices() {
        if (!ready) return
        if (!MonitorStart.hasBluetoothPermission(this)) {
            stopForPermission()
            return
        }
        try {
            readConnectedDevices()
        } catch (_: SecurityException) {
            stopForPermission()
        }
    }

    private fun readConnectedDevices() {
        val bluetooth = adapter
        if (bluetooth == null || !bluetooth.isEnabled) {
            connectedAddresses.forEach(::invalidateConnection)
            readings.clearActive()
            connectedAddresses = emptySet()
            setTarget(null)
            ui = BatteryUiState(
                serviceRunning = true, deviceName = "蓝牙未开启",
                deviceSubtitle = "打开手机蓝牙后会自动刷新", diagnosticLog = "监听正常 · 等待蓝牙开启"
            )
            publishUi()
            return
        }
        requestAudioProfiles()
        val bonded = bluetooth.bondedDevices.orEmpty()
        val connected = linkedMapOf<String, BluetoothDevice>()
        profiles.values.forEach { profile -> profile.connectedDevices.forEach { connected[it.address] = it } }
        val outputs = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty().filter {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
        val audioAddresses = outputs.mapNotNull {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.address.takeIf(String::isNotBlank) else null
        }.toSet()
        val outputNames = outputs.mapNotNull { it.productName?.toString()?.lowercase(Locale.ROOT) }.toSet()
        val byName = bonded.groupBy { it.name?.lowercase(Locale.ROOT) }
        val pinned = prefs.getString(KEY_PINNED_ADDRESS, "").orEmpty()
        val preferX5 = prefs.getBoolean(KEY_PREFER_X5, false)
        bonded.forEach { device ->
            val name = device.name?.lowercase(Locale.ROOT)
            val uniqueOutput = name != null && name in outputNames && byName[name]?.size == 1
            val isAudio = device.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO
            val matched = device.address in audioAddresses || uniqueOutput ||
                Build.VERSION.SDK_INT >= 37 && (isAudio || device.address == pinned) &&
                (device.isConnected(BluetoothDevice.TRANSPORT_BREDR) || device.isConnected(BluetoothDevice.TRANSPORT_LE))
            if (matched) connected[device.address] = device
        }
        (connectedAddresses - connected.keys).forEach(::invalidateConnection)
        val now = SystemClock.elapsedRealtime()
        val newConnections = connected.keys - connectedAddresses
        connectedAddresses = connected.keys.toSet()
        connected.forEach { (address, device) ->
            if (address in newConnections || manualRead || address == targetAddress) {
                readSystemSnapshot(device, now)
            }
        }

        val a2dp = profiles[BluetoothProfile.A2DP] as? BluetoothA2dp
        val target = if (pinned.isNotEmpty()) {
            connected[pinned]
        } else {
            connected.values.filterNot(::isWearable).sortedWith(
                compareByDescending<BluetoothDevice> { a2dp?.isA2dpPlaying(it) == true }
                    .thenByDescending { it.address in audioAddresses }
                    .thenByDescending { preferX5 && isX5(it.name.orEmpty()) }
                    .thenByDescending { it.address == targetAddress }
                    .thenByDescending { readings.current(it.address, now) != null }
                    .thenBy { it.address }
            ).firstOrNull()
        }
        setTarget(target?.address)
        val paired = (bonded + connected.values).distinctBy { it.address }
            .filter { !isWearable(it) || it.address == pinned }
            .map { dev ->
                val isConnected = dev.address in connectedAddresses
                PairedDeviceInfo(dev.name ?: "未命名设备", dev.address, isConnected,
                    if (isConnected) readings.current(dev.address, now)?.level ?: -1 else -1)
            }.sortedWith(compareByDescending<PairedDeviceInfo> { it.connected }.thenBy { it.name })

        val refreshRequested = manualRead
        manualRead = false
        if (target == null) {
            val title = if (pinned.isNotEmpty()) "已锁定的耳机未连接" else "未检测到已连接耳机"
            ui = BatteryUiState(
                serviceRunning = true, deviceName = title, deviceSubtitle = "连上耳机后会自动更新",
                diagnosticLog = if (pinned.isNotEmpty()) "监听正常 · 锁定模式" else "监听正常 · 自动识别",
                pairedDevices = paired
            )
        } else {
            ui = describeTarget(target, paired, pinned.isNotEmpty(), now, refreshRequested)
        }
        publishUi()
    }

    private fun setTarget(address: String?) {
        if (targetAddress != address) {
            gattReader.cancel()
            targetAddress?.takeIf { bleStatus[it] == "正在读取 BLE 电量" }?.let {
                retryAt.remove(it)
                bleStatus.remove(it)
            }
            targetAddress = address
        }
    }

    private fun readSystemSnapshot(device: BluetoothDevice, now: Long) {
        val address = device.address
        val current = readings.current(address, now)
        if (current != null && current.source != BatterySource.SYSTEM_SNAPSHOT) return
        val level = getBatteryLevelReflection(device)
        if (level !in 0..100) return
        val priorSystemLevel = lastSystemLevel.put(address, level)
        if (priorSystemLevel == level &&
            (address in previouslyDisconnected || readings.lastInConnection(address) != null)
        ) return
        readings.record(address, level, BatterySource.SYSTEM_SNAPSHOT, now)
    }

    private fun describeTarget(
        target: BluetoothDevice, paired: List<PairedDeviceInfo>, locked: Boolean, now: Long, refreshRequested: Boolean
    ): BatteryUiState {
        val address = target.address
        val name = target.name ?: "蓝牙耳机"
        val value = readings.current(address, now)
        val last = readings.last(address)
        if (value == null && !gattReader.isReading(address) && (refreshRequested || now >= (retryAt[address] ?: 0L))) {
            retryAt[address] = now + BLE_RETRY_MS
            bleStatus[address] = "正在读取 BLE 电量"
            gattReader.start(target)
        }
        val diagnostic = buildString {
            append("监听正常 · ")
            append(if (locked) "锁定模式" else "自动识别")
            append("\n目标耳机：$name")
            if (last != null) {
                val date = Date(System.currentTimeMillis() - (now - last.receivedAt).coerceAtLeast(0))
                val time = DateFormat.getTimeFormat(this@BatteryMonitorService).format(date)
                append("\n")
                append(if (value == null) "上次读数" else "当前电量")
                append("：${last.level}% · ${last.source.label} · $time")
            } else {
                append("\n电量：等待耳机上报")
            }
            bleStatus[address]?.let { append("\n$it") }
        }
        val subtitle = when {
            value != null -> "已连接 · ${value.source.label}"
            gattReader.isReading(address) -> "已连接 · 正在读取电量"
            last != null -> "已连接 · 等待新的电量读数"
            else -> "已连接 · 暂无电量读数"
        }
        return BatteryUiState(true, name, subtitle, value?.level ?: -1, diagnostic, paired)
    }

    private fun publishUi() {
        if (!ready) return
        val level = ui.batteryLevel.takeIf { it in 0..100 }
        val lastLevel = targetAddress?.let(readings::lastInConnection)?.level
        val position = overlay.update(
            enabled = prefs.getBoolean(KEY_OVERLAY_ENABLED, true),
            level = level ?: lastLevel,
            connected = targetAddress != null,
            preview = preview,
            stale = level == null && lastLevel != null
        )
        val notificationTitle = if (level == null) ui.deviceSubtitle else ui.deviceName
        val notificationKey = Triple(notificationTitle, level ?: -1, getIconStyle())
        if (notificationKey != lastNotification) {
            if (level == null) showIdleNotification(notificationTitle) else updateConnectedNotification(ui.deviceName, level)
            lastNotification = notificationKey
        }
        val notifications = getSystemService(NotificationManager::class.java)
        val notificationsEnabled = notifications?.areNotificationsEnabled() == true &&
            notifications.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
        val notificationsStatus = if (notificationsEnabled) "已启用" else "系统设置中未允许"
        val displayed = ui.copy(diagnosticLog = "${ui.diagnosticLog}\n顶部贴片：$position\n通知卡片：$notificationsStatus")
        if (BatteryStateHolder.currentState != displayed) BatteryStateHolder.update(displayed)
    }

    private fun stopForPermission() {
        ready = false
        MonitorStart.recordFailure(this, "蓝牙监听已停止", "附近设备权限不可用")
        stopSelf()
    }

    private fun isWearable(device: BluetoothDevice): Boolean {
        if (device.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.WEARABLE) return true
        val name = device.name.orEmpty().uppercase(Locale.ROOT)
        return name.contains("WATCH") || name.contains("BAND") || name.contains("手环") || name.contains("手表")
    }

    private fun isX5(name: String): Boolean = name.contains("SHEYIN", ignoreCase = true) ||
        name.contains("奢音") || name.equals("X5", ignoreCase = true)

    @Suppress("DEPRECATION")
    private fun getDeviceExtra(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    private fun getBatteryLevelReflection(device: BluetoothDevice): Int = try {
        device.javaClass.getMethod("getBatteryLevel").invoke(device) as? Int ?: -1
    } catch (_: ReflectiveOperationException) {
        -1
    } catch (_: SecurityException) {
        -1
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (ready) {
            overlay.remove()
            publishUi()
        }
    }

    override fun onDestroy() {
        ready = false
        if (instance === this) instance = null
        if (receiversRegistered) unregisterReceiver(bluetoothReceiver)
        audioManager?.unregisterAudioDeviceCallback(audioCallback)
        handler.removeCallbacksAndMessages(null)
        gattReader.cancel()
        profiles.forEach { (profile, proxy) -> adapter?.closeProfileProxy(profile, proxy) }
        overlay.remove()
        val failure = MonitorStart.lastFailure(this)
        BatteryStateHolder.update(BatteryUiState(diagnosticLog = failure ?: "监听已停止"))
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
    private fun getIconStyle(): Int {
        return getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .getInt(KEY_ICON_STYLE, STYLE_BADGE)
    }

    private fun getLevelColor(level: Int): Int = when {
        level <= 20 -> Color.parseColor("#EF4444")
        level <= 45 -> Color.parseColor("#F59E0B")
        else -> Color.parseColor("#10B981")
    }

    private fun createCardGraphic(level: Int, iconStyle: Int): Bitmap {
        val size = 144
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val accent = getLevelColor(level)
        val text = level.toString()

        when (iconStyle) {
            STYLE_RING -> {
                val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(28, Color.red(accent), Color.green(accent), Color.blue(accent))
                    style = Paint.Style.FILL
                }
                canvas.drawCircle(size / 2f, size / 2f, size / 2f - 4f, bgPaint)

                val pad = 16f
                val oval = RectF(pad, pad, size - pad, size - pad)
                val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(60, Color.red(accent), Color.green(accent), Color.blue(accent))
                    style = Paint.Style.STROKE
                    strokeWidth = 13f
                }
                canvas.drawOval(oval, trackPaint)

                val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accent
                    style = Paint.Style.STROKE
                    strokeWidth = 13f
                    strokeCap = Paint.Cap.ROUND
                }
                canvas.drawArc(oval, -90f, 360f * (level / 100f), false, arcPaint)

                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accent
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    textSize = if (level == 100) 40f else 52f
                }
                val fm = textPaint.fontMetrics
                canvas.drawText(text, size / 2f, size / 2f - (fm.ascent + fm.descent) / 2f, textPaint)
            }

            STYLE_BATTERY -> {
                val bodyRect = RectF(10f, 32f, 122f, 112f)
                val fillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(30, Color.red(accent), Color.green(accent), Color.blue(accent))
                    style = Paint.Style.FILL
                }
                canvas.drawRoundRect(bodyRect, 20f, 20f, fillBg)

                val innerPad = 10f
                val maxW = (bodyRect.width() - innerPad * 2) * (level / 100f)
                if (maxW > 4f) {
                    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(85, Color.red(accent), Color.green(accent), Color.blue(accent))
                        style = Paint.Style.FILL
                    }
                    canvas.drawRoundRect(
                        RectF(bodyRect.left + innerPad, bodyRect.top + innerPad, bodyRect.left + innerPad + maxW, bodyRect.bottom - innerPad),
                        12f, 12f, fillPaint
                    )
                }

                val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accent
                    style = Paint.Style.STROKE
                    strokeWidth = 9f
                }
                canvas.drawRoundRect(bodyRect, 20f, 20f, strokePaint)

                val tipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accent
                    style = Paint.Style.FILL
                }
                canvas.drawRoundRect(RectF(126f, 56f, 136f, 88f), 5f, 5f, tipPaint)

                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accent
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    textSize = if (level == 100) 40f else 52f
                }
                val fm = textPaint.fontMetrics
                canvas.drawText(text, bodyRect.centerX(), bodyRect.centerY() - (fm.ascent + fm.descent) / 2f, textPaint)
            }

            else -> {
                val badgeRect = RectF(6f, 6f, size - 6f, size - 6f)
                val endColor = when {
                    level <= 20 -> Color.parseColor("#DC2626")
                    level <= 45 -> Color.parseColor("#D97706")
                    else -> Color.parseColor("#059669")
                }
                val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), accent, endColor, Shader.TileMode.CLAMP)
                }
                canvas.drawRoundRect(badgeRect, 34f, 34f, bgPaint)

                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    textSize = if (level == 100) 52f else 66f
                }
                val fm = textPaint.fontMetrics
                canvas.drawText(text, badgeRect.centerX(), badgeRect.centerY() - (fm.ascent + fm.descent) / 2f, textPaint)
            }
        }
        return bitmap
    }

    private fun createIdleCardGraphic(): Bitmap {
        val size = 144
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val rect = RectF(6f, 6f, size - 6f, size - 6f)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                Color.parseColor("#3B82F6"), Color.parseColor("#2563EB"),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(rect, 34f, 34f, bgPaint)

        val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 10f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawArc(RectF(36f, 34f, 108f, 106f), 180f, 180f, false, arcPaint)

        val earPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(30f, 68f, 48f, 106f), 9f, 9f, earPaint)
        canvas.drawRoundRect(RectF(96f, 68f, 114f, 106f), 9f, 9f, earPaint)
        return bitmap
    }

    private fun createProgressBarBitmap(level: Int, accentColor: Int): Bitmap {
        val w = 480
        val h = 16
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val radius = h / 2f

        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(45, 128, 128, 128)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), radius, radius, trackPaint)

        if (level in 1..100) {
            val fillW = (w * (level / 100f)).coerceAtLeast(h.toFloat())
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = accentColor
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(RectF(0f, 0f, fillW, h.toFloat()), radius, radius, fillPaint)
        }
        return bitmap
    }

    private fun contentIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun updateConnectedNotification(deviceName: String, level: Int) {
        val iconStyle = getIconStyle()
        val accent = getLevelColor(level)
        val cardBitmap = createCardGraphic(level, iconStyle)
        val barBitmap = createProgressBarBitmap(level, accent)

        val views = RemoteViews(packageName, R.layout.notification_battery).apply {
            setImageViewBitmap(R.id.ivNotifIcon, cardBitmap)
            setTextViewText(R.id.tvNotifName, deviceName)
            setTextViewText(R.id.tvNotifPercent, "$level%")
            setTextColor(R.id.tvNotifPercent, accent)
            setImageViewBitmap(R.id.ivNotifBar, barBitmap)
        }

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_headset)
            .setLargeIcon(cardBitmap)
            .setColor(accent)
            .setCustomContentView(views)
            .setCustomBigContentView(views)
            .setContentTitle("$deviceName · $level%")
            .setShowWhen(false)
            .setContentIntent(contentIntent())
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        postNotification(notification)
    }

    private fun showIdleNotification(title: String) {
        val idleBitmap = createIdleCardGraphic()
        val blue = Color.parseColor("#3B82F6")
        val emptyBar = createProgressBarBitmap(0, blue)

        val views = RemoteViews(packageName, R.layout.notification_battery).apply {
            setImageViewBitmap(R.id.ivNotifIcon, idleBitmap)
            setTextViewText(R.id.tvNotifName, title)
            setTextViewText(R.id.tvNotifPercent, "--")
            setTextColor(R.id.tvNotifPercent, Color.parseColor("#9CA3AF"))
            setImageViewBitmap(R.id.ivNotifBar, emptyBar)
        }

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_headset)
            .setLargeIcon(idleBitmap)
            .setColor(blue)
            .setCustomContentView(views)
            .setCustomBigContentView(views)
            .setContentTitle(title)
            .setShowWhen(false)
            .setContentIntent(contentIntent())
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()

        postNotification(notification)
    }

    private fun postNotification(notification: Notification) {
        if (!foregroundStarted) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFY_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFY_ID, notification)
            }
            foregroundStarted = true
        } else {
            getSystemService(NotificationManager::class.java).notify(NOTIFY_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "耳机电量卡片", NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false)
            description = "通知栏直接展示已连接蓝牙耳机电量与进度条"
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

}
