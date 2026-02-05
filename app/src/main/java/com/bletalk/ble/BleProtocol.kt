package com.bletalk.ble

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

object BleProtocol {
    // Service UUID for BLE-Talk (B100 = "BLE Talk" in hex-safe form)
    val SERVICE_UUID: UUID = UUID.fromString("0000B100-0000-1000-8000-00805F9B34FB")

    // GATT Characteristic UUIDs
    val CHAR_GROUP_INFO: UUID = UUID.fromString("0000B101-0000-1000-8000-00805F9B34FB")
    val CHAR_JOIN_REQUEST: UUID = UUID.fromString("0000B102-0000-1000-8000-00805F9B34FB")
    val CHAR_MEMBER_LIST: UUID = UUID.fromString("0000B103-0000-1000-8000-00805F9B34FB")
    val CHAR_KEEPALIVE: UUID = UUID.fromString("0000B104-0000-1000-8000-00805F9B34FB")
    val CHAR_WIFI_CREDENTIALS: UUID = UUID.fromString("0000B105-0000-1000-8000-00805F9B34FB")
    val CHAR_RIDER_ID: UUID = UUID.fromString("0000B106-0000-1000-8000-00805F9B34FB")

    // Client Characteristic Configuration Descriptor
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

    // Manufacturer ID for BLE-Talk (using 0xFFFF for POC — not registered)
    const val MANUFACTURER_ID = 0xFFFF

    const val MAX_GROUP_SIZE = 4

    /**
     * Encode PeerInfo into manufacturer data for advertising.
     * Format: [riderId: 1 byte] [groupId: 2 bytes] [nameLen: 1 byte] [name: up to 6 bytes]
     * Total: up to 10 bytes
     */
    fun encodePeerAdvertData(peer: PeerInfo): ByteArray {
        val nameBytes = peer.name.toByteArray(Charsets.UTF_8).take(6).toByteArray()
        val buf = ByteBuffer.allocate(4 + nameBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(peer.riderId.toByte())
        buf.putShort(peer.groupId.toShort())
        buf.put(nameBytes.size.toByte())
        buf.put(nameBytes)
        return buf.array()
    }

    /**
     * Decode manufacturer data back into PeerInfo.
     */
    fun decodePeerAdvertData(data: ByteArray, address: String): PeerInfo? {
        if (data.size < 4) return null
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val riderId = buf.get().toInt() and 0xFF
        val groupId = buf.getShort().toInt() and 0xFFFF
        val nameLen = buf.get().toInt() and 0xFF
        if (buf.remaining() < nameLen) return null
        val nameBytes = ByteArray(nameLen)
        buf.get(nameBytes)
        val name = String(nameBytes, Charsets.UTF_8)
        return PeerInfo(
            address = address,
            name = name,
            riderId = riderId,
            groupId = groupId
        )
    }

    /**
     * Encode a join request (spoke → hub).
     * Format: [nameLen: 1 byte] [name: up to 20 bytes]
     */
    fun encodeJoinRequest(name: String): ByteArray {
        val nameBytes = name.toByteArray(Charsets.UTF_8).take(20).toByteArray()
        return byteArrayOf(nameBytes.size.toByte()) + nameBytes
    }

    /**
     * Decode a join request.
     */
    fun decodeJoinRequest(data: ByteArray): String? {
        if (data.isEmpty()) return null
        val nameLen = data[0].toInt() and 0xFF
        if (data.size < 1 + nameLen) return null
        return String(data, 1, nameLen, Charsets.UTF_8)
    }

    /**
     * Encode member list for notification.
     * Format: [count: 1 byte] [riderId: 1, nameLen: 1, name: N]...
     */
    fun encodeMemberList(members: List<PeerInfo>): ByteArray {
        val buf = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(members.size.toByte())
        for (member in members) {
            val nameBytes = member.name.toByteArray(Charsets.UTF_8).take(20).toByteArray()
            buf.put(member.riderId.toByte())
            buf.put(nameBytes.size.toByte())
            buf.put(nameBytes)
        }
        val result = ByteArray(buf.position())
        buf.flip()
        buf.get(result)
        return result
    }

    /**
     * Decode member list from notification.
     */
    fun decodeMemberList(data: ByteArray): List<PeerInfo> {
        if (data.isEmpty()) return emptyList()
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val count = buf.get().toInt() and 0xFF
        val members = mutableListOf<PeerInfo>()
        repeat(count) {
            if (buf.remaining() < 2) return members
            val riderId = buf.get().toInt() and 0xFF
            val nameLen = buf.get().toInt() and 0xFF
            if (buf.remaining() < nameLen) return members
            val nameBytes = ByteArray(nameLen)
            buf.get(nameBytes)
            members.add(PeerInfo(
                address = "",
                name = String(nameBytes, Charsets.UTF_8),
                riderId = riderId
            ))
        }
        return members
    }

    /**
     * Encode Wi-Fi Direct credentials.
     * Format: [ssidLen: 1] [ssid: N] [passphraseLen: 1] [passphrase: M]
     */
    fun encodeWifiCredentials(ssid: String, passphrase: String): ByteArray {
        val ssidBytes = ssid.toByteArray(Charsets.UTF_8)
        val passBytes = passphrase.toByteArray(Charsets.UTF_8)
        return byteArrayOf(ssidBytes.size.toByte()) + ssidBytes +
                byteArrayOf(passBytes.size.toByte()) + passBytes
    }

    /**
     * Decode Wi-Fi Direct credentials.
     */
    fun decodeWifiCredentials(data: ByteArray): Pair<String, String>? {
        if (data.size < 2) return null
        val buf = ByteBuffer.wrap(data)
        val ssidLen = buf.get().toInt() and 0xFF
        if (buf.remaining() < ssidLen + 1) return null
        val ssidBytes = ByteArray(ssidLen)
        buf.get(ssidBytes)
        val passLen = buf.get().toInt() and 0xFF
        if (buf.remaining() < passLen) return null
        val passBytes = ByteArray(passLen)
        buf.get(passBytes)
        return String(ssidBytes, Charsets.UTF_8) to String(passBytes, Charsets.UTF_8)
    }
}

data class PeerInfo(
    val address: String = "",
    val name: String = "",
    val riderId: Int = -1,
    val groupId: Int = 0,
    val rssi: Int = 0
)
