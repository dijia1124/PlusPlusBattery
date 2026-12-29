package com.dijia1124.plusplusbattery.data.util

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.dijia1124.plusplusbattery.R
import com.dijia1124.plusplusbattery.data.model.BatteryInfo
import com.dijia1124.plusplusbattery.data.model.BatteryInfoType
import com.dijia1124.plusplusbattery.data.model.HistoryInfo
import com.dijia1124.plusplusbattery.data.repository.HistoryInfoRepository
import com.topjohnwu.superuser.io.SuFile
import com.topjohnwu.superuser.io.SuFileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

const val BCC_VOLTAGE_0_INDEX = 6
const val BCC_CURRENT_INDEX = 8
const val BCC_VOLTAGE_1_INDEX = 11

private const val OPLUS_CHG_BATTERY_PATH = "/sys/class/oplus_chg/battery/"
private val OPLUS_BATTERY_PATH_CANDIDATES = listOf(
    OPLUS_CHG_BATTERY_PATH,
    "/sys/class/oppo_chg/battery/",
)
private const val TERM_COEFF_ROOT_PATH = "/proc/device-tree/soc/oplus,mms_gauge"
private const val TERM_COEFF_FILE_NAME = "deep_spec,term_coeff"

data class BccReading(val voltage0: Int?, val voltage1: Int?, val current: Int?)

data class StaticOplusBatteryNodes(
    val sn: String?,
    val manDate: String?,
    val battType: String?,
    val designCapacity: String?,
    val agingFfcData: String?,
    val logHead: String?,
)

private val oplusBasePathLock = Mutex()
private var oplusBasePathChecked = false
private var cachedOplusBasePath: String? = null

private val staticNodesLock = Mutex()
private val staticNodesCache = mutableMapOf<String, StaticOplusBatteryNodes>()

private val termCoeffCacheLock = Mutex()
private val termCoeffCache = mutableMapOf<String, List<Triple<Int, Int, Int>>>()

fun getStatusString(status: Int, context: Context): String = when (status) {
    BatteryManager.BATTERY_STATUS_CHARGING -> context.getString(R.string.charging)
    BatteryManager.BATTERY_STATUS_DISCHARGING -> context.getString(R.string.discharging)
    BatteryManager.BATTERY_STATUS_FULL -> context.getString(R.string.full)
    else -> context.getString(R.string.not_charging)
}

fun getHealthString(health: Int, context: Context): String = when (health) {
    BatteryManager.BATTERY_HEALTH_GOOD -> context.getString(R.string.good)
    BatteryManager.BATTERY_HEALTH_OVERHEAT -> context.getString(R.string.overheat)
    BatteryManager.BATTERY_HEALTH_DEAD -> context.getString(R.string.dead)
    BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> context.getString(R.string.overvolt)
    else -> context.getString(R.string.unknown)
}

fun getBoolString(boolVal: Boolean, context: Context): String = when (boolVal) {
    true -> context.getString(R.string.yes)
    false -> context.getString(R.string.no)
}

fun Double.formatClean(fractionDigits: Int = 2): String {
    return if (this % 1.0 == 0.0) {
        // hide decimal point for integer
        String.format(Locale.getDefault(), "%d", this.toLong())
    } else {
        // show decimal point for double
        String.format(Locale.getDefault(), "%.${fractionDigits}f", this)
    }
}

fun Double.formatWithUnit(unit: String, fractionDigits: Int = 2): String = "${this.formatClean(fractionDigits)} $unit"

fun convertCelsiusToFahrenheit(celsius: Double): Double {
    return celsius * 9 / 5 + 32
}

fun formatTemperature(temperature: Int, isCelsius: Boolean): String {
    val tempInCelsius = temperature / 10.0
    return if (isCelsius) {
        String.format(Locale.getDefault(), "%.1f°C", tempInCelsius)
    } else {
        val tempInFahrenheit = convertCelsiusToFahrenheit(tempInCelsius)
        String.format(Locale.getDefault(), "%.1f°F", tempInFahrenheit)
    }
}

fun formatTemperatureAsInt(temperature: Float, isCelsius: Boolean): String {
    return if (isCelsius) {
        "${temperature.toInt()}°C"
    } else {
        "${temperature.toInt()}°F"
    }
}

fun normalizeVoltageMv(rawVoltage: Int): Int = if (rawVoltage in 1..20) rawVoltage * 1000 else rawVoltage

fun normalizeVbatUvMv(rawVbatUv: Int): Int = if (rawVbatUv > 100_000) rawVbatUv / 1000 else rawVbatUv

fun formatRootVoltage(voltage0: Int, voltage1: Int, isDualCell: Boolean): String = if (isDualCell || voltage1 > 0) {
    "$voltage0 / $voltage1 mV"
} else {
    "$voltage0 mV"
}

