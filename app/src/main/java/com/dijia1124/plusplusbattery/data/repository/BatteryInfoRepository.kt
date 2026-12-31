package com.dijia1124.plusplusbattery.data.repository

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.provider.MediaStore
import androidx.datastore.preferences.core.edit
import com.dijia1124.plusplusbattery.R
import com.dijia1124.plusplusbattery.data.model.BatteryInfo
import com.dijia1124.plusplusbattery.data.model.BatteryInfoType
import com.dijia1124.plusplusbattery.data.model.CustomEntry
import com.dijia1124.plusplusbattery.data.util.CUSTOM_ENTRIES
import com.dijia1124.plusplusbattery.data.util.DUAL_BATTERY_KEY
import com.dijia1124.plusplusbattery.data.util.ESTIMATED_FCC_KEY
import com.dijia1124.plusplusbattery.data.util.IS_CELSIUS
import com.dijia1124.plusplusbattery.data.util.MULTIPLIER_MAGNITUDE_KEY
import com.dijia1124.plusplusbattery.data.util.MULTIPLY_KEY
import com.dijia1124.plusplusbattery.data.util.buildOplusRootEntries
import com.dijia1124.plusplusbattery.data.util.calculateRootPowerW
import com.dijia1124.plusplusbattery.data.util.dataStore
import com.dijia1124.plusplusbattery.data.util.detectOplusBatteryBasePath
import com.dijia1124.plusplusbattery.data.util.formatRootVoltage
import com.dijia1124.plusplusbattery.data.util.formatTemperature
import com.dijia1124.plusplusbattery.data.util.formatWithUnit
import com.dijia1124.plusplusbattery.data.util.getHealthString
import com.dijia1124.plusplusbattery.data.util.getStatusString
import com.dijia1124.plusplusbattery.data.util.normalizeVoltageMv
import com.dijia1124.plusplusbattery.data.util.parseBccParms
import com.dijia1124.plusplusbattery.data.util.parseDualCellFlag
import com.dijia1124.plusplusbattery.data.util.readBatteryInfo
import com.dijia1124.plusplusbattery.data.util.readBatteryLogMap
import com.dijia1124.plusplusbattery.data.util.readStaticOplusBatteryNodes
import com.dijia1124.plusplusbattery.data.util.readTermCoeff
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import kotlin.collections.map
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

private const val CURRENT_FULL_IN_MA = 25
private val OPLUS_TYPES = setOf(
    BatteryInfoType.OPLUS_RM, BatteryInfoType.OPLUS_FCC,
    BatteryInfoType.OPLUS_RAW_FCC, BatteryInfoType.OPLUS_SOH,
    BatteryInfoType.OPLUS_RAW_SOH, BatteryInfoType.OPLUS_QMAX,
    BatteryInfoType.OPLUS_VBAT_UV, BatteryInfoType.OPLUS_SN,
    BatteryInfoType.OPLUS_MANU_DATE, BatteryInfoType.OPLUS_BATTERY_TYPE,
    BatteryInfoType.OPLUS_DESIGN_CAPACITY,
)

