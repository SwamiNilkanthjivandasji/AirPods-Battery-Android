package com.nilkanth.airpods

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.IOException

enum class AncMode(val wireValue: Int, val label: String) {
    OFF(0x01, "Off"),
    TRANSPARENCY(0x03, "Transparency"),
    ADAPTIVE(0x04, "Adaptive"),
    ANC(0x02, "Noise Cancellation");

    companion object {
        fun fromWire(value: Int): AncMode? = entries.firstOrNull { it.wireValue == value }
    }
}

enum class PodPlacement(val label: String) {
    IN_EAR("In Ear"),
    NOT_IN_EAR("Out"),
    IN_CASE("In Case"),
    DISCONNECTED("Disconnected");

    companion object {
        fun fromWire(value: Int): PodPlacement = when (value) {
            0x00 -> IN_EAR
            0x01 -> NOT_IN_EAR
            0x02 -> IN_CASE
            else -> DISCONNECTED
        }
    }
}

data class AapState(
    val connected: Boolean = false,
    val deviceName: String? = null,
    val ancMode: AncMode? = null,
    val earDetectionEnabled: Boolean? = null,
    val conversationalAwareness: Boolean? = null,
    val leftPlacement: PodPlacement? = null,
    val rightPlacement: PodPlacement? = null,
    val leftBattery: Int? = null,
    val rightBattery: Int? = null,
    val caseBattery: Int? = null,
    val leftCharging: Boolean? = null,
    val rightCharging: Boolean? = null,
    val caseCharging: Boolean? = null
)

/**
 * Manages the Apple Accessory Protocol (AAP) L2CAP connection (PSM 0x1001) for
 * Noise Control (ANC/Transparency/Adaptive/Off), In-Ear Detection, and 1%-resolution battery.
 */
object AapClient {
    private const val PSM_AAP = 0x1001

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeMutex = Mutex()

    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var connectJob: Job? = null
    @Volatile private var primaryIsLeft: Boolean = true
    @Volatile var state: AapState = AapState()
        private set

    private var onStateChanged: ((AapState) -> Unit)? = null

    fun setListener(listener: ((AapState) -> Unit)?) {
        onStateChanged = listener
    }

    @SuppressLint("MissingPermission")
    fun ensureConnected(context: Context, forceReconnect: Boolean = false) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        if (socket != null && state.connected && !forceReconnect) return
        if (connectJob?.isActive == true && !forceReconnect) return