fun parseBccParms(raw: String?): BccReading? {
    if (raw.isNullOrBlank()) return null
    val parts = raw.split(',').map { it.trim() }
    val voltage0 = parts.getOrNull(BCC_VOLTAGE_0_INDEX)?.toIntOrNull()
    val current = parts.getOrNull(BCC_CURRENT_INDEX)?.toIntOrNull()
    val voltage1 = parts.getOrNull(BCC_VOLTAGE_1_INDEX)?.toIntOrNull()
    if (voltage0 == null && current == null && voltage1 == null) return null
    return BccReading(voltage0 = voltage0, voltage1 = voltage1, current = current)
}

fun parseDualCellFlag(agingFfcData: String?, bccVoltage1: Int? = null): Boolean? {
    val parts = agingFfcData?.split(',')?.map { it.trim() }
    if (parts != null && parts.size > 1) {
        when (parts[1]) {
            "2" -> return true
            "1" -> return false
        }
    }
    if (bccVoltage1 != null && bccVoltage1 > 0) return true
    return null
}

fun calculateRootPowerW(
    voltage0: Int,
    voltage1: Int,
    current: Int,
    calibMultiplier: Double,
    dualBattMultiplier: Int,
    isDualCell: Boolean?,
    rootReadFailed: Boolean,
): Double = when {
    !rootReadFailed && voltage0 > 0 && voltage1 > 0 ->
        (voltage0 + voltage1) * current * calibMultiplier / 1_000_000.0

    !rootReadFailed && isDualCell == true && voltage0 > 0 && voltage1 <= 0 ->
        voltage0 * 2 * current * calibMultiplier / 1_000_000.0

    !rootReadFailed && isDualCell == false && voltage0 > 0 ->
        voltage0 * current * calibMultiplier / 1_000_000.0

    else ->
        voltage0 * current * calibMultiplier * dualBattMultiplier / 1_000_000.0
}

fun sanitizeAsciiBytes(bytes: ByteArray): String? {
    val end = bytes.indexOfFirst { byte ->
        val value = byte.toInt() and 0xFF
        value < 0x20 || value > 0x7E
    }.let { if (it == -1) bytes.size else it }
    return String(bytes, 0, end, Charsets.US_ASCII).trim().ifEmpty { null }
}

fun parseTermCoeffBytes(bytes: ByteArray): List<Triple<Int, Int, Int>> {
    val buffer = ByteBuffer.wrap(bytes)
    val list = mutableListOf<Triple<Int, Int, Int>>()
    while (buffer.remaining() >= 12) {
        val vbatUv = buffer.int
        val fccOffset = buffer.int
        val sohOffset = buffer.int
        list.add(Triple(vbatUv, fccOffset, sohOffset))
    }
    return list
}

fun parseBatteryLogMap(headLine: String?, valueLine: String?, fields: Set<String>? = null): Map<String, String> {
    if (headLine.isNullOrBlank() || valueLine.isNullOrBlank()) return emptyMap()
    val heads = headLine.split(',').map { it.trim() }
    val values = valueLine.split(',').map { it.trim() }
    val pairCount = minOf(heads.size, values.size)
    return buildMap {
        for (idx in 1 until pairCount) {
            val key = heads[idx]
            if (key.isEmpty()) continue
            if (fields != null && key !in fields) continue
            put(key, values[idx])
        }
    }
}

suspend fun detectOplusBatteryBasePath(): String? = withContext(Dispatchers.IO) {
    oplusBasePathLock.withLock {
        if (oplusBasePathChecked) return@withLock cachedOplusBasePath
        val detected = OPLUS_BATTERY_PATH_CANDIDATES.firstOrNull { candidate ->
            try {
                SuFile.open(candidate).exists()
            } catch (e: IOException) {
                false
            }
        }
        cachedOplusBasePath = detected
        oplusBasePathChecked = true
        detected
    }
}

suspend fun readBatteryInfo(field: String, basePath: String = OPLUS_CHG_BATTERY_PATH): String? =
    withContext(Dispatchers.IO) {
        try {
            SuFileInputStream.open(basePath + field).bufferedReader().use {
                it.readText().trim().takeIf { value -> value.isNotEmpty() }
            }
        } catch (e: IOException) {
            null
        }
    }

suspend fun readAsciiBatteryInfo(field: String, basePath: String = OPLUS_CHG_BATTERY_PATH): String? =
    withContext(Dispatchers.IO) {
        try {
            val bytes = SuFileInputStream.open(basePath + field).use { it.readBytes() }
            sanitizeAsciiBytes(bytes)
        } catch (e: IOException) {
            null
        }
    }

suspend fun readBatterySn(basePath: String = OPLUS_CHG_BATTERY_PATH): String? =
    readAsciiBatteryInfo("battery_sn", basePath)

