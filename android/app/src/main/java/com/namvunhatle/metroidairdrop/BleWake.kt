package com.namvunhatle.metroidairdrop

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Apple Continuity AirDrop BLE advertisement (company 0x004C, type 0x05, length 0x12).
 * macOS/iOS keep their AWDL radio asleep (and do not open an AirDrop receiver) until they
 * hear this beacon, so it is broadcast while this phone browses for or sends to a device.
 *
 * Payload layout taken from th0rgal/qualcomm-airdrop (MIT), android-app/AirDropBleWake.kt.
 */
object BleWake {
    private const val TAG = "BleWake"
    private const val APPLE = 0x004C
    private val PAYLOAD = byteArrayOf(
        0x05, 0x12,
        0, 0, 0, 0, 0, 0, 0, 0,
        0x01,
        0, 0, 0, 0, 0, 0, 0, 0,
        0x00,
    )

    private val lock = Any()
    private var adv: BluetoothLeAdvertiser? = null
    private var cb: AdvertiseCallback? = null

    @Volatile var lastResult: String = "not started"
        private set

    fun hasPermission(c: Context) =
        ContextCompat.checkSelfPermission(c, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED

    fun start(ctx: Context): Boolean = synchronized(lock) {
        val c = ctx.applicationContext
        if (cb != null) return true
        if (!hasPermission(c)) { lastResult = "BLUETOOTH_ADVERTISE not granted"; return false }
        val adapter = (c.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null || !adapter.isEnabled) { lastResult = "Bluetooth is off"; return false }
        val a = adapter.bluetoothLeAdvertiser ?: run { lastResult = "BLE advertising unsupported"; return false }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addManufacturerData(APPLE, PAYLOAD)
            .build()
        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(s: AdvertiseSettings?) { lastResult = "advertising"; Log.i(TAG, "started") }
            override fun onStartFailure(code: Int) {
                lastResult = "failed (code $code)"; Log.w(TAG, "failed $code")
                synchronized(lock) { if (cb === this) { cb = null; adv = null } }
            }
        }
        return runCatching {
            @Suppress("MissingPermission") a.startAdvertising(settings, data, callback)
            adv = a; cb = callback; true
        }.getOrElse { lastResult = "error: ${it.message}"; false }
    }

    fun stop() = synchronized(lock) {
        val a = adv; val c = cb
        adv = null; cb = null
        if (a != null && c != null) runCatching {
            @Suppress("MissingPermission") a.stopAdvertising(c)
        }
        lastResult = "stopped"
    }
}
