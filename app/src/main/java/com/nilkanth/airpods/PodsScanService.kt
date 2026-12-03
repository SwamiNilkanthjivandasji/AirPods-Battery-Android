package com.nilkanth.airpods

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

/**
 * Foreground service that scans for AirPods BLE broadcasts, maintains an AAP L2CAP
 * connection for ANC & 1%-resolution battery + In-Ear detection, updates the rich
 * notification, and shows the iPhone-style popup on case open.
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
    private var lastAapAttemptMs = 0L

    private var wasInEar: Boolean? = null
    private var pausedByEarDetection = false
    private var charge85AlertSent = false
    private var startedFromBtConnect = false
    private var serviceStartedMs = 0L

    private val watchdogHandler = Handler(Looper.getMainLooper())
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (PodsBus.last != null && !PodsBus.aap.connected &&
                now - lastPacketMs > DISCONNECT_TIMEOUT_MS
            ) {
                clearDisconnectedStateAndStop()
                return
            }
            // If woken up by a non-AirPods Bluetooth audio device and no AirPods appeared, stop cleanly
            if (startedFromBtConnect && PodsBus.last == null && !PodsBus.aap.connected &&
                now - serviceStartedMs > BT_WAKE_IDLE_TIMEOUT_MS
            ) {
                clearDisconnectedStateAndStop()
                return
            }
            watchdogHandler.postDelayed(this, WATCHDOG_INTERVAL_MS)
        }
    }

    private val btDisconnectReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val disconnected = when (intent.action) {
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> true
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                android.bluetooth.BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED ->
                    intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_DISCONNECTED
                else -> false
            }
            if (disconnected) {
                AapClient.disconnect()
                clearDisconnectedStateAndStop()
            }
        }
    }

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

        serviceStartedMs = SystemClock.elapsedRealtime()
        AapClient.setListener { aapState ->
            val wasConnected = PodsBus.aap.connected
            PodsBus.aap = aapState
            if (wasConnected && !aapState.connected &&
                SystemClock.elapsedRealtime() - lastPacketMs > DISCONNECT_TIMEOUT_MS
            ) {
                clearDisconnectedStateAndStop()
                return@setListener
            }
            mergeAapIntoLast(aapState)
            handleEarMediaControl(aapState.leftPlacement, aapState.rightPlacement)
            PodsBus.last?.let {
                checkChargeLimitAlert(it)
                updateNotification(it, SystemClock.elapsedRealtime())
            }
            PodsBus.notifyChanged()
        }
        AapClient.ensureConnected(this)

        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(android.bluetooth.BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(btDisconnectReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(btDisconnectReceiver, filter)
        }
        watchdogHandler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS)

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
            ACTION_RECONNECT_AAP -> {
                startedFromBtConnect = true
                AapClient.ensureConnected(this, forceReconnect = true)
            }
        }
        startScan()
        return START_STICKY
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

        // Only Android 11 and below require Location to be ON for BLE scanning.
        // On Android 12+, Bluetooth-only scanning works without Location.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            if (!LocationManagerCompat.isLocationEnabled(lm)) {
                PodsBus.statusText = "Connected via Bluetooth (GPS off)"
                PodsBus.notifyChanged()
                return
            }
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
                    val aap = PodsBus.aap
                    val cached = if (prev != null && prev.modelCode == parsed.modelCode &&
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

                    val reading = applyAapOverrides(cached, aap)

                    val appeared = now - lastPacketMs > APPEAR_GAP_MS
                    val caseJustOpened = !wasCaseOpen && reading.isCaseOpen && (now - lastPopupMs > APPEAR_GAP_MS)
                    wasCaseOpen = reading.isCaseOpen
                    lastPacketMs = now

                    // Try connecting AAP L2CAP if not connected yet
                    if (!aap.connected && now - lastAapAttemptMs > AAP_RETRY_GAP_MS) {
                        lastAapAttemptMs = now
                        AapClient.ensureConnected(this)
                    }

                    PodsBus.last = reading
                    PodsBus.statusText = if (reading.isCaseOpen) "Case Open" else "Connected"
                    publishDiag(now, force = true)
                    checkChargeLimitAlert(reading)
                    updateNotification(reading, now)
                    handleEarMediaControl(reading.leftPlacement, reading.rightPlacement)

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

    private fun mergeAapIntoLast(aap: AapState) {
        val current = PodsBus.last ?: if (aap.connected &&
            (aap.leftBattery != null || aap.rightBattery != null || aap.caseBattery != null)
        ) {
            PodsReading(
                modelCode = 0x2720,
                modelName = aap.deviceName ?: "AirPods",
                left = aap.leftBattery ?: -1,
                right = aap.rightBattery ?: -1,
                casePct = aap.caseBattery ?: -1,
                leftCharging = aap.leftCharging ?: false,
                rightCharging = aap.rightCharging ?: false,
                caseCharging = aap.caseCharging ?: false,
                leftPlacement = aap.leftPlacement ?: PodPlacement.DISCONNECTED,
                rightPlacement = aap.rightPlacement ?: PodPlacement.DISCONNECTED,
                isCaseOpen = false,
                rssi = -55,
                timeMs = SystemClock.elapsedRealtime()
            )
        } else {
            return
        }
        PodsBus.last = applyAapOverrides(current, aap)
        if (aap.connected) {
            PodsBus.statusText = if (PodsBus.last?.isCaseOpen == true) "Case Open" else "Connected"
        }
    }

    private fun applyAapOverrides(r: PodsReading, aap: AapState): PodsReading {
        if (!aap.connected) return r
        return r.copy(
            left = aap.leftBattery ?: r.left,
            right = aap.rightBattery ?: r.right,
            casePct = aap.caseBattery ?: r.casePct,
            leftCharging = aap.leftCharging ?: r.leftCharging,
            rightCharging = aap.rightCharging ?: r.rightCharging,
            caseCharging = aap.caseCharging ?: r.caseCharging,
            leftPlacement = aap.leftPlacement ?: r.leftPlacement,
            rightPlacement = aap.rightPlacement ?: r.rightPlacement
        )
    }

    private fun handleEarMediaControl(left: PodPlacement?, right: PodPlacement?) {
        if (!PodsPrefs.isAutoPlayPause(this)) return
        if (left == null || right == null) return
        val anyInEar = left == PodPlacement.IN_EAR || right == PodPlacement.IN_EAR
        val prev = wasInEar
        wasInEar = anyInEar
        if (prev == null || prev == anyInEar) return

        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (!anyInEar && am.isMusicActive) {
            sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PAUSE)
            pausedByEarDetection = true
        } else if (anyInEar && pausedByEarDetection && !am.isMusicActive) {
            sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY)
            pausedByEarDetection = false
        }
    }

    private fun sendMediaKey(am: AudioManager, keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    private fun checkChargeLimitAlert(r: PodsReading) {
        if (!PodsPrefs.isChargeLimit85(this)) return
        val anyCharging = r.leftCharging || r.rightCharging
        val reached85 = (r.leftCharging && r.left >= 85) || (r.rightCharging && r.right >= 85)

        if (!anyCharging) {
            charge85AlertSent = false
            return
        }
        if (reached85 && !charge85AlertSent) {
            charge85AlertSent = true
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val alertCh = NotificationChannel(
                CHARGE_ALERT_CHANNEL_ID,
                "Battery Charge Limit",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(alertCh)
            val open = PendingIntent.getActivity(
                this, 3, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notif = NotificationCompat.Builder(this, CHARGE_ALERT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_airpods_notif)
                .setContentTitle("${r.modelName} reached 85%")
                .setContentText("Take earbuds out of the case to preserve battery health.")
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            nm.notify(CHARGE_ALERT_NOTIF_ID, notif)
        }
    }

    private fun publishDiag(now: Long, force: Boolean) {
        if (!force && now - lastDiagMs < 500) return
        lastDiagMs = now
        PodsBus.diag = PodsDiag(total, apple, pods, lastHex)
        PodsBus.notifyChanged()
    }

    private fun clearDisconnectedStateAndStop() {
        PodsBus.last = null
        PodsBus.statusText = "Disconnected"
        lastNotifKey = ""
        lastNotifMs = 0L
        wasCaseOpen = false
        wasInEar = null
        pausedByEarDetection = false
        charge85AlertSent = false
        PopupOverlay.dismiss(this)
        PodsBus.notifyChanged()
        stopSelf()
    }

    private fun updateNotification(r: PodsReading, now: Long) {
        val ancLabel = PodsBus.aap.ancMode?.label ?: ""
        val key = "${r.modelName}|${r.left}|${r.leftCharging}|${r.right}|${r.rightCharging}|${r.casePct}|${r.caseCharging}|$ancLabel"
        if (key == lastNotifKey || now - lastNotifMs < 1500) return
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

        val ancLabel = PodsBus.aap.ancMode?.let { " • ${it.label}" } ?: ""
        val customView = RemoteViews(packageName, R.layout.notif_airpods).apply {
            setTextViewText(R.id.notifTitle, "${r.modelName}$ancLabel")
            setTextViewText(R.id.notifLeft, PodsFormat.pct(r.left, r.leftCharging))
            setTextViewText(R.id.notifRight, PodsFormat.pct(r.right, r.rightCharging))
            setTextViewText(R.id.notifCase, PodsFormat.pct(r.casePct, r.caseCharging))
        }

        val builder = baseNotificationBuilder()
            .setContentTitle("${r.modelName}$ancLabel")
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
        watchdogHandler.removeCallbacksAndMessages(null)
        try {
            unregisterReceiver(btDisconnectReceiver)
        } catch (_: Exception) {
        }
        stopScan()
        AapClient.setListener(null)
        AapClient.disconnect()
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
        const val ACTION_RECONNECT_AAP = "com.nilkanth.airpods.RECONNECT_AAP"
        private const val CHANNEL_ID = "pods_battery"
        private const val NOTIF_ID = 1001
        private const val CHARGE_ALERT_CHANNEL_ID = "pods_charge_limit"
        private const val CHARGE_ALERT_NOTIF_ID = 1002

        private const val MIN_RSSI = -95
        private const val POPUP_RSSI = -75
        private const val APPEAR_GAP_MS = 10_000L
        private const val CACHE_TTL_MS = 120_000L
        private const val AAP_RETRY_GAP_MS = 15_000L
        private const val DISCONNECT_TIMEOUT_MS = 15_000L
        private const val WATCHDOG_INTERVAL_MS = 5_000L
        private const val BT_WAKE_IDLE_TIMEOUT_MS = 25_000L
    }
}
