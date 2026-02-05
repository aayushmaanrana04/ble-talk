package com.bletalk.ble

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.util.Log
import com.bletalk.hub.PeerRegistry
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class BleGattServer(
    private val context: Context,
    private val bluetoothManager: BluetoothManager,
    private val peerRegistry: PeerRegistry
) {

    companion object {
        private const val TAG = "BleGattServer"
    }

    private var gattServer: BluetoothGattServer? = null
    private val mutex = Mutex()
    private val subscribedDevices = mutableSetOf<BluetoothDevice>()
    private val pendingRiderIds = mutableMapOf<String, Int>()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning

    private val _joinEvents = MutableSharedFlow<PeerInfo>(extraBufferCapacity = 16)
    val joinEvents: SharedFlow<PeerInfo> = _joinEvents

    private var wifiSsid: String = ""
    private var wifiPassphrase: String = ""

    fun setWifiCredentials(ssid: String, passphrase: String) {
        wifiSsid = ssid
        wifiPassphrase = passphrase
    }

    fun start() {
        if (gattServer != null) return

        gattServer = bluetoothManager.openGattServer(context, gattCallback)?.apply {
            val service = BluetoothGattService(
                BleProtocol.SERVICE_UUID,
                BluetoothGattService.SERVICE_TYPE_PRIMARY
            )

            // GROUP_INFO: readable
            val groupInfoChar = BluetoothGattCharacteristic(
                BleProtocol.CHAR_GROUP_INFO,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ
            )
            service.addCharacteristic(groupInfoChar)

            // JOIN_REQUEST: writable
            val joinRequestChar = BluetoothGattCharacteristic(
                BleProtocol.CHAR_JOIN_REQUEST,
                BluetoothGattCharacteristic.PROPERTY_WRITE,
                BluetoothGattCharacteristic.PERMISSION_WRITE
            )
            service.addCharacteristic(joinRequestChar)

            // MEMBER_LIST: notify
            val memberListChar = BluetoothGattCharacteristic(
                BleProtocol.CHAR_MEMBER_LIST,
                BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ
            )
            val cccd = BluetoothGattDescriptor(
                BleProtocol.CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
            )
            memberListChar.addDescriptor(cccd)
            service.addCharacteristic(memberListChar)

            // KEEPALIVE: writable
            val keepAliveChar = BluetoothGattCharacteristic(
                BleProtocol.CHAR_KEEPALIVE,
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_WRITE
            )
            service.addCharacteristic(keepAliveChar)

            // WIFI_CREDENTIALS: readable
            val wifiCredChar = BluetoothGattCharacteristic(
                BleProtocol.CHAR_WIFI_CREDENTIALS,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ
            )
            service.addCharacteristic(wifiCredChar)

            // RIDER_ID: readable (spoke reads after join to get assigned ID)
            val riderIdChar = BluetoothGattCharacteristic(
                BleProtocol.CHAR_RIDER_ID,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ
            )
            service.addCharacteristic(riderIdChar)

            addService(service)
        }

        _isRunning.value = true
        Log.d(TAG, "GATT server started")
    }

    fun stop() {
        gattServer?.close()
        gattServer = null
        subscribedDevices.clear()
        _isRunning.value = false
        Log.d(TAG, "GATT server stopped")
    }

    fun notifyMemberListChanged() {
        val server = gattServer ?: return
        val service = server.getService(BleProtocol.SERVICE_UUID) ?: return
        val char = service.getCharacteristic(BleProtocol.CHAR_MEMBER_LIST) ?: return

        val members = peerRegistry.peers.value.values.map { it.info }
        val data = BleProtocol.encodeMemberList(members)

        for (device in subscribedDevices.toList()) {
            char.value = data
            server.notifyCharacteristicChanged(device, char, false)
        }
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            Log.d(TAG, "Connection state change: ${device.address} -> $newState")
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                subscribedDevices.remove(device)
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            Log.d(TAG, "MTU changed: ${device.address} -> $mtu")
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic
        ) {
            when (characteristic.uuid) {
                BleProtocol.CHAR_GROUP_INFO -> {
                    val members = peerRegistry.peers.value.values.map { it.info }
                    val data = BleProtocol.encodeMemberList(members)
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, data)
                }
                BleProtocol.CHAR_MEMBER_LIST -> {
                    val members = peerRegistry.peers.value.values.map { it.info }
                    val data = BleProtocol.encodeMemberList(members)
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, data)
                }
                BleProtocol.CHAR_WIFI_CREDENTIALS -> {
                    val data = if (wifiSsid.isNotEmpty()) {
                        BleProtocol.encodeWifiCredentials(wifiSsid, wifiPassphrase)
                    } else {
                        ByteArray(0)
                    }
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, data)
                }
                BleProtocol.CHAR_RIDER_ID -> {
                    val riderId = pendingRiderIds[device.address] ?: -1
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset,
                        byteArrayOf(riderId.toByte()))
                }
                else -> {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                }
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            when (characteristic.uuid) {
                BleProtocol.CHAR_JOIN_REQUEST -> {
                    val name = value?.let { BleProtocol.decodeJoinRequest(it) } ?: "Unknown"
                    val riderId = peerRegistry.addPeer(PeerInfo(
                        address = device.address,
                        name = name,
                        riderId = -1
                    ))
                    pendingRiderIds[device.address] = riderId
                    Log.d(TAG, "Rider joined: $name (ID $riderId)")
                    _joinEvents.tryEmit(PeerInfo(address = device.address, name = name, riderId = riderId))

                    if (responseNeeded) {
                        // Respond with assigned rider ID
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset,
                            byteArrayOf(riderId.toByte()))
                    }

                    notifyMemberListChanged()
                }
                BleProtocol.CHAR_KEEPALIVE -> {
                    value?.firstOrNull()?.toInt()?.let { riderId ->
                        peerRegistry.updateKeepAlive(riderId and 0xFF)
                    }
                    if (responseNeeded) {
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
                    }
                }
                else -> {
                    if (responseNeeded) {
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                    }
                }
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            if (descriptor.uuid == BleProtocol.CCCD_UUID) {
                if (value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)) {
                    subscribedDevices.add(device)
                } else {
                    subscribedDevices.remove(device)
                }
                if (responseNeeded) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
                }
            }
        }
    }
}
