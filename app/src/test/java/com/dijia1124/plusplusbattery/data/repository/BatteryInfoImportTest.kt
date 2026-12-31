package com.dijia1124.plusplusbattery.data.repository

import com.dijia1124.plusplusbattery.data.model.CustomEntry
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.SerializationException
import org.junit.jupiter.api.Test

class BatteryInfoImportTest {

    @Test
    fun readsUtf8EntriesWithDefaultScaleAndClosesStream() {
        val json = """[{"path":"/temp","title":"温度","unit":"°C"}]"""
        val stream = TrackingStream(json.byteInputStream())

        val entries = readImportedEntries(stream)

        assertTrue(stream.closed)
        assertEquals(listOf(CustomEntry("/temp", "温度", "°C", 0)), entries)
    }

    @Test
    fun closesStreamAndPropagatesOriginalReadFailure() {
        val failure = IOException("Read failed")
        val source = object : InputStream() {
            override fun read(): Int = throw failure
        }
        val stream = TrackingStream(source)

        val thrown = assertFailsWith<IOException> { readImportedEntries(stream) }

        assertTrue(stream.closed)
        assertSame(failure, thrown)
    }

    @Test
    fun rejectsNullStream() {
        val thrown = assertFailsWith<IOException> { readImportedEntries(null) }

        assertEquals("Cannot read JSON", thrown.message)
    }

    @Test
    fun closesStreamOnInvalidJson() {
        val stream = TrackingStream("[".byteInputStream())

        assertFailsWith<SerializationException> { readImportedEntries(stream) }

        assertTrue(stream.closed)
    }

    @Test
    fun propagatesCloseFailureBeforeDecodingInvalidJson() {
        val failure = IOException("Close failed")
        val stream = object : FilterInputStream("[".byteInputStream()) {
            override fun close() {
                throw failure
            }
        }

        val thrown = assertFailsWith<IOException> { readImportedEntries(stream) }

        assertSame(failure, thrown)
    }

    private class TrackingStream(source: InputStream) : FilterInputStream(source) {
        var closed = false
            private set

        override fun close() {
            closed = true
            super.close()
        }
    }
}
