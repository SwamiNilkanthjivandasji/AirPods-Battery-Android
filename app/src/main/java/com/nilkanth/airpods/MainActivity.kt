package com.nilkanth.airpods

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial

class MainActivity : AppCompatActivity() {

    private lateinit var tvModelTitle: TextView
    private lateinit var tvStatus: TextView
    private lateinit var viewStatusDot: View

    private lateinit var ringLeft: BatteryRingView
    private lateinit var ringRight: BatteryRingView
    private lateinit var ringCase: BatteryRingView
    private lateinit var tvLeft: TextView
    private lateinit var tvRight: TextView
    private lateinit var tvCase: TextView
    private lateinit var boltLeft: ImageView
    private lateinit var boltRight: ImageView
    private lateinit var boltCase: ImageView
    private lateinit var tvLeftPlace: TextView
    private lateinit var tvRightPlace: TextView

    private lateinit var tvAapStatus: TextView
    private lateinit var btnAncOff: MaterialButton
    private lateinit var btnAncTransparency: MaterialButton
    private lateinit var btnAncAdaptive: MaterialButton
    private lateinit var btnAncOn: MaterialButton
    private lateinit var btnReconnectAap: MaterialButton

    private lateinit var switchService: SwitchMaterial
    private lateinit var switchPopup: SwitchMaterial
    private lateinit var switchEarDetect: SwitchMaterial
    private lateinit var switchConvAware: SwitchMaterial
    private lateinit var switchChargeLimit85: SwitchMaterial
    private lateinit var tvOverlaySub: TextView
    private lateinit var btnGrantOverlay: MaterialButton
    private lateinit var btnPreviewPopup: MaterialButton
    private lateinit var tvSignalInfo: TextView

    private var updatingSwitches = false

