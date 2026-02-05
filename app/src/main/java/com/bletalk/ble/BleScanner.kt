package com.bletalk.ble

import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow

class BleScanner(private val bluetoothManager: BluetoothManager) {

    companion object {
        private const val TAG = "BleScanner"
    }

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning

    fun scan(): Flow<PeerInfo> = callbackFlow {
        val adapter = bluetoothManager.adapter
        val scanner = adapter?.bluetoothLeScanner

        if (scanner == null) {
            Log.e(TAG, "BLE Scanner not available")
            close()
            return@callbackFlow
        }

        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(BleProtocol.SERVICE_UUID))
            .build()

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0)
            .build()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                result ?: return
                val scanRecord = result.scanRecord ?: return
                val mfgData = scanRecord.getManufacturerSpecificData(BleProtocol.MANUFACTURER_ID)
                    ?: return
                val address = result.device.address
                val peer = BleProtocol.decodePeerAdvertData(mfgData, address)
                    ?.copy(rssi = result.rssi) ?: return
                trySend(peer)
            }

            override fun onScanFailed(errorCode: Int) {
                Log.e(TAG, "Scan failed: $errorCode")
                _isScanning.value = false
            }
        }

        scanner.startScan(listOf(filter), settings, callback)
        _isScanning.value = true
        Log.d(TAG, "Scan started")

        awaitClose {
            scanner.stopScan(callback)
            _isScanning.value = false
            Log.d(TAG, "Scan stopped")
        }
    }
}
