package com.bletalk.ble

import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class BleAdvertiser(private val bluetoothManager: BluetoothManager) {

    companion object {
        private const val TAG = "BleAdvertiser"
    }

    private val _isAdvertising = MutableStateFlow(false)
    val isAdvertising: StateFlow<Boolean> = _isAdvertising

    private var advertiseCallback: AdvertiseCallback? = null

    fun startAdvertising(peerInfo: PeerInfo) {
        val adapter = bluetoothManager.adapter ?: run {
            Log.e(TAG, "Bluetooth adapter not available")
            return
        }

        val advertiser = adapter.bluetoothLeAdvertiser ?: run {
            Log.e(TAG, "BLE Advertiser not available")
            return
        }

        if (!adapter.isMultipleAdvertisementSupported) {
            Log.w(TAG, "Multiple advertisement not supported")
        }

        stopAdvertising()

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .build()

        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceUuid(ParcelUuid(BleProtocol.SERVICE_UUID))
            .addManufacturerData(
                BleProtocol.MANUFACTURER_ID,
                BleProtocol.encodePeerAdvertData(peerInfo)
            )
            .build()

        advertiseCallback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                Log.d(TAG, "Advertising started")
                _isAdvertising.value = true
            }

            override fun onStartFailure(errorCode: Int) {
                Log.e(TAG, "Advertising failed: $errorCode")
                _isAdvertising.value = false
            }
        }

        advertiser.startAdvertising(settings, data, advertiseCallback)
    }

    fun stopAdvertising() {
        val adapter = bluetoothManager.adapter ?: return
        val advertiser = adapter.bluetoothLeAdvertiser ?: return
        advertiseCallback?.let {
            advertiser.stopAdvertising(it)
            advertiseCallback = null
            _isAdvertising.value = false
            Log.d(TAG, "Advertising stopped")
        }
    }
}
