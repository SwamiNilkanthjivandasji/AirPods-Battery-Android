package com.example.airpods

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvLeft: TextView
    private lateinit var tvRight: TextView
    private lateinit var tvCase: TextView
    private var bleScanner: BluetoothLeScanner? = null
    private var isScanning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvLeft = findViewById(R.id.tvLeft)
        tvRight = findViewById(R.id.tvRight)
        tvCase = findViewById(R.id.tvCase)
        val btnRescan = findViewById<Button>(R.id.btnRescan)

        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bleScanner = bluetoothManager.adapter?.bluetoothLeScanner

        btnRescan.setOnClickListener {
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
            val granted = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
            if (granted) {
                startBleScan()
            } else {
                tvStatus.text = "Bluetooth અને Location પરમિશન જરૂરી છે"
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan() {
        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = bluetoothManager.adapter
        if (adapter == null || !adapter.isEnabled) {
            tvStatus.text = "કૃપા કરીને Bluetooth ચાલુ કરો"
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
        tvStatus.text = "AirPods શોધી રહ્યા છીએ... કેસ ખોલો"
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

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val data = result.scanRecord?.getManufacturerSpecificData(0x004C) ?: return
            if (result.rssi < -95) return

            if (data.size >= 8 && data[0] == 0x07.toByte()) {
                val statusByte = if (data.size > 5) (data[5].toInt() and 0xFF) else 0
                val podsByte = data[6].toInt() and 0xFF
                val caseAndChargeByte = data[7].toInt() and 0xFF

                val isFlipped = (statusByte and 0x02) == 0x00

                val leftRaw = if (isFlipped) (podsByte shr 4) and 0x0F else podsByte and 0x0F
                val rightRaw = if (isFlipped) podsByte and 0x0F else (podsByte shr 4) and 0x0F
                val caseRaw = caseAndChargeByte and 0x0F

                val leftCharging = if (isFlipped) (caseAndChargeByte and 0x20) != 0 else (caseAndChargeByte and 0x10) != 0
                val rightCharging = if (isFlipped) (caseAndChargeByte and 0x10) != 0 else (caseAndChargeByte and 0x20) != 0
                val caseCharging = (caseAndChargeByte and 0x40) != 0

                runOnUiThread {
                    tvStatus.text = "BLE Packet મળ્યો (Signal: ${result.rssi} dBm)"
                    tvLeft.text = formatBattery(leftRaw, leftCharging)
                    tvRight.text = formatBattery(rightRaw, rightCharging)
                    tvCase.text = formatBattery(caseRaw, caseCharging)
                }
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