    private val busListener: () -> Unit = {
        runOnUiThread { renderState() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvModelTitle = findViewById(R.id.tvModelTitle)
        tvStatus = findViewById(R.id.tvStatus)
        viewStatusDot = findViewById(R.id.viewStatusDot)

        ringLeft = findViewById(R.id.ringLeft)
        ringRight = findViewById(R.id.ringRight)
        ringCase = findViewById(R.id.ringCase)
        tvLeft = findViewById(R.id.tvLeft)
        tvRight = findViewById(R.id.tvRight)
        tvCase = findViewById(R.id.tvCase)
        boltLeft = findViewById(R.id.boltLeft)
        boltRight = findViewById(R.id.boltRight)
        boltCase = findViewById(R.id.boltCase)
        tvLeftPlace = findViewById(R.id.tvLeftPlace)
        tvRightPlace = findViewById(R.id.tvRightPlace)

        tvAapStatus = findViewById(R.id.tvAapStatus)
        btnAncOff = findViewById(R.id.btnAncOff)
        btnAncTransparency = findViewById(R.id.btnAncTransparency)
        btnAncAdaptive = findViewById(R.id.btnAncAdaptive)
        btnAncOn = findViewById(R.id.btnAncOn)
        btnReconnectAap = findViewById(R.id.btnReconnectAap)

        switchService = findViewById(R.id.switchService)
        switchPopup = findViewById(R.id.switchPopup)
        switchEarDetect = findViewById(R.id.switchEarDetect)
        switchConvAware = findViewById(R.id.switchConvAware)
        switchChargeLimit85 = findViewById(R.id.switchChargeLimit85)
        tvOverlaySub = findViewById(R.id.tvOverlaySub)
        btnGrantOverlay = findViewById(R.id.btnGrantOverlay)
        btnPreviewPopup = findViewById(R.id.btnPreviewPopup)
        tvSignalInfo = findViewById(R.id.tvSignalInfo)

        btnAncOff.setOnClickListener { AapClient.setAncMode(AncMode.OFF); renderAapState() }
        btnAncTransparency.setOnClickListener { AapClient.setAncMode(AncMode.TRANSPARENCY); renderAapState() }
        btnAncAdaptive.setOnClickListener { AapClient.setAncMode(AncMode.ADAPTIVE); renderAapState() }
        btnAncOn.setOnClickListener { AapClient.setAncMode(AncMode.ANC); renderAapState() }
        btnReconnectAap.setOnClickListener {
            AapClient.ensureConnected(this, forceReconnect = true)
            tvAapStatus.text = "Connecting…"
        }

        switchService.setOnCheckedChangeListener { _, isChecked ->
            if (updatingSwitches) return@setOnCheckedChangeListener
            if (isChecked) {
                ensurePermissionsAndStart()
            } else {
                stopService(Intent(this, PodsScanService::class.java))
            }
        }

        switchPopup.setOnCheckedChangeListener { _, isChecked ->
            if (updatingSwitches) return@setOnCheckedChangeListener
            if (isChecked && !Settings.canDrawOverlays(this)) {
                PodsPrefs.setPopupEnabled(this, true)
                openOverlaySettings()
            } else {
                PodsPrefs.setPopupEnabled(this, isChecked)
            }
            renderOverlayState()
        }

        switchEarDetect.setOnCheckedChangeListener { _, isChecked ->
            if (updatingSwitches) return@setOnCheckedChangeListener
            PodsPrefs.setAutoPlayPause(this, isChecked)
            if (PodsBus.aap.connected) {
                AapClient.setEarDetectionEnabled(isChecked)
            }
        }

        switchConvAware.setOnCheckedChangeListener { _, isChecked ->
            if (updatingSwitches) return@setOnCheckedChangeListener
            if (PodsBus.aap.connected) {
                AapClient.setConversationalAwareness(isChecked)
            }
        }

        switchChargeLimit85.setOnCheckedChangeListener { _, isChecked ->
            if (updatingSwitches) return@setOnCheckedChangeListener
            PodsPrefs.setChargeLimit85(this, isChecked)
            if (PodsBus.aap.connected) {
                AapClient.setChargeLimit85(isChecked)
            }
        }

        btnGrantOverlay.setOnClickListener { openOverlaySettings() }

        btnPreviewPopup.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                openOverlaySettings()
                return@setOnClickListener
            }
            val sample = PodsBus.last ?: PodsReading(
                modelCode = 0x2720,
                modelName = "AirPods Pro 3",
                left = 90,
                right = 100,
                casePct = 80,
                leftCharging = false,
                rightCharging = false,
                caseCharging = true,
                leftPlacement = PodPlacement.IN_EAR,
                rightPlacement = PodPlacement.IN_EAR,
                isCaseOpen = true,
                rssi = -52,
                timeMs = SystemClock.elapsedRealtime()
            )
            PopupOverlay.show(this, sample)
        }

