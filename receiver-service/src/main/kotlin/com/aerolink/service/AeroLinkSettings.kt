package com.aerolink.service

import android.content.Context
import android.os.Build
import com.aerolink.discovery.BleAdvertArm
import com.aerolink.protocol.AirDropConstants
import com.aerolink.protocol.ReceiverVisibility
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AeroLinkSettings(
    val deviceName: String,
    val visibility: ReceiverVisibility,
    val bleAdvertArm: BleAdvertArm,
    val maxTransferBytes: Long,
    val saveSubFolder: String,
)

class AeroLinkSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("aerolink_settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AeroLinkSettings> = _settings.asStateFlow()

    fun updateDeviceName(name: String) {
        val clean = name.trim().take(48).ifEmpty { defaultDeviceName() }
        prefs.edit().putString(KEY_DEVICE_NAME, clean).apply()
        _settings.value = _settings.value.copy(deviceName = clean)
    }

    fun updateVisibility(visibility: ReceiverVisibility) {
        prefs.edit().putString(KEY_VISIBILITY, visibility.name).apply()
        _settings.value = _settings.value.copy(visibility = visibility)
    }

    fun updateBleArm(arm: BleAdvertArm) {
        prefs.edit().putString(KEY_BLE_ARM, arm.name).apply()
        _settings.value = _settings.value.copy(bleAdvertArm = arm)
    }

    fun updateMaxTransferMb(maxMb: Int) {
        val clamped = maxMb.coerceIn(50, 8192)
        val bytes = clamped.toLong() * 1024L * 1024L
        prefs.edit().putLong(KEY_MAX_BYTES, bytes).apply()
        _settings.value = _settings.value.copy(maxTransferBytes = bytes)
    }

    private fun load(): AeroLinkSettings {
        val name = prefs.getString(KEY_DEVICE_NAME, null)?.takeIf { it.isNotBlank() } ?: defaultDeviceName()
        val vis = runCatching {
            ReceiverVisibility.valueOf(prefs.getString(KEY_VISIBILITY, ReceiverVisibility.EVERYONE.name)!!)
        }.getOrDefault(ReceiverVisibility.EVERYONE)
        val arm = runCatching {
            BleAdvertArm.valueOf(prefs.getString(KEY_BLE_ARM, BleAdvertArm.LEGACY_V1.name)!!)
        }.getOrDefault(BleAdvertArm.LEGACY_V1)
        val maxBytes = prefs.getLong(KEY_MAX_BYTES, AirDropConstants.DEFAULT_MAX_TRANSFER_BYTES)
        return AeroLinkSettings(
            deviceName = name,
            visibility = vis,
            bleAdvertArm = arm,
            maxTransferBytes = maxBytes,
            saveSubFolder = "AeroLink",
        )
    }

    private fun defaultDeviceName(): String {
        val model = Build.MODEL.orEmpty().trim()
        return if (model.isNotEmpty()) model else "AeroLink Android"
    }

    companion object {
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_VISIBILITY = "visibility"
        private const val KEY_BLE_ARM = "ble_arm"
        private const val KEY_MAX_BYTES = "max_transfer_bytes"
    }
}
