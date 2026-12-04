package com.example.btbattery

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import java.util.UUID

@SuppressLint("MissingPermission")
internal class GattBatteryReader(
    private val context: Context,
    private val handler: Handler,
    private val onResult: (address: String, level: Int?, status: String) -> Unit
) {
    private var active: BluetoothGatt? = null
    private var address: String? = null
    private val timeout = Runnable { finish(null, "BLE 读取超时") }

    fun start(device: BluetoothDevice) {
        cancel()
        address = device.address
        active = try {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (_: SecurityException) {
            finish(null, "BLE 权限不可用")
            return
        } catch (_: IllegalStateException) {
            finish(null, "蓝牙暂不可用")
            return
        }
        if (active == null) {
            finish(null, "无法建立 BLE 连接")
        } else {
            handler.postDelayed(timeout, 8_000)
        }
    }

    fun isReading(target: String): Boolean = address == target

    fun cancel() {
        handler.removeCallbacks(timeout)
        val gatt = active
        active = null
        address = null
        try {
            gatt?.close()
        } catch (_: SecurityException) {
            // Permission can be revoked while a read is in flight.
        }
    }

    private fun finish(level: Int?, status: String) {
        val target = address ?: return
        cancel()
        onResult(target, level, status)
    }

    private fun runFor(gatt: BluetoothGatt, operation: () -> Unit) {
        handler.post {
            if (active !== gatt) return@post
            try {
                operation()
            } catch (_: SecurityException) {
                finish(null, "BLE 权限不可用")
            }
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            runFor(gatt) {
                when {
                    status != BluetoothGatt.GATT_SUCCESS -> finish(null, "BLE 连接失败（$status）")
                    newState == BluetoothProfile.STATE_DISCONNECTED -> finish(null, "BLE 连接已断开")
                    newState == BluetoothProfile.STATE_CONNECTED && !gatt.discoverServices() ->
                        finish(null, "无法启动 BLE 服务发现")
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            runFor(gatt) {
                val battery = gatt.getService(BATTERY_SERVICE)?.getCharacteristic(LEVEL_CHARACTERISTIC)
                when {
                    status != BluetoothGatt.GATT_SUCCESS -> finish(null, "BLE 服务发现失败（$status）")
                    battery == null -> finish(null, "耳机未公开 BLE 电量服务")
                    !gatt.readCharacteristic(battery) -> finish(null, "无法发送 BLE 电量读取请求")
                }
            }
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            handleRead(gatt, characteristic.uuid, value, status)
        }

        @Deprecated("Used by Android 12 and earlier")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            @Suppress("DEPRECATION")
            handleRead(gatt, characteristic.uuid, characteristic.value?.copyOf(), status)
        }
    }

    private fun handleRead(gatt: BluetoothGatt, uuid: UUID, value: ByteArray?, status: Int) {
        runFor(gatt) {
            if (uuid != LEVEL_CHARACTERISTIC) return@runFor
            val level = value?.firstOrNull()?.toInt()?.and(0xff)?.takeIf { it in 0..100 }
            when {
                status != BluetoothGatt.GATT_SUCCESS -> finish(null, "BLE 电量读取失败（$status）")
                level == null -> finish(null, "BLE 电量数据无效")
                else -> finish(level, "BLE 读取成功")
            }
        }
    }

    private companion object {
        val BATTERY_SERVICE: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        val LEVEL_CHARACTERISTIC: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    }
}