        ensurePermissionsAndStart()
    }

    override fun onStart() {
        super.onStart()
        PodsBus.addListener(busListener)
        renderState()
    }

    override fun onResume() {
        super.onResume()
        if (PodsBus.running && !PodsBus.aap.connected) {
            AapClient.ensureConnected(this)
        }
        renderState()
    }

    override fun onStop() {
        PodsBus.removeListener(busListener)
        super.onStop()
    }

    private fun ensurePermissionsAndStart() {
        val required = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            required.add(Manifest.permission.BLUETOOTH_SCAN)
            required.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            required.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            required.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val missing = required.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), REQ_PERMS)
        } else {
            startMonitorService()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) {
            val btOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) ==
                    PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED
            }
            if (btOk) {
                startMonitorService()
            } else {
                PodsBus.statusText = "Bluetooth permission required"
                renderState()
            }
        }
    }

    private fun startMonitorService() {
        val intent = Intent(this, PodsScanService::class.java)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun renderState() {
        val reading = PodsBus.last
        tvModelTitle.text = reading?.modelName ?: PodsBus.aap.deviceName ?: "AirPods"
        tvStatus.text = PodsBus.statusText.ifEmpty {
            if (PodsBus.running) "Open your AirPods case" else "Monitor paused"
        }

        val dotColor = when {
            (reading != null || PodsBus.aap.connected) && PodsBus.running -> Color.rgb(52, 199, 89)
            PodsBus.running -> Color.rgb(10, 132, 255)
            else -> Color.rgb(142, 142, 147)
        }
        viewStatusDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(dotColor)
        }

        if (reading != null) {
            bindRing(ringLeft, tvLeft, boltLeft, reading.left, reading.leftCharging)
            bindRing(ringRight, tvRight, boltRight, reading.right, reading.rightCharging)
            bindRing(ringCase, tvCase, boltCase, reading.casePct, reading.caseCharging)
            bindPlacement(tvLeftPlace, reading.leftPlacement)
            bindPlacement(tvRightPlace, reading.rightPlacement)
            tvSignalInfo.text = "Signal ${reading.rssi} dBm"
        } else {
            bindRing(ringLeft, tvLeft, boltLeft, -1, false)
            bindRing(ringRight, tvRight, boltRight, -1, false)
            bindRing(ringCase, tvCase, boltCase, -1, false)
            bindPlacement(tvLeftPlace, PodPlacement.DISCONNECTED)
            bindPlacement(tvRightPlace, PodPlacement.DISCONNECTED)
            tvSignalInfo.text = ""
        }

        updatingSwitches = true
        switchService.isChecked = PodsBus.running
        switchEarDetect.isChecked = PodsPrefs.isAutoPlayPause(this)
        switchChargeLimit85.isChecked = PodsPrefs.isChargeLimit85(this)
        updatingSwitches = false

        renderAapState()
        renderOverlayState()
    }

    private fun renderAapState() {
        val aap = PodsBus.aap
        val connected = aap.connected
        tvAapStatus.text = if (connected) "Connected" else "Connect AirPods audio"
        tvAapStatus.setTextColor(
            if (connected) Color.rgb(52, 199, 89) else Color.rgb(142, 142, 147)
        )
        btnReconnectAap.visibility = if (connected) View.GONE else View.VISIBLE

        styleAncButton(btnAncOff, aap.ancMode == AncMode.OFF, connected)
        styleAncButton(btnAncTransparency, aap.ancMode == AncMode.TRANSPARENCY, connected)
        styleAncButton(btnAncAdaptive, aap.ancMode == AncMode.ADAPTIVE, connected)
        styleAncButton(btnAncOn, aap.ancMode == AncMode.ANC, connected)

        updatingSwitches = true
        switchConvAware.isEnabled = connected
        if (aap.conversationalAwareness != null) {
            switchConvAware.isChecked = aap.conversationalAwareness
        }
        updatingSwitches = false
    }

    private fun styleAncButton(btn: MaterialButton, active: Boolean, enabled: Boolean) {
        btn.isEnabled = enabled
        btn.alpha = if (enabled) 1f else 0.45f
        val bg = if (active && enabled) Color.rgb(10, 132, 255) else Color.rgb(44, 44, 46)
        btn.backgroundTintList = ColorStateList.valueOf(bg)
    }

    private fun bindPlacement(tv: TextView, placement: PodPlacement) {
        if (placement == PodPlacement.DISCONNECTED) {
            tv.visibility = View.GONE
            return
        }
        tv.visibility = View.VISIBLE
        tv.text = placement.label
        tv.setTextColor(
            if (placement == PodPlacement.IN_EAR) Color.rgb(52, 199, 89)
            else Color.rgb(142, 142, 147)
        )
    }

    private fun renderOverlayState() {
        val canOverlay = Settings.canDrawOverlays(this)
        val popupEnabled = PodsPrefs.isPopupEnabled(this)

        updatingSwitches = true
        switchPopup.isChecked = canOverlay && popupEnabled
        updatingSwitches = false

        if (canOverlay) {
            btnGrantOverlay.visibility = View.GONE
            tvOverlaySub.text = if (popupEnabled) {
                "Shows automatically when case opens"
            } else {
                "Popup card is turned off"
            }
        } else {
            btnGrantOverlay.visibility = View.VISIBLE
            tvOverlaySub.text = "Overlay permission needed for popup"
        }
    }

    private fun bindRing(
        ring: BatteryRingView,
        pctView: TextView,
        boltView: ImageView,
        level: Int,
        charging: Boolean
    ) {
        ring.setBattery(level, animate = true)
        pctView.text = PodsFormat.pctOnly(level)
        boltView.visibility = if (charging && level >= 0) View.VISIBLE else View.GONE
    }

    companion object {
        private const val REQ_PERMS = 101
    }
}