suspend fun readBatteryInfo(field: String, index: Int, basePath: String = OPLUS_CHG_BATTERY_PATH): String? =
    withContext(Dispatchers.IO) {
        val raw = readBatteryInfo(field, basePath) ?: return@withContext null
        raw.split(',').getOrNull(index)?.trim()?.takeIf { it.isNotEmpty() }
    }

suspend fun readStaticOplusBatteryNodes(basePath: String): StaticOplusBatteryNodes = withContext(Dispatchers.IO) {
    staticNodesLock.withLock {
        staticNodesCache[basePath]?.let { return@withLock it }
        val nodes = StaticOplusBatteryNodes(
            sn = readBatterySn(basePath),
            manDate = readAsciiBatteryInfo("battery_manu_date", basePath),
            battType = readAsciiBatteryInfo("battery_type", basePath),
            designCapacity = readBatteryInfo("design_capacity", basePath),
            agingFfcData = readBatteryInfo("aging_ffc_data", basePath),
            logHead = readBatteryInfo("battery_log_head", basePath),
        )
        staticNodesCache[basePath] = nodes
        nodes
    }
}

suspend fun readTermCoeff(battType: String?): List<Triple<Int, Int, Int>> = withContext(Dispatchers.IO) {
    val safeBattType = battType?.takeIf {
        it.isNotBlank() && !it.contains('/') && !it.contains("..") && !it.contains('\u0000')
    }
    val cacheKey = safeBattType.orEmpty()
    termCoeffCacheLock.withLock {
        termCoeffCache[cacheKey]?.let { return@withLock it }

        val candidatePaths = buildList {
            if (safeBattType != null) {
                add("$TERM_COEFF_ROOT_PATH/$safeBattType/$TERM_COEFF_FILE_NAME")
            }
            add("$TERM_COEFF_ROOT_PATH/$TERM_COEFF_FILE_NAME")
        }

        val sourcePath = candidatePaths.firstOrNull { path ->
            try {
                SuFile.open(path).exists()
            } catch (e: IOException) {
                return@withLock emptyList()
            }
        }
        if (sourcePath == null) {
            termCoeffCache[cacheKey] = emptyList()
            return@withLock emptyList()
        }

        try {
            val bytes = SuFileInputStream.open(sourcePath).use { it.readBytes() }
            val parsed = parseTermCoeffBytes(bytes)
            termCoeffCache[cacheKey] = parsed
            parsed
        } catch (e: IOException) {
            emptyList()
        }
    }
}

@Suppress("UNUSED_PARAMETER")
suspend fun readTermCoeff(context: Context): List<Triple<Int, Int, Int>> = withContext(Dispatchers.IO) {
    val basePath = detectOplusBatteryBasePath() ?: return@withContext emptyList()
    val battType = readStaticOplusBatteryNodes(basePath).battType
    readTermCoeff(battType)
}

fun calcRawSoh(compensatedSoh: Int, vbatUv: Int, coeffList: List<Triple<Int, Int, Int>>): Float {
    if (compensatedSoh == 100) return 0f
    val match = coeffList.find { it.first == vbatUv }

    return if (match != null) {
        val sohOffset = match.third
        val factor = 1 + sohOffset.toFloat() / 100f
        compensatedSoh.toFloat() / factor
    } else {
        compensatedSoh.toFloat()
    }
}

fun calcRawFcc(
    compensatedFcc: Int,
    rawSoh: Float,
    vbatUv: Int,
    coeffList: List<Triple<Int, Int, Int>>,
    designCapacity: Int,
): Int {
    if (compensatedFcc == designCapacity) return 0
    if (rawSoh == 0f) return 0
    val match = coeffList.find { it.first == vbatUv }

    return if (match != null) {
        val fccOffset = match.second
        compensatedFcc - (fccOffset * rawSoh.roundToInt() / 100)
    } else {
        compensatedFcc
    }
}