class BatteryInfoRepository @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val batteryManager get() =
        context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    private val settings by lazy { context.dataStore }

    private val calibFlow = settings.data
        .map { prefs ->
            val isMult = prefs[MULTIPLY_KEY] != false
            val mag = prefs[MULTIPLIER_MAGNITUDE_KEY] ?: 0
            if (isMult) 10.0.pow(mag.toDouble()) else 1 / 10.0.pow(mag.toDouble())
        }

    private val dualBattFlow: Flow<Int> = settings.data
        .map { prefs -> if (prefs[DUAL_BATTERY_KEY] == true) 2 else 1 }

    val isDualBattFlow: Flow<Boolean> = dualBattFlow
        .map { it == 2 }

    suspend fun setDualBatt(enabled: Boolean) {
        settings.edit { it[DUAL_BATTERY_KEY] = enabled }
    }

    suspend fun setMultiplierPrefs(isMult: Boolean, mag: Int) {
        settings.edit { prefs ->
            prefs[MULTIPLY_KEY] = isMult
            prefs[MULTIPLIER_MAGNITUDE_KEY] = mag
        }
    }

    val isMultiplyFlow: Flow<Boolean> = settings.data
        .map { prefs -> prefs[MULTIPLY_KEY] != false }

    val selectedMagnitudeFlow: Flow<Int> = settings.data
        .map { prefs -> prefs[MULTIPLIER_MAGNITUDE_KEY] ?: 0 }

    val isCelsiusFlow: Flow<Boolean> = settings.data
        .map { prefs -> prefs[IS_CELSIUS] ?: true }

    val estimatedFccFlow: Flow<String> = settings.data
        .map { prefs ->
            prefs[ESTIMATED_FCC_KEY]?.toString()
                ?: context.getString(R.string.estimating_full_charge_capacity)
        }

    suspend fun getBasicBatteryInfo(): List<BatteryInfo> = withContext(Dispatchers.IO) {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0
        val temperature = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val health = intent?.getIntExtra(BatteryManager.EXTRA_HEALTH, 0) ?: 0
        val cycleCount = intent?.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1) ?: -1
        val isCelsius = isCelsiusFlow.first()

        listOf(
            BatteryInfo(
                BatteryInfoType.LEVEL,
                "$level%",
                false,
            ),
            BatteryInfo(
                BatteryInfoType.STATUS,
                getStatusString(status, context),
                false,
            ),
            BatteryInfo(
                BatteryInfoType.HEALTH,
                getHealthString(health, context),
                false,
            ),
            BatteryInfo(
                BatteryInfoType.CYCLE_COUNT,
                if (cycleCount < 0) context.getString(R.string.unknown) else cycleCount.toString(),
                false,
            ),
            BatteryInfo(
                BatteryInfoType.TEMP,
                if (temperature == Int.MIN_VALUE) {
                    context.getString(R.string.unknown)
                } else {
                    formatTemperature(temperature, isCelsius)
                },
                false,
            ),
        )
    }

    suspend fun getRootBatteryInfo(): List<BatteryInfo> = withContext(Dispatchers.IO) {
        val calibMultiplier = calibFlow.first()
        val dualBattMultiplier = dualBattFlow.first()
        val basePath = detectOplusBatteryBasePath()
        if (basePath == null) {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val voltage = normalizeVoltageMv(intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0)
            val current = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            val power = calculateRootPowerW(
                voltage0 = voltage,
                voltage1 = 0,
                current = current,
                calibMultiplier = calibMultiplier,
                dualBattMultiplier = dualBattMultiplier,
                isDualCell = null,
                rootReadFailed = true,
            )
            return@withContext listOf(
                BatteryInfo(BatteryInfoType.VOLTAGE, "$voltage mV", false),
                BatteryInfo(BatteryInfoType.CURRENT, (current * calibMultiplier).formatWithUnit("mA"), false),
                BatteryInfo(BatteryInfoType.POWER, power.formatWithUnit("W"), false),
            )
        }

        var rootModeVoltage0 = 0
        var rootModeVoltage1 = 0
        var rootModeCurrent = 0
        var rootReadFailed = false

        val bccReading = parseBccParms(readBatteryInfo("bcc_parms", basePath))
        val parsedVoltage0 = bccReading?.voltage0
        if (parsedVoltage0 != null && parsedVoltage0 > 0) {
            rootModeVoltage0 = parsedVoltage0
            rootModeVoltage1 = bccReading.voltage1?.takeIf { it >= 0 } ?: 0
            val parsedCurrent = bccReading.current
            if (parsedCurrent != null) {
                rootModeCurrent = parsedCurrent
            } else {
                rootReadFailed = true
                rootModeCurrent = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            }
        } else {
            rootReadFailed = true
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            rootModeVoltage0 = normalizeVoltageMv(intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0)
            rootModeVoltage1 = 0
            rootModeCurrent = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        }

        val staticNodes = readStaticOplusBatteryNodes(basePath)
        val isDualCell = parseDualCellFlag(staticNodes.agingFfcData, bccReading?.voltage1)
        val rootModePower = calculateRootPowerW(
            voltage0 = rootModeVoltage0,
            voltage1 = rootModeVoltage1,
            current = rootModeCurrent,
            calibMultiplier = calibMultiplier,
            dualBattMultiplier = dualBattMultiplier,
            isDualCell = isDualCell,
            rootReadFailed = rootReadFailed,
        )
        val rm = readBatteryInfo("battery_rm", basePath)
        val fcc = readBatteryInfo("battery_fcc", basePath)
        val soh = readBatteryInfo("battery_soh", basePath)
        val vbatUv = readBatteryInfo("vbat_uv", basePath)
        val termCoeff = readTermCoeff(staticNodes.battType)
        val logMap = readBatteryLogMap(basePath = basePath, headLineOverride = staticNodes.logHead)
        val qmaxInt = logMap["batt_qmax"]?.toIntOrNull()
        val unknownText = context.getString(R.string.unknown)
        buildList {
            add(
                BatteryInfo(
                    BatteryInfoType.VOLTAGE,
                    formatRootVoltage(rootModeVoltage0, rootModeVoltage1, isDualCell == true),
                    false,
                ),
            )
            add(
                BatteryInfo(
                    BatteryInfoType.CURRENT,
                    (rootModeCurrent * calibMultiplier).formatWithUnit("mA"),
                    false,
                ),
            )
            add(
                BatteryInfo(
                    BatteryInfoType.POWER,
                    rootModePower.formatWithUnit("W"),
                    false,
                ),
            )
            addAll(
                buildOplusRootEntries(
                    rm = rm,
                    fcc = fcc,
                    soh = soh,
                    vbatUv = vbatUv,
                    sn = staticNodes.sn,
                    batManDate = staticNodes.manDate,
                    battType = staticNodes.battType,
                    designCapacity = staticNodes.designCapacity,
                    qmaxInt = qmaxInt,
                    termCoeff = termCoeff,
                    unknownText = unknownText,
                ),
            )
        }
    }

    suspend fun getNonRootVoltCurrPwr(): List<BatteryInfo> = withContext(Dispatchers.IO) {
        val calibMultiplier = calibFlow.first()
        val dualBattMultiplier = dualBattFlow.first()
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val voltage = normalizeVoltageMv(intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0)
        val current =
            batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) * calibMultiplier
        val power = current * voltage * dualBattMultiplier / 1_000_000.0

        listOf(
            BatteryInfo(BatteryInfoType.VOLTAGE, "$voltage mV", false),
            BatteryInfo(BatteryInfoType.CURRENT, current.formatWithUnit("mA"), false),
            BatteryInfo(BatteryInfoType.POWER, power.formatWithUnit("W"), false),
        )
    }

    suspend fun getEstimatedFcc(savedEstimatedFcc: String): BatteryInfo = withContext(Dispatchers.IO) {
        val calibMultiplier = calibFlow.first()
        val dualBattMultiplier = dualBattFlow.first()
        val currentNow =
            batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) * calibMultiplier
        val batteryLevel =
            batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

        if (kotlin.math.abs(currentNow) <= CURRENT_FULL_IN_MA && batteryLevel == 100) {
            val chargeCounter =
                batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            val fullChargeCapacity = (chargeCounter / 1000) * dualBattMultiplier
            if (fullChargeCapacity > 0) {
                context.dataStore.edit { prefs ->
                    prefs[ESTIMATED_FCC_KEY] = fullChargeCapacity
                }
            }
        }
        var estimatedFcc = context.getString(R.string.estimating_full_charge_capacity)

        if (savedEstimatedFcc != context.getString(R.string.estimating_full_charge_capacity)) {
            estimatedFcc = savedEstimatedFcc
            BatteryInfo(
                BatteryInfoType.EST_FCC,
                "$estimatedFcc mAh",
                false,
            )
        } else {
            BatteryInfo(
                BatteryInfoType.EST_FCC,
                estimatedFcc,
                false,
            )
        }
    }

    val customEntries: Flow<List<CustomEntry>> = settings.data
        .map { prefs ->
            prefs[CUSTOM_ENTRIES]
                ?.let { Json.decodeFromString<List<CustomEntry>>(it) }
                ?: emptyList()
        }

    suspend fun addCustomEntry(entry: CustomEntry) = settings.edit { prefs ->
        val list = customEntries.first().associateBy { it.path }.toMutableMap()
        list[entry.path] = entry
        prefs[CUSTOM_ENTRIES] = Json.encodeToString(list.values.toList())
    }

    suspend fun removeCustomEntry(path: String) = settings.edit { prefs ->
        val current = customEntries.first().filterNot { it.path == path }
        prefs[CUSTOM_ENTRIES] = Json.encodeToString(current)
    }

    suspend fun readCustomEntries(): List<BatteryInfo> = coroutineScope {
        customEntries.first().map { entry ->
            async(Dispatchers.IO) {
                val raw = readBatteryInfo("", entry.path) ?: context.getString(R.string.unknown)
                val scaled = raw.toString().toDoubleOrNull()?.let { value ->
                    value * 10.0.pow(entry.scale)
                }?.let { "%.0f".format(it) } ?: raw
                BatteryInfo(
                    type = BatteryInfoType.CUSTOM,
                    value = buildString {
                        append(scaled)
                        if (entry.unit.isNotBlank()) append(' ').append(entry.unit)
                    },
                    customTitle = resolveTitle(context, entry.title),
                )
            }
        }.awaitAll()
    }

    suspend fun exportEntriesToDownloads(
        ctx: Context,
        fileName: String = "battery_entries_${System.currentTimeMillis()}.json",
    ): Uri = withContext(Dispatchers.IO) {
        val json = Json.encodeToString(customEntries.first())

        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "application/json")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Cannot create download entry")

        resolver.openOutputStream(uri).use { it?.write(json.toByteArray()) }

        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)

        uri
    }

    suspend fun importFromUri(ctx: Context, uri: Uri) = withContext(Dispatchers.IO) {
        val incoming = readImportedEntries(ctx.contentResolver.openInputStream(uri))
        mergeAndSave(incoming)
    }

    private suspend fun mergeAndSave(incoming: List<CustomEntry>) {
        settings.edit { prefs ->
            val current = prefs[CUSTOM_ENTRIES]
                ?.let { Json.decodeFromString<List<CustomEntry>>(it) }
                .orEmpty()

            val merged = (current + incoming).associateBy { it.path }.values.toList()

            prefs[CUSTOM_ENTRIES] = Json.encodeToString(merged)
        }
    }

    private val titleResMap = mapOf(
        "cycle_count" to R.string.battery_cycle_count,
        "charge_full" to R.string.full_charge_capacity,
        "charge_full_design" to R.string.design_capacity,
        // modify this after presets are changed
    )

    private fun resolveTitle(ctx: Context, key: String): String = titleResMap[key]?.let(ctx::getString) ?: key

    suspend fun importPreset(ctx: Context, name: String) = withContext(Dispatchers.IO) {
        val incoming = readImportedEntries(ctx.assets.open("profiles/$name.json"))
        mergeAndSave(incoming)
    }

    suspend fun getAvailableBatteryInfo(isRoot: Boolean, showOplus: Boolean): List<BatteryInfo> {
        return if (isRoot) {
            val infoList = (getBasicBatteryInfo() + getRootBatteryInfo() + readCustomEntries()).toMutableList()
            if (!showOplus) {
                infoList.removeAll { it.type in OPLUS_TYPES }
            }
            infoList
        } else {
            val infoList = (getBasicBatteryInfo() + getNonRootVoltCurrPwr()).toMutableList()
            val savedFcc = estimatedFccFlow.first()
            infoList.add(getEstimatedFcc(savedFcc))
            infoList
        }
    }
}

internal fun readImportedEntries(stream: InputStream?): List<CustomEntry> {
    if (stream == null) throw IOException("Cannot read JSON")
    val json = stream.bufferedReader().use { it.readText() }
    return Json.decodeFromString<List<CustomEntry>>(json)
}
