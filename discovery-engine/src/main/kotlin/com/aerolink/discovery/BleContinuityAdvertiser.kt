package com.aerolink.discovery

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.aerolink.protocol.AirDropConstants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class BleAdvertStatus(
    val isAdvertising: Boolean = false,
    val arm: BleAdvertArm = BleAdvertArm.LEGACY_V1,
    val detail: String = "Idle",
    val lastErrorCode: Int? = null,
    val payloadHex: String? = null,
)

/**
 * Broadcasts Apple Continuity AirDrop BLE wake-up advertisements (company ID `0x004C`,
 * type `0x05`, length `0x12`) using Android's public [BluetoothLeAdvertiser] API.
 * Works on stock unrooted Android once `BLUETOOTH_ADVERTISE` is granted.
 */
class BleContinuityAdvertiser(private val context: Context) {
    private val appContext = context.applicationContext
    private val _status = MutableStateFlow(BleAdvertStatus())
    val status: StateFlow<BleAdvertStatus> = _status.asStateFlow()

    private val lock = Any()
    private var advertiser: BluetoothLeAdvertiser? = null
    private var activeCallback: AdvertiseCallback? = null

    fun hasPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_ADVERTISE,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun isBluetoothEnabled(): Boolean {
        val mgr = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return mgr?.adapter?.isEnabled == true
    }

    fun start(arm: BleAdvertArm = BleAdvertArm.LEGACY_V1, lowPower: Boolean = false): Boolean =
        synchronized(lock) {
            stopLocked(updateState = false)

            if (!hasPermission()) {
                _status.value = BleAdvertStatus(
                    isAdvertising = false,
                    arm = arm,
                    detail = "BLUETOOTH_ADVERTISE permission not granted",
                )
                return false
            }

            val mgr = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = mgr?.adapter
            if (adapter == null || !adapter.isEnabled) {
                _status.value = BleAdvertStatus(
                    isAdvertising = false,
                    arm = arm,
                    detail = "Bluetooth is turned off",
                )
                return false
            }

            val adv = adapter.bluetoothLeAdvertiser
            if (adv == null) {
                _status.value = BleAdvertStatus(
                    isAdvertising = false,
                    arm = arm,
                    detail = "BLE advertising not supported by this adapter",
                )
                return false
            }

            val payload = BleAdvertPayload.build(arm)
            val payloadHex = BleAdvertPayload.toHex(payload)
            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(
                    if (lowPower) AdvertiseSettings.ADVERTISE_MODE_BALANCED
                    else AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY,
                )
                .setTxPowerLevel(
                    if (lowPower) AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM
                    else AdvertiseSettings.ADVERTISE_TX_POWER_HIGH,
                )
                .setConnectable(false)
                .setTimeout(0)
                .build()

            val data = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addManufacturerData(AirDropConstants.APPLE_COMPANY_ID, payload)
                .build()

            val callback = object : AdvertiseCallback() {
                override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                    synchronized(lock) {
                        if (activeCallback === this) {
                            _status.value = BleAdvertStatus(
                                isAdvertising = true,
                                arm = arm,
                                detail = "Broadcasting 0x004C type 0x05 (${arm.label})",
                                payloadHex = payloadHex,
                            )
                        }
                    }
                }

                override fun onStartFailure(errorCode: Int) {
                    synchronized(lock) {
                        if (activeCallback === this) {
                            advertiser = null
                            activeCallback = null
                            _status.value = BleAdvertStatus(
                                isAdvertising = false,
                                arm = arm,
                                detail = "BLE advertise failed: ${errorName(errorCode)} ($errorCode)",
                                lastErrorCode = errorCode,
                                payloadHex = payloadHex,
                            )
                        }
                    }
                }
            }

            return runCatching {
                _status.value = BleAdvertStatus(
                    isAdvertising = false,
                    arm = arm,
                    detail = "Starting BLE Continuity advertisement...",
                    payloadHex = payloadHex,
                )
                @Suppress("MissingPermission")
                adv.startAdvertising(settings, data, callback)
                advertiser = adv
                activeCallback = callback
                true
            }.getOrElse { e ->
                _status.value = BleAdvertStatus(
                    isAdvertising = false,
                    arm = arm,
                    detail = "BLE advertise exception: ${e.message}",
                )
                false
            }
        }

    fun stop() = synchronized(lock) {
        stopLocked(updateState = true)
    }

    private fun stopLocked(updateState: Boolean) {
        val adv = advertiser
        val cb = activeCallback
        advertiser = null
        activeCallback = null
        if (adv != null && cb != null) {
            runCatching {
                @Suppress("MissingPermission")
                adv.stopAdvertising(cb)
            }
        }
        if (updateState) {
            _status.value = BleAdvertStatus(isAdvertising = false, detail = "Stopped")
        }
    }

    private fun errorName(code: Int): String = when (code) {
        AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE -> "DATA_TOO_LARGE"
        AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "TOO_MANY_ADVERTISERS"
        AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED -> "ALREADY_STARTED"
        AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR -> "INTERNAL_ERROR"
        AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "FEATURE_UNSUPPORTED"
        else -> "UNKNOWN"
    }
}
