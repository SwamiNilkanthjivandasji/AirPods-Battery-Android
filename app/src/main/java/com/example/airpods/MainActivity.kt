package com.example.airpods

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvLeft: TextView
    private lateinit var tvRight: TextView
    private lateinit var tvCase: TextView
    private lateinit var pbLeft: ProgressBar
    private lateinit var pbRight: ProgressBar
    private lateinit var pbCase: ProgressBar
    private lateinit var tvDebug: TextView
    private lateinit var btnService: Button
    private lateinit var btnOverlay: Button

    private val listener: () -> Unit = { runOnUiThread { render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvLeft = findViewById(R.id.tvLeft)
        tvRight = findViewById(R.id.tvRight)
        tvCase = findViewById(R.id.tvCase)
        pbLeft = findViewById(R.id.pbLeft)
        pbRight = findViewById(R.id.pbRight)
        pbCase = findViewById(R.id.pbCase)
        tvDebug = findViewById(R.id.tvDebug)
        btnService = findViewById(R.id.btnService)
        btnOverlay = findViewById(R.id.btnOverlay)

        btnService.setOnClickListener { toggleService() }
        btnOverlay.setOnClickListener {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }

        requestPermissionsOrStart()
    }

    override fun onStart() {
        super.onStart()
        PodsBus.addListener(listener)
        render()
    }

    override fun onResume() {
        super.onResume()
        updateOverlayButton()
    }

    override fun onStop() {
        PodsBus.removeListener(listener)
        super.onStop()
    }

    // ---- permissions -------------------------------------------------------------------------

    private fun neededPermissions(): List<String> {
        // Android 12+ needs FINE and COARSE location requested together, otherwise the request is ignored.
        val p = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            p.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            p.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return p
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun hasScanPermissions(): Boolean {
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !granted(Manifest.permission.BLUETOOTH_SCAN)
        ) return false
        return true
    }

    private fun requestPermissionsOrStart() {
        val missing = neededPermissions().filter { !granted(it) }
        if (missing.isEmpty()) {
            startPodsService()
        } else {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), REQ_PERMS)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMS) return
        if (hasScanPermissions()) {
            startPodsService()
        } else {
            PodsBus.statusText =
                "Nearby devices અને Location (Precise) પરમિશન આપો. જરૂર પડે તો ફોનની App settings માં જઈને આપો."
            render()
        }
    }

    // ---- service -----------------------------------------------------------------------------

    private fun startPodsService() {
        if (PodsBus.running) return
        ContextCompat.startForegroundService(this, Intent(this, PodsScanService::class.java))
    }

    private fun toggleService() {
        if (PodsBus.running) {
            stopService(Intent(this, PodsScanService::class.java))
        } else if (hasScanPermissions()) {
            startPodsService()
        } else {
            requestPermissionsOrStart()
        }
    }

    // ---- UI ----------------------------------------------------------------------------------

    private fun updateOverlayButton() {
        if (Settings.canDrawOverlays(this)) {
            btnOverlay.text = "કેસ ખોલતાં પોપઅપ: ચાલુ ✓"
            btnOverlay.isEnabled = false
        } else {
            btnOverlay.text = "કેસ ખોલતાં પોપઅપ માટે પરમિશન આપો"
            btnOverlay.isEnabled = true
        }
    }

    private fun render() {
        btnService.text = if (PodsBus.running) "બેકગ્રાઉન્ડ સ્કેન બંધ કરો" else "સ્કેન શરૂ કરો"

        val r = PodsBus.last
        if (r == null) {
            tvStatus.text = PodsBus.statusText.ifEmpty { "AirPods નું કેસ ખોલો..." }
            tvLeft.text = "--%"
            tvRight.text = "--%"
            tvCase.text = "--%"
            pbLeft.progress = 0
            pbRight.progress = 0
            pbCase.progress = 0
        } else {
            val ageSec = (SystemClock.elapsedRealtime() - r.timeMs) / 1000
            tvStatus.text = if (PodsBus.running || PodsBus.statusText.isEmpty()) {
                "AirPods મળ્યા  •  Signal ${r.rssi} dBm  •  ${ageSec}s પહેલા"
            } else {
                PodsBus.statusText
            }
            tvLeft.text = PodsFormat.pct(r.left, r.leftCharging)
            tvRight.text = PodsFormat.pct(r.right, r.rightCharging)
            tvCase.text = PodsFormat.pct(r.casePct, r.caseCharging)
            pbLeft.progress = r.left.coerceAtLeast(0)
            pbRight.progress = r.right.coerceAtLeast(0)
            pbCase.progress = r.casePct.coerceAtLeast(0)
        }

        val d = PodsBus.diag
        tvDebug.text = "ડિબગ: BLE ${d.total} | Apple ${d.apple} | AirPods(0x07) ${d.pods}\n" +
            "છેલ્લું: ${d.lastHex.ifEmpty { "-" }}"
    }

    companion object {
        private const val REQ_PERMS = 101
    }
}
