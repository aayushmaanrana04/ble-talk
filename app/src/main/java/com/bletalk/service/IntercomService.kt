package com.bletalk.service

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.util.Log

class IntercomService : Service() {

    companion object {
        private const val TAG = "IntercomService"
    }

    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        ServiceNotification.createChannel(this)
        Log.d(TAG, "Service created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = ServiceNotification.build(this)
        startForeground(
            ServiceNotification.NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        )

        // Acquire Wi-Fi lock to prevent Wi-Fi from sleeping
        val wifiManager = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        wifiLock = wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "BLETalk:WiFiLock")
        wifiLock?.acquire()

        Log.d(TAG, "Service started in foreground")
        return START_STICKY
    }

    override fun onDestroy() {
        wifiLock?.release()
        wifiLock = null
        Log.d(TAG, "Service destroyed")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    fun updateNotification(statusText: String) {
        val notification = ServiceNotification.build(this, statusText)
        val manager = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
        manager.notify(ServiceNotification.NOTIFICATION_ID, notification)
    }
}
