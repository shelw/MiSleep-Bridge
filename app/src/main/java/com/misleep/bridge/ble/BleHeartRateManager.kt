package com.misleep.bridge.ble

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import com.misleep.bridge.data.local.LocalHealthRepository
import com.misleep.bridge.data.local.LocalHeartRateSample
import com.misleep.bridge.data.local.LocalSources
import com.misleep.bridge.xiaomilogin.FingerprintUtil
import java.util.concurrent.Executors
import java.util.UUID

/**
 * Standard BLE Heart Rate broadcast reader (Heart Rate Service 0x180D,
 * Measurement characteristic 0x2A37).
 *
 * It only connects to a device the user explicitly picks from the scan list.
 * Samples are written to the local master database with source
 * "ble_heart_rate"; nothing is uploaded or written to Health Connect here.
 */
class BleHeartRateManager(private val context: Context) {

    interface Listener {
        fun onScanState(scanning: Boolean)
        fun onDevicesChanged(devices: List<DeviceInfo>)
        fun onConnectionState(state: String)
        fun onHeartRate(bpm: Int, timeSec: Long, deviceName: String)
        fun onError(message: String)
    }

    data class DeviceInfo(val name: String, val address: String)

    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var listener: Listener? = null
    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    private var connectedDevice: BluetoothDevice? = null
    private val found = LinkedHashMap<String, BluetoothDevice>()
    private var scanTimeout: Runnable? = null
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "misleep-ble-db").apply { isDaemon = true }
    }
    private val repository by lazy { LocalHealthRepository(appContext) }

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    fun hasPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            granted(Manifest.permission.BLUETOOTH_SCAN) &&
                granted(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            granted(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    fun isBluetoothEnabled(): Boolean {
        val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter?.isEnabled == true
    }

    fun startScan() {
        val current = listener ?: return
        if (!hasPermissions()) {
            current.onError("缺少蓝牙权限")
            return
        }
        val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter
        if (adapter == null) {
            current.onError("此设备不支持蓝牙")
            return
        }
        if (!adapter.isEnabled) {
            current.onError("请先开启系统蓝牙")
            return
        }
        val leScanner = adapter.bluetoothLeScanner
        if (leScanner == null) {
            current.onError("蓝牙 LE 扫描不可用")
            return
        }
        stopScan()
        found.clear()
        current.onDevicesChanged(emptyList())
        scanner = leScanner
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(HR_SERVICE))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        runCatching { leScanner.startScan(listOf(filter), settings, scanCallback) }
            .onFailure { current.onError("无法开始扫描：${it.javaClass.simpleName}") }
        current.onScanState(true)
        val timeout = Runnable { stopScan() }
        scanTimeout = timeout
        handler.postDelayed(timeout, SCAN_DURATION_MS)
    }

    fun stopScan() {
        scanTimeout?.let { handler.removeCallbacks(it) }
        scanTimeout = null
        val current = scanner
        scanner = null
        if (current != null) {
            runCatching { current.stopScan(scanCallback) }
            listener?.onScanState(false)
        }
    }

    fun connect(address: String) {
        val device = found[address] ?: return
        if (!hasPermissions()) {
            listener?.onError("缺少蓝牙权限")
            return
        }
        stopScan()
        disconnect()
        connectedDevice = device
        listener?.onConnectionState("正在连接 ${safeName(device)}…")
        val created = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                device.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            } else {
                device.connectGatt(appContext, false, gattCallback)
            }
        }.getOrNull()
        if (created == null) {
            connectedDevice = null
            listener?.onError("无法发起蓝牙连接")
        } else {
            gatt = created
        }
    }

    fun disconnect() {
        val current = gatt
        gatt = null
        connectedDevice = null
        if (current != null) {
            runCatching { current.disconnect() }
            runCatching { current.close() }
        }
    }

    fun release() {
        stopScan()
        disconnect()
        listener = null
        ioExecutor.shutdownNow()
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            val device = result?.device ?: return
            val address = runCatching { device.address }.getOrNull() ?: return
            if (found.containsKey(address)) return
            found[address] = device
            val list = found.map { DeviceInfo(safeName(it.value), it.key) }
            handler.post { listener?.onDevicesChanged(list) }
        }

        override fun onScanFailed(errorCode: Int) {
            scanner = null
            handler.post {
                listener?.onScanState(false)
                listener?.onError("扫描失败（错误码 $errorCode）")
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt?, status: Int, newState: Int) {
            // Ignore callbacks from a replaced/closed GATT so a late
            // disconnect cannot clear the newly created connection.
            if (g != null && g !== gatt) {
                runCatching { g.close() }
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                handler.post { listener?.onConnectionState("已连接，正在发现服务…") }
                runCatching { g?.discoverServices() }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                handler.post {
                    listener?.onConnectionState("已断开")
                }
                if (g === gatt) {
                    gatt = null
                    connectedDevice = null
                }
                runCatching { g?.close() }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt?, status: Int) {
            if (g != null && g !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                handler.post { listener?.onError("服务发现失败（$status）") }
                return
            }
            val characteristic = g?.getService(HR_SERVICE)?.getCharacteristic(HR_MEASUREMENT)
            if (characteristic == null) {
                handler.post { listener?.onError("该设备没有标准心率测量特征（0x2A37）") }
                return
            }
            runCatching { g.setCharacteristicNotification(characteristic, true) }
            val descriptor = characteristic.getDescriptor(CCCD)
            if (descriptor != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    runCatching {
                        g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    runCatching {
                        descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        g.writeDescriptor(descriptor)
                    }
                }
            }
            handler.post { listener?.onConnectionState("已连接 · 等待心率广播") }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (g !== gatt) return
            handleMeasurement(value)
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(
            g: BluetoothGatt?,
            characteristic: BluetoothGattCharacteristic?
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && g === gatt) {
                @Suppress("DEPRECATION")
                characteristic?.value?.let { handleMeasurement(it) }
            }
        }
    }

    private fun handleMeasurement(value: ByteArray) {
        if (value.isEmpty()) return
        val flags = value[0].toInt() and 0xFF
        val bpm = if ((flags and 0x01) != 0) {
            if (value.size < 3) return
            (value[1].toInt() and 0xFF) or ((value[2].toInt() and 0xFF) shl 8)
        } else {
            if (value.size < 2) return
            value[1].toInt() and 0xFF
        }
        if (bpm !in MIN_BPM..MAX_BPM) return
        val timeSec = System.currentTimeMillis() / 1000L
        val device = connectedDevice
        val name = safeName(device)
        val sid = runCatching { device?.address }.getOrNull()
        val raw = "{\"bpm\":$bpm,\"time\":$timeSec,\"ble\":true,\"device\":\"${name.replace("\"", "'")}\"}"
        val sample = LocalHeartRateSample(
            source = LocalSources.BLE_HEART_RATE,
            ts = timeSec,
            bpm = bpm,
            sid = sid,
            tzQuarters = null,
            updateTime = null,
            rawJson = raw,
            fingerprint = FingerprintUtil.sha256(raw, sid.orEmpty()),
            phone = false
        )
        // GATT callbacks arrive on a Binder thread; keep SQLite writes off it.
        runCatching { ioExecutor.execute { runCatching { repository.upsertHeartRates(listOf(sample)) } } }
        handler.post { listener?.onHeartRate(bpm, timeSec, name) }
    }

    private fun safeName(device: BluetoothDevice?): String {
        if (device == null) return "BLE 设备"
        return runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: "未命名设备"
    }

    private fun granted(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        val HR_SERVICE: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
        val HR_MEASUREMENT: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val SCAN_DURATION_MS = 10_000L
        private const val MIN_BPM = 20
        private const val MAX_BPM = 260
    }
}
