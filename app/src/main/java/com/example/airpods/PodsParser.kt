package com.example.airpods

import java.util.concurrent.CopyOnWriteArraySet

/** One decoded AirPods "proximity pairing" advertisement. Levels are 0..100, or -1 if unknown. */
data class PodsReading(
    val modelCode: Int,
    val left: Int,
    val right: Int,
    val casePct: Int,
    val leftCharging: Boolean,
    val rightCharging: Boolean,
    val caseCharging: Boolean,
    val rssi: Int,
    val timeMs: Long
)

/** Counters shown on screen so we can see where packets get lost (no BLE / no Apple / no AirPods). */
data class PodsDiag(
    val total: Int = 0,
    val apple: Int = 0,
    val pods: Int = 0,
    val lastHex: String = ""
)

object PodsParser {
    const val APPLE_ID = 0x004C

    /**
     * [data] is ScanRecord.getManufacturerSpecificData(0x004C), i.e. WITHOUT the company id:
     *  [0]=0x07 type, [1]=length, [2]=0x01, [3..4]=model, [5]=status,
     *  [6]=battery nibbles (left/right), [7]=charging flags (high nibble) + case battery (low nibble).
     */
    fun parse(data: ByteArray, rssi: Int, nowMs: Long): PodsReading? {
        if (data.size < 8 || data[0] != 0x07.toByte()) return null

        val model = ((data[3].toInt() and 0xFF) shl 8) or (data[4].toInt() and 0xFF)
        val status = data[5].toInt() and 0xFF
        val pods = data[6].toInt() and 0xFF
        val flags = data[7].toInt() and 0xFF

        // Bit 0x20 of the status byte tells which pod the packet treats as "primary".
        // Clear -> high nibble is the LEFT pod. (The old code tested 0x02, which is the wrong bit.)
        val leftIsHigh = (status and 0x20) == 0

        val highNibble = (pods shr 4) and 0x0F
        val lowNibble = pods and 0x0F

        val leftRaw = if (leftIsHigh) highNibble else lowNibble
        val rightRaw = if (leftIsHigh) lowNibble else highNibble

        val leftCharging = if (leftIsHigh) (flags and 0x20) != 0 else (flags and 0x10) != 0
        val rightCharging = if (leftIsHigh) (flags and 0x10) != 0 else (flags and 0x20) != 0

        return PodsReading(
            modelCode = model,
            left = level(leftRaw),
            right = level(rightRaw),
            casePct = level(flags and 0x0F),
            leftCharging = leftCharging,
            rightCharging = rightCharging,
            caseCharging = (flags and 0x40) != 0,
            rssi = rssi,
            timeMs = nowMs
        )
    }

    // Nibble 0..10 = 0..100 %, 0xF = unknown. 11..14 have been seen as ">100 %" -> clamp.
    private fun level(nibble: Int): Int = when (nibble) {
        in 0..10 -> nibble * 10
        in 11..14 -> 100
        else -> -1
    }
}

object PodsFormat {
    fun pct(level: Int, charging: Boolean): String =
        if (level < 0) "--%" else if (charging) "$level% ⚡" else "$level%"
}

/** Tiny in-process hub between the scan service and the UI. */
object PodsBus {
    @Volatile var last: PodsReading? = null
    @Volatile var diag: PodsDiag = PodsDiag()
    @Volatile var statusText: String = ""
    @Volatile var running: Boolean = false

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun addListener(l: () -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    fun notifyChanged() {
        for (l in listeners) l()
    }
}
