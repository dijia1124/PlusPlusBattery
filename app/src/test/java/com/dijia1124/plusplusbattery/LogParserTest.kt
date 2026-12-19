package com.dijia1124.plusplusbattery

import com.dijia1124.plusplusbattery.data.parser.FallbackLogParser
import com.dijia1124.plusplusbattery.data.parser.LogParser
import com.dijia1124.plusplusbattery.data.parser.MotoLogParser
import com.dijia1124.plusplusbattery.data.parser.OPlusLogParser
import com.dijia1124.plusplusbattery.data.parser.XiaomiLogParser
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

data class Sample(val name: String, val parser: LogParser, val resource: String, val keyToAssert: String)

class LogParserTest {

    companion object {

        @JvmStatic
        fun samples() = listOf(
            Sample(
                name = "OPlus",
                parser = OPlusLogParser(),
                resource = "logcats/oplus_sample",
                keyToAssert = "fcc",
            ),
            Sample(
                name = "Moto",
                parser = MotoLogParser(),
                resource = "logcats/moto_sample",
                keyToAssert = "POWER_SUPPLY_VOLTAGE_NOW",
            ),
            Sample(
                name = "Xiaomi",
                parser = XiaomiLogParser(),
                resource = "logcats/xiaomi_sample",
                keyToAssert = "batteryLevel",
            ),
        )
    }

    @Test
    fun parseFallbackLine() {
        val parser = FallbackLogParser()
        val line = "Battery: voltage_now=4100000, capacity=85"

        assertTrue(parser.matches(line))
        assertEquals(mapOf("voltage_now" to "4100000", "capacity" to "85"), parser.parse(line))
    }

    @ParameterizedTest(name = "{0} sample should be parsed")
    @MethodSource("samples")
    fun parseWholeFile(sample: Sample) {
        val (name, parser, res, key) = sample

        val url = javaClass.classLoader!!.getResource(res)
            ?: error("Resource $res not found")
        val lines = Files.lines(java.nio.file.Paths.get(url.toURI()))

        val maps = lines.filter(parser::matches)
            .map(parser::parse)
            .toList()

        assertTrue(maps.isNotEmpty(), "$name: no line matched")
        assertTrue(
            maps.any { it.containsKey(key) },
            "$name: key '$key' not found in parsed maps",
        )
    }
}
