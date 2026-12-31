package com.dijia1124.plusplusbattery

import com.dijia1124.plusplusbattery.data.model.BatteryInfoType
import com.dijia1124.plusplusbattery.data.util.BccReading
import com.dijia1124.plusplusbattery.data.util.buildOplusRootEntries
import com.dijia1124.plusplusbattery.data.util.calcRawFcc
import com.dijia1124.plusplusbattery.data.util.calculateRootPowerW
import com.dijia1124.plusplusbattery.data.util.formatRootVoltage
import com.dijia1124.plusplusbattery.data.util.normalizeQmax
import com.dijia1124.plusplusbattery.data.util.normalizeVbatUvMv
import com.dijia1124.plusplusbattery.data.util.normalizeVoltageMv
import com.dijia1124.plusplusbattery.data.util.parseBatteryLogMap
import com.dijia1124.plusplusbattery.data.util.parseBccParms
import com.dijia1124.plusplusbattery.data.util.parseDualCellFlag
import com.dijia1124.plusplusbattery.data.util.parseTermCoeffBytes
import com.dijia1124.plusplusbattery.data.util.sanitizeAsciiBytes
import java.nio.ByteBuffer
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class BattUtilsTest {

    @Test
    fun formatRootVoltageFormatsSingleAndDualCell() {
        assertEquals("4213 mV", formatRootVoltage(4213, 0, isDualCell = false))
        assertEquals("4213 / 0 mV", formatRootVoltage(4213, 0, isDualCell = true))
        assertEquals("4213 / 4208 mV", formatRootVoltage(4213, 4208, isDualCell = true))
        assertEquals("4213 / 4208 mV", formatRootVoltage(4213, 4208, isDualCell = false))
    }

    @Test
    fun parseBccParmsSupportsVaryingSegmentCountsAndMissingVoltage1() {
        val twelveParts = "0,1,2,3,4,5, 4213 ,7, -850 ,9,10, 4208 "
        assertEquals(BccReading(voltage0 = 4213, voltage1 = 4208, current = -850), parseBccParms(twelveParts))

        val nineteenParts = "0,1,2,3,4,5,4213,7,1000,9,10,4208,12,13,14,15,16,17,18"
        assertEquals(BccReading(voltage0 = 4213, voltage1 = 4208, current = 1000), parseBccParms(nineteenParts))

        val twentyTwoParts = "0,1,2,3,4,5,4213,7,1000,9,10,0,12,13,14,15,16,17,18,19,20,21"
        assertEquals(BccReading(voltage0 = 4213, voltage1 = 0, current = 1000), parseBccParms(twentyTwoParts))

        val missingVoltage1 = "0,1,2,3,4,5,4213,7,-600"
        assertEquals(BccReading(voltage0 = 4213, voltage1 = null, current = -600), parseBccParms(missingVoltage1))

        assertNull(parseBccParms(null))
        assertNull(parseBccParms("   "))
        assertNull(parseBccParms("0,1,2,3,4,5"))
    }

    @Test
    fun parseDualCellFlagReturnsTriState() {
        assertEquals(true, parseDualCellFlag("0,2,0,0,186,4550,4490,4520,4475", bccVoltage1 = 0))
        assertEquals(false, parseDualCellFlag("0,1,0,0,186,4550,4490,4520,4475", bccVoltage1 = 0))
        assertEquals(true, parseDualCellFlag(null, bccVoltage1 = 4200))
        assertNull(parseDualCellFlag(null, bccVoltage1 = 0))
        assertNull(parseDualCellFlag("0,9,0,0", bccVoltage1 = null))
    }

    @Test
    fun calculateRootPowerWCoversAllFourBranches() {
        // Branch 1: both cell voltages present
        assertEquals(
            8.421,
            calculateRootPowerW(
                voltage0 = 4213,
                voltage1 = 4208,
                current = 1000,
                calibMultiplier = 1.0,
                dualBattMultiplier = 1,
                isDualCell = true,
                rootReadFailed = false,
            ),
            1e-9,
        )
        // Branch 2: confirmed dual cell but secondary voltage missing/zero
        assertEquals(
            8.426,
            calculateRootPowerW(
                voltage0 = 4213,
                voltage1 = 0,
                current = 1000,
                calibMultiplier = 1.0,
                dualBattMultiplier = 1,
                isDualCell = true,
                rootReadFailed = false,
            ),
            1e-9,
        )
        // Branch 3: confirmed single cell ignores user dualBattMultiplier
        assertEquals(
            4.213,
            calculateRootPowerW(
                voltage0 = 4213,
                voltage1 = 0,
                current = 1000,
                calibMultiplier = 1.0,
                dualBattMultiplier = 2,
                isDualCell = false,
                rootReadFailed = false,
            ),
            1e-9,
        )
        // Branch 4a: fallback uses dualBattMultiplier and calibMultiplier
        assertEquals(
            4.213,
            calculateRootPowerW(
                voltage0 = 4213,
                voltage1 = 4208,
                current = 10000,
                calibMultiplier = 0.1,
                dualBattMultiplier = 1,
                isDualCell = true,
                rootReadFailed = true,
            ),
            1e-9,
        )
        // Branch 4b: unknown cell count respects dualBattMultiplier
        assertEquals(
            8.426,
            calculateRootPowerW(
                voltage0 = 4213,
                voltage1 = 0,
                current = 1000,
                calibMultiplier = 1.0,
                dualBattMultiplier = 2,
                isDualCell = null,
                rootReadFailed = false,
            ),
            1e-9,
        )
    }

    @Test
    fun sanitizeAsciiBytesTruncatesPaddingAndControlBytes() {
        assertEquals("SN1234567890ABCDEF", sanitizeAsciiBytes("SN1234567890ABCDEF".toByteArray(Charsets.US_ASCII)))
        assertEquals(
            "SN1234567890ABCDEF",
            sanitizeAsciiBytes(
                "SN1234567890ABCDEF".toByteArray(Charsets.US_ASCII) + byteArrayOf(0xFF.toByte(), 0xFF.toByte()),
            ),
        )
        assertEquals(
            "SN1234567890ABCDEF",
            sanitizeAsciiBytes("SN1234567890ABCDEF".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x00, 0x41)),
        )
        assertEquals(
            "SN1234567890ABCDEF",
            sanitizeAsciiBytes("  SN1234567890ABCDEF  \n".toByteArray(Charsets.US_ASCII)),
        )
        assertNull(sanitizeAsciiBytes(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x00)))
        assertNull(sanitizeAsciiBytes("   \n".toByteArray(Charsets.US_ASCII)))
        assertNull(sanitizeAsciiBytes(byteArrayOf()))
    }

    @Test
    fun parseBatteryLogMapHandlesTrailingCommasAndWhitespace() {
        val head = ", batt_temp , batt_qmax , batt_fcc , "
        val value = ", 320 , 5900 , 5800 "
        assertEquals(
            mapOf("batt_temp" to "320", "batt_qmax" to "5900", "batt_fcc" to "5800"),
            parseBatteryLogMap(head, value),
        )
        assertEquals(
            mapOf("batt_qmax" to "5900"),
            parseBatteryLogMap(head, value, fields = setOf("batt_qmax")),
        )
        assertEquals(emptyMap(), parseBatteryLogMap(null, value))
        assertEquals(emptyMap(), parseBatteryLogMap(head, "   "))
    }

    @Test
    fun parseTermCoeffBytesReadsCompleteTriples() {
        val buffer = ByteBuffer.allocate(28)
        buffer.putInt(4500).putInt(100).putInt(5)
        buffer.putInt(4400).putInt(200).putInt(8)
        buffer.putInt(9999) // trailing partial record should be ignored

        assertEquals(
            listOf(Triple(4500, 100, 5), Triple(4400, 200, 8)),
            parseTermCoeffBytes(buffer.array()),
        )
        assertEquals(emptyList(), parseTermCoeffBytes(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun normalizeVoltageAndVbatUvConvertUnits() {
        assertEquals(4000, normalizeVoltageMv(4))
        assertEquals(4213, normalizeVoltageMv(4213))
        assertEquals(0, normalizeVoltageMv(0))
        assertEquals(4213, normalizeVbatUvMv(4_213_000))
        assertEquals(4213, normalizeVbatUvMv(4213))
    }

    @Test
    fun normalizeQmaxGuardsNonPositiveValues() {
        assertEquals(0, normalizeQmax(0, 5000))
        assertEquals(0, normalizeQmax(-100, 5000))
        assertEquals(5500, normalizeQmax(55000, 0))
        assertEquals(5500, normalizeQmax(55000, -5000))
        assertEquals(5500, normalizeQmax(5500, 5000))
        assertEquals(5500, normalizeQmax(55000, 5000))
        assertEquals(12000, normalizeQmax(120000, null))
    }

    @Test
    fun calcRawFccRoundsRawSoh() {
        val coeff = listOf(Triple(4500, 100, 5))
        // 100 * 95.6.roundToInt() / 100 = 96 -> 5800 - 96 = 5704
        assertEquals(5704, calcRawFcc(5800, 95.6f, 4500, coeff, 6000))
        assertEquals(0, calcRawFcc(6000, 95.6f, 4500, coeff, 6000))
        assertEquals(0, calcRawFcc(5800, 0f, 4500, coeff, 6000))
    }

    @Test
    fun buildOplusRootEntriesKeepsFullDualCellEntriesAndNormalizesVbatUv() {
        val coeff = listOf(Triple(4500, 100, 5))
        val entries = buildOplusRootEntries(
            rm = "4500",
            fcc = "5800",
            soh = "95",
            vbatUv = "4500000",
            sn = "SN1234567890ABCDEF",
            batManDate = "2025-01-01",
            battType = "DUAL_CELL_A",
            designCapacity = "6000",
            qmaxInt = 59000,
            termCoeff = coeff,
            unknownText = "Unknown",
        )

        assertEquals(
            listOf(
                BatteryInfoType.OPLUS_RM,
                BatteryInfoType.OPLUS_FCC,
                BatteryInfoType.OPLUS_RAW_FCC,
                BatteryInfoType.OPLUS_SOH,
                BatteryInfoType.OPLUS_RAW_SOH,
                BatteryInfoType.OPLUS_QMAX,
                BatteryInfoType.OPLUS_VBAT_UV,
                BatteryInfoType.OPLUS_SN,
                BatteryInfoType.OPLUS_MANU_DATE,
                BatteryInfoType.OPLUS_BATTERY_TYPE,
                BatteryInfoType.OPLUS_DESIGN_CAPACITY,
            ),
            entries.map { it.type },
        )
        assertEquals("5900 mAh", entries.first { it.type == BatteryInfoType.OPLUS_QMAX }.value)
        assertEquals("4500 mV", entries.first { it.type == BatteryInfoType.OPLUS_VBAT_UV }.value)
        assertEquals("SN1234567890ABCDEF", entries.first { it.type == BatteryInfoType.OPLUS_SN }.value)
    }

    @Test
    fun buildOplusRootEntriesFiltersMissingAndUnsupportedNodes() {
        val entries = buildOplusRootEntries(
            rm = "6800",
            fcc = "8100",
            soh = "99",
            vbatUv = null,
            sn = null,
            batManDate = null,
            battType = "SINGLE_CELL_A",
            designCapacity = "8300",
            qmaxInt = 0,
            termCoeff = emptyList(),
            unknownText = "Unknown",
        )

        assertEquals(
            listOf(
                BatteryInfoType.OPLUS_RM,
                BatteryInfoType.OPLUS_FCC,
                BatteryInfoType.OPLUS_SOH,
                BatteryInfoType.OPLUS_BATTERY_TYPE,
                BatteryInfoType.OPLUS_DESIGN_CAPACITY,
            ),
            entries.map { it.type },
        )
    }

    @Test
    fun buildOplusRootEntriesShowsUnknownForRawEntriesWhenTermCoeffPresentAndUnchanged() {
        val coeff = listOf(Triple(4500, 100, 5))
        val entries = buildOplusRootEntries(
            rm = "5000",
            fcc = "6000",
            soh = "100",
            vbatUv = "4500",
            sn = null,
            batManDate = null,
            battType = "DUAL_CELL_A",
            designCapacity = "6000",
            qmaxInt = null,
            termCoeff = coeff,
            unknownText = "Unknown",
        )

        assertEquals("Unknown mAh", entries.first { it.type == BatteryInfoType.OPLUS_RAW_FCC }.value)
        assertEquals("Unknown", entries.first { it.type == BatteryInfoType.OPLUS_RAW_SOH }.value)
    }
}