fun buildOplusRootEntries(
    rm: String?,
    fcc: String?,
    soh: String?,
    vbatUv: String?,
    sn: String?,
    batManDate: String?,
    battType: String?,
    designCapacity: String?,
    qmaxInt: Int?,
    termCoeff: List<Triple<Int, Int, Int>>,
    unknownText: String,
): List<BatteryInfo> = buildList {
    val fccInt = fcc?.toIntOrNull()
    val sohInt = soh?.toIntOrNull()
    val normalizedVbatUvInt = vbatUv?.toIntOrNull()?.let(::normalizeVbatUvMv)
    val designCapacityInt = designCapacity?.toIntOrNull()

    rm?.let { add(BatteryInfo(BatteryInfoType.OPLUS_RM, "$it mAh")) }
    fcc?.let { add(BatteryInfo(BatteryInfoType.OPLUS_FCC, "$it mAh")) }

    if (termCoeff.isNotEmpty()) {
        val rawSohValue = calcRawSoh(sohInt ?: 0, normalizedVbatUvInt ?: 0, termCoeff)
        val rawSohText = if (rawSohValue < 0.0001f) {
            unknownText
        } else {
            rawSohValue.toDouble().formatWithUnit("%")
        }
        val rawFccValue = calcRawFcc(
            fccInt ?: 0,
            if (rawSohValue < 0.0001f) 0f else rawSohValue,
            normalizedVbatUvInt ?: 0,
            termCoeff,
            designCapacityInt ?: 0,
        )
        val rawFccText = if (rawFccValue == 0) unknownText else rawFccValue.toString()

        add(BatteryInfo(BatteryInfoType.OPLUS_RAW_FCC, "$rawFccText mAh"))
        soh?.let { add(BatteryInfo(BatteryInfoType.OPLUS_SOH, "$it %")) }
        add(BatteryInfo(BatteryInfoType.OPLUS_RAW_SOH, rawSohText))
    } else {
        soh?.let { add(BatteryInfo(BatteryInfoType.OPLUS_SOH, "$it %")) }
    }

    if (qmaxInt != null && qmaxInt > 0) {
        add(BatteryInfo(BatteryInfoType.OPLUS_QMAX, "${normalizeQmax(qmaxInt, fccInt)} mAh"))
    }
    normalizedVbatUvInt?.let { add(BatteryInfo(BatteryInfoType.OPLUS_VBAT_UV, "$it mV")) }
        ?: vbatUv?.let { add(BatteryInfo(BatteryInfoType.OPLUS_VBAT_UV, "$it mV")) }
    sn?.let { add(BatteryInfo(BatteryInfoType.OPLUS_SN, it)) }
    batManDate?.let { add(BatteryInfo(BatteryInfoType.OPLUS_MANU_DATE, it)) }
    battType?.let { add(BatteryInfo(BatteryInfoType.OPLUS_BATTERY_TYPE, it)) }
    designCapacity?.let { add(BatteryInfo(BatteryInfoType.OPLUS_DESIGN_CAPACITY, "$it mAh")) }
}

// usage: val logMap = readBatteryLogMap()
// val qMax = logMap["batt_qmax"]
suspend fun readBatteryLogMap(
    fields: Set<String>? = null,
    basePath: String? = null,
    headLineOverride: String? = null,
): Map<String, String> = withContext(Dispatchers.IO) {
    val resolvedBasePath = basePath ?: detectOplusBatteryBasePath() ?: return@withContext emptyMap()
    val headLine = headLineOverride ?: readStaticOplusBatteryNodes(resolvedBasePath).logHead
        ?: return@withContext emptyMap()
    val valueLine = readBatteryInfo("battery_log_content", resolvedBasePath) ?: return@withContext emptyMap()
    parseBatteryLogMap(headLine, valueLine, fields)
}

suspend fun safeRootReadInt(path: String, index: Int, fallback: () -> Int, onFallback: () -> Unit): Int =
    withContext(Dispatchers.IO) {
        try {
            val valueStr = readBatteryInfo(path, index)
            val parsed = valueStr?.toIntOrNull()
            if (parsed != null) {
                parsed
            } else {
                onFallback()
                fallback()
            }
        } catch (e: Exception) {
            onFallback()
            fallback()
        }
    }

suspend fun detectDualCell(basePath: String? = null, bccVoltage1: Int? = null): Boolean? = withContext(Dispatchers.IO) {
    val resolvedBasePath = basePath ?: detectOplusBatteryBasePath() ?: return@withContext null
    val agingFfcData = readStaticOplusBatteryNodes(resolvedBasePath).agingFfcData
    parseDualCellFlag(agingFfcData, bccVoltage1)
}

suspend fun isDualBattery(): Boolean = detectDualCell() == true

fun normalizeQmax(rawQ: Int, fcc: Int?): Int {
    if (rawQ <= 0) return 0
    // some models report qmax multiplied by 10
    var q = rawQ
    val ref = fcc?.takeIf { it > 0 } ?: 20000
    while (q >= ref * 2) {
        q /= 10
    }
    return q
}

suspend fun saveCycleCountToHistory(context: Context, historyInfoRepository: HistoryInfoRepository) {
    withContext(Dispatchers.IO) {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val cycleCount = intent?.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1) ?: -1
        if (cycleCount < 0) return@withContext
        val date = System.currentTimeMillis()
        val dateString = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(date))
        val newInfo = HistoryInfo(
            date = date,
            dateString = dateString,
            cycleCount = cycleCount.toString(),
        )
        historyInfoRepository.insertOrUpdate(newInfo)
    }
}
