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
     *  [0]=0x07 type (Proximity Pairing)
     *  [1]=length (0x19 = 25 for official Apple devices)
     *  [2]=0x01 plaintext status prefix (other prefixes are encrypted/identity frames with garbage offsets)
     *  [3..4]=model code (e.g. 0x2720 for AirPods Pro 3)
     *  [5]=status byte (bit 5 = primary pod; bit 6 = this pod in case; bit 4 = one pod in case; bit 2 = both in case)
     *  [6]=battery nibbles (left/right)
     *  [7]=charging flags (bits 4..6) + case battery (low nibble)
     *  [8]=case lid state byte (bit 3 == 0 -> lid open, when in-case pod is broadcasting)
     */
    fun parse(data: ByteArray, rssi: Int, nowMs: Long): PodsReading? {
        if (data.size < 8 || data[0] != 0x07.toByte() || data[2] != 0x01.toByte()) return null

        val model = ((data[3].toInt() and 0xFF) shl 8) or (data[4].toInt() and 0xFF)
        val status = data[5].toInt() and 0xFF
        val pods = data[6].toInt() and 0xFF
        val flags = data[7].toInt() and 0xFF

        // Bit 5 (0x20) of status: set -> LEFT is primary (lower nibble), clear -> values are flipped (LEFT is upper nibble).
        val areValuesFlipped = (status and 0x20) == 0

        val highNibble = (pods shr 4) and 0x0F
        val lowNibble = pods and 0x0F

        val leftRaw = if (areValuesFlipped) highNibble else lowNibble
        val rightRaw = if (areValuesFlipped) lowNibble else highNibble

        val leftPct = level(leftRaw)
        val rightPct = level(rightRaw)
        val casePct = level(flags and 0x0F)

        // Drop completely empty frames where no battery level is valid
        if (leftPct < 0 && rightPct < 0 && casePct < 0) return null

        val leftCharging = if (areValuesFlipped) (flags and 0x20) != 0 else (flags and 0x10) != 0
        val rightCharging = if (areValuesFlipped) (flags and 0x10) != 0 else (flags and 0x20) != 0
        val caseCharging = (flags and 0x40) != 0

        // Lid open state from byte [8] is reliable when at least one pod in the case is broadcasting (bit 6 or bit 2).
        val lidReliable = (status and 0x44) != 0
        val hasCaseContext = (status and 0x54) != 0
        val isCaseOpen = when {
            data.size >= 9 && hasCaseContext && lidReliable -> ((data[8].toInt() and 0x08) == 0)
            else -> casePct >= 0
        }

        return PodsReading(
            modelCode = model,
            modelName = modelName(model),
            left = leftPct,
            right = rightPct,
            casePct = casePct,
            leftCharging = leftCharging,
            rightCharging = rightCharging,
            caseCharging = caseCharging,
            isCaseOpen = isCaseOpen,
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
