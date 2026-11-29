package com.example.airpods

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvLeft: TextView
    private lateinit var tvRight: TextView
    private lateinit var tvCase: TextView
    private var bleScanner: BluetoothLeScanner? = null
    private var isScanning = false
    private var packetCount = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvLeft = findViewById(R.id.tvLeft)
        tvRight = findViewById(R.id.tvRight)
        tvCase = findViewById(R.id.tvCase)
        val btnRescan = findViewById<Button>(R.id.btnRescan)

        btnRescan.setOnClickListener {
            packetCount = 0
            stopScan()
            tvStatus.text = "ફરી સ્કેન કરી રહ્યા છીએ... કેસ ખોલો"
            startBleScan()
        }

        checkPermissionsAndScan()
    }

    private fun checkPermissionsAndScan() {
        val permissions = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        }

        val missing = permissions.filter {
            ActivityCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 101)
        } else {
            startBleScan()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                startBleScan()
            } else {
                tvStatus.text = "પરમિશન Allow કરો (Settings > Apps > AirPods Battery)"
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan() {
        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = bluetoothManager.adapter
        if (adapter == null || !adapter.isEnabled) {
            tvStatus.text = "Bluetooth ચાલુ કરો"
            return
        }

        bleScanner = adapter.bluetoothLeScanner
        if (bleScanner == null) {
            tvStatus.text = "BLE Scanner ઉપલબ્ધ નથી"
            return
        }
        if (isScanning) return

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        isScanning = true
        tvStatus.text = "Apple BLE packets શોધી રહ્યા છીએ... કેસ ખોલો"
        bleScanner?.startScan(null, settings, scanCallback)
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (isScanning) {
            try {
                bleScanner?.stopScan(scanCallback)
            } catch (_: Exception) {
            }
            isScanning = false
        }
    }

    private fun toHex(bytes: ByteArray): String =
        bytes.joinToString(" ") { b -> String.format(Locale.US, "%02X", b.toInt() and 0xFF) }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val scanRecord = result.scanRecord ?: return
            val appleData = scanRecord.getManufacturerSpecificData(0x004C) ?: return

            packetCount++
            val hexStr = toHex(appleData)

            var leftText = "--%"
            var rightText = "--%"
            var caseText = "--%"

            if (appleData.size >= 8 && appleData[0] == 0x07.toByte()) {
                val statusByte = if (appleData.size > 5) (appleData[5].toInt() and 0xFF) else 0
                val podsByte = appleData[6].toInt() and 0xFF
                val caseAndChargeByte = appleData[7].toInt() and 0xFF
                val isFlipped = (statusByte and 0x02) == 0x00

                val leftRaw = if (isFlipped) (podsByte shr 4) and 0x0F else podsByte and 0x0F
                val rightRaw = if (isFlipped) podsByte and 0x0F else (podsByte shr 4) and 0x0F
                val caseRaw = caseAndChargeByte and 0x0F

                val leftCharging = if (isFlipped) (caseAndChargeByte and 0x20) != 0 else (caseAndChargeByte and 0x10) != 0
                val rightCharging = if (isFlipped) (caseAndChargeByte and 0x10) != 0 else (caseAndChargeByte and 0x20) != 0
                val caseCharging = (caseAndChargeByte and 0x40) != 0

                leftText = formatBattery(leftRaw, leftCharging)
                rightText = formatBattery(rightRaw, rightCharging)
                caseText = formatBattery(caseRaw, caseCharging)
            }

            runOnUiThread {
                tvStatus.text = "Pkts: $packetCount | RSSI: ${result.rssi}\n004C: $hexStr"
                tvLeft.text = leftText
                tvRight.text = rightText
                tvCase.text = caseText
            }
        }

        override fun onScanFailed(errorCode: Int) {
            runOnUiThread {
                tvStatus.text = "BLE Scan Failed (Code: $errorCode)"
            }
        }
    }

    private fun formatBattery(raw: Int, isCharging: Boolean): String {
        if (raw > 10 || raw < 0) return "--%"
        val pct = if (raw == 10) 100 else (raw * 10)
        return if (isCharging) "$pct% ⚡" else "$pct%"
    }

    override fun onDestroy() {
        super.onDestroy()
        stopScan()
    }
}