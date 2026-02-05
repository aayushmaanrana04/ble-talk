package com.bletalk.ble

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

class BleGattClient(private val context: Context) {

    companion object {
        private const val TAG = "BleGattClient"
        private const val CONNECT_TIMEOUT_MS = 10_000L
    }

    private var gatt: BluetoothGatt? = null
    private val mutex = Mutex()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected

    private val _assignedRiderId = MutableStateFlow(-1)
    val assignedRiderId: StateFlow<Int> = _assignedRiderId

    private val _memberList = MutableSharedFlow<List<PeerInfo>>(extraBufferCapacity = 16)
    val memberList: SharedFlow<List<PeerInfo>> = _memberList

    private val _wifiCredentials = MutableStateFlow<Pair<String, String>?>(null)
    val wifiCredentials: StateFlow<Pair<String, String>?> = _wifiCredentials

    private val _disconnected = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val disconnected: SharedFlow<Unit> = _disconnected

    private var connectDeferred: CompletableDeferred<Boolean>? = null
    private var servicesDeferred: CompletableDeferred<Boolean>? = null
    private var readDeferred: CompletableDeferred<ByteArray?>? = null
    private var writeDeferred: CompletableDeferred<ByteArray?>? = null
    private var descriptorWriteDeferred: CompletableDeferred<Boolean>? = null

    suspend fun connect(device: BluetoothDevice): Boolean = mutex.withLock {
        return withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            connectDeferred = CompletableDeferred()
            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            val connected = connectDeferred?.await() ?: false
            if (!connected) return@withTimeoutOrNull false

            // Discover services
            servicesDeferred = CompletableDeferred()
            gatt?.discoverServices()
            val servicesOk = servicesDeferred?.await() ?: false
            if (!servicesOk) return@withTimeoutOrNull false

            // Request MTU
            gatt?.requestMtu(185)

            true
        } ?: false
    }

    suspend fun readGroupInfo(): List<PeerInfo> {
        val data = readCharacteristic(BleProtocol.CHAR_GROUP_INFO) ?: return emptyList()
        return BleProtocol.decodeMemberList(data)
    }

    suspend fun sendJoinRequest(name: String): Int {
        val requestData = BleProtocol.encodeJoinRequest(name)
        // Write the join request (server processes it and stores the rider ID)
        writeCharacteristic(BleProtocol.CHAR_JOIN_REQUEST, requestData)
            ?: return -1
        // Read the assigned rider ID from the dedicated characteristic
        val riderIdData = readCharacteristic(BleProtocol.CHAR_RIDER_ID)
        val riderId = riderIdData?.firstOrNull()?.toInt()?.and(0xFF) ?: -1
        _assignedRiderId.value = riderId
        return riderId
    }

    suspend fun readWifiCredentials(): Pair<String, String>? {
        val data = readCharacteristic(BleProtocol.CHAR_WIFI_CREDENTIALS) ?: return null
        if (data.isEmpty()) return null
        val creds = BleProtocol.decodeWifiCredentials(data)
        _wifiCredentials.value = creds
        return creds
    }

    suspend fun subscribeToMemberList() {
        mutex.withLock {
            val service = gatt?.getService(BleProtocol.SERVICE_UUID) ?: return@withLock
            val char = service.getCharacteristic(BleProtocol.CHAR_MEMBER_LIST) ?: return@withLock
            gatt?.setCharacteristicNotification(char, true)

            val cccd = char.getDescriptor(BleProtocol.CCCD_UUID) ?: return@withLock
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            descriptorWriteDeferred = CompletableDeferred()
            gatt?.writeDescriptor(cccd)
            withTimeoutOrNull(5000) { descriptorWriteDeferred?.await() }
        }
    }

    suspend fun sendKeepAlive(riderId: Int) {
        mutex.withLock {
            val service = gatt?.getService(BleProtocol.SERVICE_UUID) ?: return@withLock
            val char = service.getCharacteristic(BleProtocol.CHAR_KEEPALIVE) ?: return@withLock
            char.value = byteArrayOf(riderId.toByte())
            char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            gatt?.writeCharacteristic(char)
        }
        // NO_RESPONSE doesn't trigger onCharacteristicWrite, so yield briefly for BLE stack
        kotlinx.coroutines.delay(50)
    }

    fun disconnect() {
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        _isConnected.value = false
    }

    private suspend fun readCharacteristic(uuid: java.util.UUID): ByteArray? = mutex.withLock {
        val service = gatt?.getService(BleProtocol.SERVICE_UUID) ?: return null
        val char = service.getCharacteristic(uuid) ?: return null
        readDeferred = CompletableDeferred()
        gatt?.readCharacteristic(char)
        return withTimeoutOrNull(5000) { readDeferred?.await() }
    }

    private suspend fun writeCharacteristic(uuid: java.util.UUID, data: ByteArray): ByteArray? = mutex.withLock {
        val service = gatt?.getService(BleProtocol.SERVICE_UUID) ?: return null
        val char = service.getCharacteristic(uuid) ?: return null
        char.value = data
        writeDeferred = CompletableDeferred()
        gatt?.writeCharacteristic(char)
        return withTimeoutOrNull(5000) { writeDeferred?.await() }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            Log.d(TAG, "Connection state: $newState (status: $status)")
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    _isConnected.value = true
                    connectDeferred?.complete(true)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    _isConnected.value = false
                    connectDeferred?.complete(false)
                    _disconnected.tryEmit(Unit)
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            Log.d(TAG, "Services discovered: $status")
            servicesDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                readDeferred?.complete(characteristic.value)
            } else {
                readDeferred?.complete(null)
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                writeDeferred?.complete(characteristic.value)
            } else {
                writeDeferred?.complete(null)
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            when (characteristic.uuid) {
                BleProtocol.CHAR_MEMBER_LIST -> {
                    val members = BleProtocol.decodeMemberList(characteristic.value ?: return)
                    _memberList.tryEmit(members)
                }
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            Log.d(TAG, "Descriptor write: ${descriptor.uuid} status=$status")
            descriptorWriteDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            Log.d(TAG, "MTU changed: $mtu (status: $status)")
        }
    }
}
