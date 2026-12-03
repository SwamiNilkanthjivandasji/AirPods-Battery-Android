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
    val leftPlacement: PodPlacement = PodPlacement.DISCONNECTED,
    val rightPlacement: PodPlacement = PodPlacement.DISCONNECTED,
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
     *  [2]=0x01 plaintext status prefix
     *  [3..4]=model code
     *  [5]=status byte
     *  [6]=battery nibbles (left/right)
     *  [7]=charging flags + case battery
     *  [8]=case lid state byte
     */
    fun parse(data: ByteArray, rssi: Int, nowMs: Long): PodsReading? {
        if (data.size < 8 || data[0] != 0x07.toByte() || data[2] != 0x01.toByte()) return null

        val model = ((data[3].toInt() and 0xFF) shl 8) or (data[4].toInt() and 0xFF)
        val status = data[5].toInt() and 0xFF
        val pods = data[6].toInt() and 0xFF
        val flags = data[7].toInt() and 0xFF

        val areValuesFlipped = (status and 0x20) == 0

        val highNibble = (pods shr 4) and 0x0F
        val lowNibble = pods and 0x0F

        val leftRaw = if (areValuesFlipped) highNibble else lowNibble
        val rightRaw = if (areValuesFlipped) lowNibble else highNibble

        val leftPct = level(leftRaw)
        val rightPct = level(rightRaw)
        val casePct = level(flags and 0x0F)

        if (leftPct < 0 && rightPct < 0 && casePct < 0) return null

        val leftCharging = if (areValuesFlipped) (flags and 0x20) != 0 else (flags and 0x10) != 0
        val rightCharging = if (areValuesFlipped) (flags and 0x10) != 0 else (flags and 0x20) != 0
        val caseCharging = (flags and 0x40) != 0

        // In-ear bits from BLE status byte
        val isThisInCase = (status and 0x40) != 0
        val bothInCase = (status and 0x04) != 0
        val leftInEarBit = if (areValuesFlipped xor isThisInCase) (status and 0x08) != 0 else (status and 0x02) != 0
        val rightInEarBit = if (areValuesFlipped xor isThisInCase) (status and 0x02) != 0 else (status and 0x08) != 0

        val leftPlacement = when {
            leftPct < 0 -> PodPlacement.DISCONNECTED
            bothInCase || (leftCharging && !leftInEarBit) -> PodPlacement.IN_CASE
            leftInEarBit -> PodPlacement.IN_EAR
            else -> PodPlacement.NOT_IN_EAR
        }
        val rightPlacement = when {
            rightPct < 0 -> PodPlacement.DISCONNECTED
            bothInCase || (rightCharging && !rightInEarBit) -> PodPlacement.IN_CASE
            rightInEarBit -> PodPlacement.IN_EAR
            else -> PodPlacement.NOT_IN_EAR
        }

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
            leftPlacement = leftPlacement,
            rightPlacement = rightPlacement,
            isCaseOpen = isCaseOpen,
            rssi = rssi,
            timeMs = nowMs
        )
    }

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

/** Persistent user settings for popup, ear detection, and monitoring behavior. */
object PodsPrefs {
    private const val PREFS_NAME = "airpods_prefs"
    private const val KEY_POPUP = "popup_enabled"
    private const val KEY_AUTO_PLAY_PAUSE = "auto_play_pause"
    private const val KEY_CHARGE_LIMIT_85 = "charge_limit_85"

    fun isPopupEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_POPUP, true)

    fun setPopupEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_POPUP, enabled)
            .apply()
    }

    fun isAutoPlayPause(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_PLAY_PAUSE, true)

    fun setAutoPlayPause(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_PLAY_PAUSE, enabled)
            .apply()
    }

    fun isChargeLimit85(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CHARGE_LIMIT_85, true)

    fun setChargeLimit85(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CHARGE_LIMIT_85, enabled)
            .apply()
    }
}

/** In-process event hub between the scan service, AAP client, and the UI. */
object PodsBus {
    @Volatile var last: PodsReading? = null
    @Volatile var aap: AapState = AapState()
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
