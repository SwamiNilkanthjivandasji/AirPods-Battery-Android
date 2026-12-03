package com.nilkanth.airpods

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
import android.provider.Settings
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

/**
 * Foreground service that scans for AirPods BLE broadcasts, updates [PodsBus],
 * maintains a rich battery notification, and triggers the iPhone-style popup on case open.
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
    private var lastNotifKey = ""
    private var wasCaseOpen = false
    private var lastPopupMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        PodsBus.running = true
        createChannel()
        try {
            val n = buildScanningNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (e: Exception) {
            PodsBus.statusText = "Unable to start monitor: ${e.javaClass.simpleName}"
            stopSelf()
            return
        }
        PodsBus.statusText = "Listening for AirPods…"
        PodsBus.notifyChanged()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SHOW_POPUP -> {
                PodsBus.last?.let { PopupOverlay.show(this, it) }
                return START_NOT_STICKY
            }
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
            fail("Bluetooth permission required")
            return
        }

        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) {
            fail("Turn on Bluetooth to connect")
            return
        }

        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        if (!LocationManagerCompat.isLocationEnabled(lm)) {
            fail("Turn on Location (GPS) for Bluetooth LE scanning")
            return
        }

        val sc = adapter.bluetoothLeScanner
        if (sc == null) {
            fail("Bluetooth LE scanner unavailable")
            return
        }
        scanner = sc

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setLegacy(false)
            .build()

        try {
            sc.startScan(null, settings, scanCallback)
            scanning = true
            PodsBus.statusText = "Open your AirPods case"
            PodsBus.notifyChanged()
        } catch (e: Exception) {
            fail("Scan failed: ${e.javaClass.simpleName}")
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
            fail("Scan error ($errorCode)")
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

                val parsed = PodsParser.parse(data, result.rssi, now)
                if (parsed != null && result.rssi >= MIN_RSSI) {
                    val prev = PodsBus.last
                    // Preserve last known case/pod levels for the same model when a single frame omits them (0xF)
                    val reading = if (prev != null && prev.modelCode == parsed.modelCode &&
                        now - prev.timeMs < CACHE_TTL_MS
                    ) {
                        parsed.copy(
                            left = if (parsed.left >= 0) parsed.left else prev.left,
                            right = if (parsed.right >= 0) parsed.right else prev.right,
                            casePct = if (parsed.casePct >= 0) parsed.casePct else prev.casePct,
                            caseCharging = if (parsed.casePct >= 0) parsed.caseCharging else false
                        )
                    } else {
                        parsed
                    }

                    val appeared = now - lastPacketMs > APPEAR_GAP_MS
                    val caseJustOpened = !wasCaseOpen && reading.isCaseOpen && (now - lastPopupMs > APPEAR_GAP_MS)
                    wasCaseOpen = reading.isCaseOpen
                    lastPacketMs = now

                    PodsBus.last = reading
                    PodsBus.statusText = if (reading.isCaseOpen) "Case Open" else "Connected"
                    publishDiag(now, force = true)
                    updateNotification(reading, now)
                    if (PodsPrefs.isPopupEnabled(this) &&
                        (appeared || caseJustOpened) &&
                        reading.rssi >= POPUP_RSSI
                    ) {
                        lastPopupMs = now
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
        val key = "${r.modelName}|${r.left}|${r.leftCharging}|${r.right}|${r.rightCharging}|${r.casePct}|${r.caseCharging}"
        if (key == lastNotifKey || now - lastNotifMs < 2000) return
        lastNotifKey = key
        lastNotifMs = now
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildReadingNotification(r))
    }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            "AirPods Battery",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Live AirPods battery levels"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildScanningNotification(): Notification {
        return baseNotificationBuilder()
            .setContentTitle("AirPods")
            .setContentText("Listening for AirPods nearby…")
            .build()
    }

    private fun buildReadingNotification(r: PodsReading): Notification {
        val summary = "L ${PodsFormat.pct(r.left, r.leftCharging)}  •  " +
            "R ${PodsFormat.pct(r.right, r.rightCharging)}  •  " +
            "Case ${PodsFormat.pct(r.casePct, r.caseCharging)}"

        val customView = RemoteViews(packageName, R.layout.notif_airpods).apply {
            setTextViewText(R.id.notifTitle, r.modelName)
            setTextViewText(R.id.notifLeft, PodsFormat.pct(r.left, r.leftCharging))
            setTextViewText(R.id.notifRight, PodsFormat.pct(r.right, r.rightCharging))
            setTextViewText(R.id.notifCase, PodsFormat.pct(r.casePct, r.caseCharging))
        }

        val builder = baseNotificationBuilder()
            .setContentTitle(r.modelName)
            .setContentText(summary)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(customView)

        if (Settings.canDrawOverlays(this)) {
            val popupIntent = PendingIntent.getService(
                this, 2,
                Intent(this, PodsScanService::class.java).setAction(ACTION_SHOW_POPUP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(0, "Show Card", popupIntent)
        }

        return builder.build()
    }

    private fun baseNotificationBuilder(): NotificationCompat.Builder {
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
            .setSmallIcon(R.drawable.ic_airpods_notif)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
    }

    override fun onDestroy() {
        stopScan()
        PopupOverlay.dismiss(this)
        PodsBus.running = false
        if (PodsBus.statusText.isEmpty() || PodsBus.statusText == "Listening for AirPods…" ||
            PodsBus.statusText == "Open your AirPods case" || PodsBus.statusText == "Connected" ||
            PodsBus.statusText == "Case Open"
        ) {
            PodsBus.statusText = "Monitor paused"
        }
        PodsBus.notifyChanged()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.nilkanth.airpods.STOP"
        const val ACTION_SHOW_POPUP = "com.nilkanth.airpods.SHOW_POPUP"
        private const val CHANNEL_ID = "pods_battery"
        private const val NOTIF_ID = 1001

        private const val MIN_RSSI = -95
        private const val POPUP_RSSI = -75
        private const val APPEAR_GAP_MS = 10_000L
        private const val CACHE_TTL_MS = 120_000L
    }
}