        val app = context.applicationContext
        connectJob?.cancel()
        connectJob = scope.launch {
            if (forceReconnect) disconnectInternal()

            val device = findConnectedAirPods(app) ?: run {
                updateState(AapState(connected = false))
                return@launch
            }

            // Retry up to 3 times because AirPods may still be finishing classic BT handshake
            for (attempt in 1..3) {
                if (!isActive) return@launch
                if (connectToDevice(device)) return@launch
                if (attempt < 3) delay(1500L * attempt)
            }
            updateState(AapState(connected = false))
        }
    }

    fun disconnect() {
        connectJob?.cancel()
        connectJob = null
        scope.launch {
            disconnectInternal()
            updateState(AapState(connected = false))
        }
    }

    fun setAncMode(mode: AncMode) {
        sendControl(0x0D, mode.wireValue)
        updateState(state.copy(ancMode = mode))
    }

    fun setEarDetectionEnabled(enabled: Boolean) {
        sendControl(0x0A, if (enabled) 0x01 else 0x02)
        updateState(state.copy(earDetectionEnabled = enabled))
    }

    fun setConversationalAwareness(enabled: Boolean) {
        sendControl(0x28, if (enabled) 0x01 else 0x02)
        updateState(state.copy(conversationalAwareness = enabled))
    }

    private fun sendControl(controlId: Int, value: Int) {
        val packet = byteArrayOf(
            0x04, 0x00, 0x04, 0x00,
            0x09, 0x00,
            controlId.toByte(), value.toByte(),
            0x00, 0x00, 0x00
        )
        scope.launch {
            writePacket(packet)
        }
    }

    private suspend fun writePacket(bytes: ByteArray) {
        val sock = socket ?: return
        writeMutex.withLock {
            withContext(Dispatchers.IO) {
                try {
                    sock.outputStream.write(bytes)
                    sock.outputStream.flush()
                } catch (_: IOException) {
                    disconnectInternal()
                    updateState(AapState(connected = false))
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectToDevice(device: BluetoothDevice): Boolean {
        val sock = try {
            createL2capSocket(device, PSM_AAP)
        } catch (_: Exception) {
            return false
        }

        try {
            sock.connect()
        } catch (_: Exception) {
            closeQuietly(sock)
            return false
        }

        socket = sock
        updateState(AapState(connected = true, deviceName = device.name ?: "AirPods"))

        try {
            val handshake = byteArrayOf(
                0x00, 0x00, 0x04, 0x00, 0x01, 0x00, 0x02, 0x00,
                0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
            )
            val notif1 = byteArrayOf(
                0x04, 0x00, 0x04, 0x00, 0x0F, 0x00,
                0xFF.toByte(), 0xFF.toByte(), 0xEF.toByte(), 0xFF.toByte()
            )
            val notif2 = byteArrayOf(
                0x04, 0x00, 0x04, 0x00, 0x0F, 0x00,
                0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()
            )
            val initExt = byteArrayOf(
                0x04, 0x00, 0x04, 0x00, 0x4D, 0x00, 0xD7.toByte(), 0x00,
                0x00, 0x00, 0x00, 0x00, 0x00, 0x00
            )

            sock.outputStream.write(handshake)
            sock.outputStream.flush()
            sock.outputStream.write(notif1)
            sock.outputStream.flush()
            sock.outputStream.write(notif2)
            sock.outputStream.flush()
            sock.outputStream.write(initExt)
            sock.outputStream.flush()
        } catch (_: Exception) {
            closeQuietly(sock)
            socket = null
            updateState(AapState(connected = false))
            return false
        }

        // Read loop on this IO coroutine until socket closes
        val buf = ByteArray(1024)
        try {
            val input = sock.inputStream
            while (scope.isActive) {
                val len = input.read(buf)
                if (len <= 0) break
                handlePacket(buf.copyOfRange(0, len))
            }
        } catch (_: IOException) {
        } finally {
            closeQuietly(sock)
            if (socket === sock) {
                socket = null
                updateState(AapState(connected = false))
            }
        }
        return true
    }

    private fun handlePacket(raw: ByteArray) {
        if (raw.size < 6) return
        val packetType = le16(raw, 0)
        if (packetType != 0x0004) return

        val cmd = le16(raw, 4)
        val payload = if (raw.size > 6) raw.copyOfRange(6, raw.size) else return

        when (cmd) {
            0x0004 -> decodeBatteryInfo(payload)
            0x0006 -> decodeEarDetection(payload)
            0x0008 -> decodeBudRole(payload)
            0x0009 -> decodeControl(payload)
        }
    }

    private fun decodeBatteryInfo(payload: ByteArray) {
        if (payload.isEmpty()) return
        val count = payload[0].toInt() and 0xFF
        var offset = 1
        var s = state

        for (i in 0 until count) {
            if (offset + 5 > payload.size) break
            val type = payload[offset].toInt() and 0xFF
            val pct = payload[offset + 2].toInt() and 0xFF
            val chargingByte = payload[offset + 3].toInt() and 0xFF
            offset += 5

            if (pct > 100) continue
            val isCharging = chargingByte == 0x01

            when (type) {
                0x02 -> s = s.copy(leftBattery = pct, leftCharging = isCharging)
                0x04 -> s = s.copy(rightBattery = pct, rightCharging = isCharging)
                0x08 -> s = s.copy(caseBattery = pct, caseCharging = isCharging)
            }
        }
        updateState(s)
    }

    private fun decodeEarDetection(payload: ByteArray) {
        if (payload.size < 2) return
        val primary = PodPlacement.fromWire(payload[0].toInt() and 0xFF)
        val secondary = PodPlacement.fromWire(payload[1].toInt() and 0xFF)

        val left = if (primaryIsLeft) primary else secondary
        val right = if (primaryIsLeft) secondary else primary
        updateState(state.copy(leftPlacement = left, rightPlacement = right))
    }

    private fun decodeBudRole(payload: ByteArray) {
        if (payload.isEmpty()) return
        // Byte 0 or 1 indicates primary bud role (0x01 = left, 0x02 = right)
        val role = payload[0].toInt() and 0xFF
        if (role == 0x01) primaryIsLeft = true
        else if (role == 0x02) primaryIsLeft = false
    }

    private fun decodeControl(payload: ByteArray) {
        if (payload.size < 2) return
        val settingId = payload[0].toInt() and 0xFF
        val value = payload[1].toInt() and 0xFF

        when (settingId) {
            0x0D -> AncMode.fromWire(value)?.let { mode ->
                updateState(state.copy(ancMode = mode))
            }
            0x0A -> decodeAppleBool(value)?.let { enabled ->
                updateState(state.copy(earDetectionEnabled = enabled))
            }
            0x28 -> decodeAppleBool(value)?.let { enabled ->
                updateState(state.copy(conversationalAwareness = enabled))
            }
        }
    }

    private fun decodeAppleBool(v: Int): Boolean? = when (v) {
        0x01 -> true
        0x02 -> false
        else -> null
    }

    private fun updateState(newState: AapState) {
        state = newState
        onStateChanged?.invoke(newState)
    }

    private fun createL2capSocket(device: BluetoothDevice, psm: Int): BluetoothSocket {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                HiddenApiBypass.addHiddenApiExemptions("Landroid/bluetooth/")
            } catch (_: Throwable) {
            }
        }
        val method = BluetoothDevice::class.java.getDeclaredMethod(
            "createInsecureL2capSocket",
            Int::class.javaPrimitiveType
        )
        return method.invoke(device, psm) as BluetoothSocket
    }

    @SuppressLint("MissingPermission")
    private fun findConnectedAirPods(context: Context): BluetoothDevice? {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: return null
        if (!adapter.isEnabled) return null
        val bonded = adapter.bondedDevices ?: return null

        val connectedAudio = bonded.filter { dev ->
            isDeviceConnected(dev) &&
                (dev.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO ||
                    dev.name?.contains("AirPods", ignoreCase = true) == true ||
                    dev.name?.contains("Beats", ignoreCase = true) == true)
        }
        return connectedAudio.firstOrNull {
            it.name?.contains("AirPods", ignoreCase = true) == true ||
                it.name?.contains("Beats", ignoreCase = true) == true
        } ?: connectedAudio.firstOrNull()
    }

    private fun isDeviceConnected(device: BluetoothDevice): Boolean {
        return try {
            val method = BluetoothDevice::class.java.getMethod("isConnected")
            method.invoke(device) as? Boolean ?: false
        } catch (_: Exception) {
            false
        }
    }

    private fun disconnectInternal() {
        val sock = socket
        socket = null
        if (sock != null) closeQuietly(sock)
    }

    private fun closeQuietly(sock: BluetoothSocket) {
        try {
            sock.close()
        } catch (_: Exception) {
        }
    }

    private fun le16(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
}
