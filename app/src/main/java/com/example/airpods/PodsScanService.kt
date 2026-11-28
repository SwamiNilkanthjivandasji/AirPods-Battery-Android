package com.example.airpods

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

/**
 * Foreground service that keeps scanning for AirPods broadcasts, publishes the result to [PodsBus],
 * keeps a battery notification up to date and shows the "case opened" popup.
 */
class PodsScanService : Service() {

    private var scanner: BluetoothLeScanner? = null
    private var scanning = false

    private var total = 0
    private var apple = 0
    private var pods = 0
    private var lastHex = ""

    private var lastPacketMs = 0L
    private var lastDiagMs = 0L
    private var lastNotifMs = 0L
    private var lastNotifText = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        PodsBus.running = true
        createChannel()
        try {
            val n = buildNotification("AirPods શોધી રહ્યા છીએ... કેસ ખોલો")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (e: Exception) {
            PodsBus.statusText = "સર્વિસ શરૂ ન થઈ: ${e.javaClass.simpleName}"
            stopSelf()
            return
        }
        PodsBus.statusText = "AirPods શોધી રહ્યા છીએ... કેસ ખોલો"
        PodsBus.notifyChanged()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startScan()
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startScan() {
        if (scanning) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN)
            != PackageManager.PERMISSION_GRANTED
        ) {
            fail("Bluetooth (Nearby devices) પરમિશન જરૂરી છે")
            return
        }

        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) {
            fail("કૃપા કરીને Bluetooth ચાલુ કરો")
            return
        }

        // We do not declare neverForLocation, so Android needs Location to be switched on for scan results.
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (!LocationManagerCompat.isLocationEnabled(lm)) {
            fail("ફોનનું Location (GPS) ચાલુ કરો, નહિતર BLE પરિણામ નથી આવતા")
            return
        }

        val sc = adapter.bluetoothLeScanner
        if (sc == null) {
            fail("BLE Scanner ઉપલબ્ધ નથી")
            return
        }
        scanner = sc

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            // Also report extended (BLE 5) advertisements; the default only reports legacy ones.
            .setLegacy(false)
            .build()

        try {
            sc.startScan(null, settings, scanCallback)
            scanning = true
        } catch (e: Exception) {
            fail("સ્કેન શરૂ ન થયું: ${e.javaClass.simpleName}")
        }
    }

    private fun fail(msg: String) {
        PodsBus.statusText = msg
        PodsBus.notifyChanged()
        stopSelf()
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (scanning) {
            try {
                scanner?.stopScan(scanCallback)
            } catch (_: Exception) {
            }
            scanning = false
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handle(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            for (r in results) handle(r)
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            fail("સ્કેન નિષ્ફળ (error $errorCode)")
        }
    }

    private fun handle(result: ScanResult) {
        val now = SystemClock.elapsedRealtime()
        total++

        val data = result.scanRecord?.getManufacturerSpecificData(PodsParser.APPLE_ID)
        if (data != null) {
            apple++
            if (data.isNotEmpty() && data[0] == 0x07.toByte()) {
                pods++
                lastHex = data.take(11).joinToString(" ") { "%02X".format(it) }

                val reading = PodsParser.parse(data, result.rssi, now)
                if (reading != null && result.rssi >= MIN_RSSI) {
                    val appeared = now - lastPacketMs > APPEAR_GAP_MS
                    lastPacketMs = now
                    PodsBus.last = reading
                    PodsBus.statusText = ""
                    publishDiag(now, force = true)
                    updateNotification(reading, now)
                    if (appeared && reading.rssi >= POPUP_RSSI) {
                        PopupOverlay.show(this, reading)
                    }
                    return
                }
            }
        }
        publishDiag(now, force = false)
    }

    private fun publishDiag(now: Long, force: Boolean) {
        if (!force && now - lastDiagMs < 500) return
        lastDiagMs = now
        PodsBus.diag = PodsDiag(total, apple, pods, lastHex)
        PodsBus.notifyChanged()
    }

    private fun updateNotification(r: PodsReading, now: Long) {
        val text = "L ${PodsFormat.pct(r.left, r.leftCharging)}  •  " +
            "R ${PodsFormat.pct(r.right, r.rightCharging)}  •  " +
            "Case ${PodsFormat.pct(r.casePct, r.caseCharging)}"
        if (text == lastNotifText || now - lastNotifMs < 2000) return
        lastNotifText = text
        lastNotifMs = now
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, "AirPods બેટરી", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, PodsScanService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("AirPods")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "બંધ કરો", stop)
            .build()
    }

    override fun onDestroy() {
        stopScan()
        PopupOverlay.dismiss(this)
        PodsBus.running = false
        if (PodsBus.statusText.isEmpty()) PodsBus.statusText = "સર્વિસ બંધ છે"
        PodsBus.notifyChanged()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.example.airpods.STOP"
        private const val CHANNEL_ID = "pods_battery"
        private const val NOTIF_ID = 1001

        // Same threshold the project already used (-95) so far-away pods still show up.
        private const val MIN_RSSI = -95
        // Popup only when the pods are reasonably close and nothing was heard for 10 s (case just opened).
        private const val POPUP_RSSI = -75
        private const val APPEAR_GAP_MS = 10_000L
    }
}
