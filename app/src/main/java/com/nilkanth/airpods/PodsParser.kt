package com.nilkanth.airpods

import android.content.Context
import java.util.concurrent.CopyOnWriteArraySet

/** One decoded AirPods "proximity pairing" advertisement. Levels are 0..100, or -1 if unknown. */
data class PodsReading(
    val modelCode: Int,
    val modelName: String,
    val left: Int,
    val right: Int,
    val casePct: Int,
    val leftCharging: Boolean,
    val rightCharging: Boolean,
    val caseCharging: Boolean,
    val isCaseOpen: Boolean,
    val rssi: Int,
    val timeMs: Long
)

/** Diagnostic counters for connection troubleshooting. */
data class PodsDiag(
    val total: Int = 0,
    val apple: Int = 0,
    val pods: Int = 0,
    val lastHex: String = ""
)

object PodsParser {
    const val APPLE_ID = 0x004C

    private val MODEL_NAMES = mapOf(
        0x0220 to "AirPods",
        0x0F20 to "AirPods (2nd Gen)",
        0x1320 to "AirPods (3rd Gen)",
        0x1920 to "AirPods 4",
        0x1B20 to "AirPods 4 (ANC)",
        0x0E20 to "AirPods Pro",
        0x1420 to "AirPods Pro (2nd Gen)",
        0x2420 to "AirPods Pro (2nd Gen)",
        0x2720 to "AirPods Pro 3",
        0x0A20 to "AirPods Max",
        0x1F20 to "AirPods Max",
        0x0320 to "Powerbeats3",
        0x0520 to "BeatsX",
        0x0620 to "Beats Solo3",
        0x0920 to "Beats Studio3",
        0x0B20 to "Powerbeats Pro",
        0x0C20 to "Beats Solo Pro",
        0x1020 to "Beats Flex",
        0x1120 to "Beats Studio Buds",
        0x1620 to "Beats Studio Buds+",
        0x1720 to "Beats Studio Pro",
        0x1220 to "Beats Fit Pro"
    )

    fun modelName(modelCode: Int): String = MODEL_NAMES[modelCode] ?: "AirPods"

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
        val leftIsHigh = (status and 0x20) == 0

        val highNibble = (pods shr 4) and 0x0F
        val lowNibble = pods and 0x0F

        val leftRaw = if (leftIsHigh) highNibble else lowNibble
        val rightRaw = if (leftIsHigh) lowNibble else highNibble

        val leftCharging = if (leftIsHigh) (flags and 0x20) != 0 else (flags and 0x10) != 0
        val rightCharging = if (leftIsHigh) (flags and 0x10) != 0 else (flags and 0x20) != 0
        val casePct = level(flags and 0x0F)

        return PodsReading(
            modelCode = model,
            modelName = modelName(model),
            left = level(leftRaw),
            right = level(rightRaw),
            casePct = casePct,
            leftCharging = leftCharging,
            rightCharging = rightCharging,
            caseCharging = (flags and 0x40) != 0,
            isCaseOpen = casePct >= 0 || (status and 0x08) != 0,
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
    fun pct(level: Int, charging: Boolean): String = when {
        level < 0 -> "--"
        charging -> "$level% ⚡"
        else -> "$level%"
    }

    fun pctOnly(level: Int): String = if (level < 0) "--" else "$level%"
}

/** Persistent user settings for popup and monitoring behavior. */
object PodsPrefs {
    private const val PREFS_NAME = "airpods_prefs"
    private const val KEY_POPUP = "popup_enabled"

    fun isPopupEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_POPUP, true)

    fun setPopupEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_POPUP, enabled)
            .apply()
    }
}

/** In-process event hub between the scan service and the UI. */
object PodsBus {
    @Volatile var last: PodsReading? = null
    @Volatile var diag: PodsDiag = PodsDiag()
    @Volatile var statusText: String = "Ready to scan"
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
