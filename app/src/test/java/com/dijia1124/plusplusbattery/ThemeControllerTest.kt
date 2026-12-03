package com.dijia1124.plusplusbattery

import com.dijia1124.plusplusbattery.data.model.ThemePreferences
import com.dijia1124.plusplusbattery.ui.theme.ApplicationNightMode
import com.dijia1124.plusplusbattery.ui.theme.ThemeController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ThemeControllerTest {
    @Test
    fun `transient read failure retries and keeps observing later updates`() = runTest {
        val failure = IOException("temporary read failure")
        val failures = mutableListOf<Throwable>()
        val modes = mutableListOf<ApplicationNightMode>()
        val preferences = MutableStateFlow(ThemePreferences(followSystem = false, darkMode = true))
        var attempts = 0
        val controller = ThemeController(false, modes::add)
        val observer = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.observe(flow {
                if (++attempts == 1) throw failure
                emitAll(preferences)
            }, failures::add)
        }
        assertTrue(controller.state.value.isInitialized)
        assertFalse(controller.state.value.useDarkTheme)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(2, attempts)
        assertTrue(controller.state.value.useDarkTheme)
        preferences.value = ThemePreferences(followSystem = false, darkMode = false)
        assertFalse(controller.state.value.useDarkTheme)
        assertTrue(observer.isActive, "Observation must stay active after recovering")
        assertEquals(listOf<Throwable>(failure), failures)
        assertEquals(listOf(ApplicationNightMode.FOLLOW_SYSTEM, ApplicationNightMode.DARK,
            ApplicationNightMode.LIGHT), modes)
    }

    @Test
    fun `persistent read failures retry once per second and cancellation stops retries`() = runTest {
        var attempts = 0
        val controller = ThemeController(true) {}
        val observer = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.observe(flow {
                attempts++
                throw IOException("still unavailable")
            }, {})
        }
        assertEquals(1, attempts)
        advanceTimeBy(999)
        runCurrent()
        assertEquals(1, attempts)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, attempts)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(3, attempts)
        observer.cancelAndJoin()
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(3, attempts)
        assertTrue(observer.isCancelled)
    }

    @Test
    fun `upstream cancellation propagates without initializing fallback`() = runTest {
        val failures = mutableListOf<Throwable>()
        val controller = ThemeController(false) {}
        assertFailsWith<CancellationException> {
            controller.observe(flow { throw CancellationException("cancelled read") }, failures::add)
        }
        assertFalse(controller.state.value.isInitialized)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `programming failures propagate without being treated as read failures`() = runTest {
        val failures = mutableListOf<Throwable>()
        val controller = ThemeController(false) {}
        assertFailsWith<IllegalStateException> {
            controller.observe(flow { throw IllegalStateException("broken preference mapping") }, failures::add)
        }
        assertFalse(controller.state.value.isInitialized)
        assertTrue(failures.isEmpty())
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `default follows the effective resource configuration`(dark: Boolean) = runTest {
        val modes = mutableListOf<ApplicationNightMode>()
        val controller = ThemeController(dark, modes::add)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.observe(MutableStateFlow(ThemePreferences()), { throw it })
        }
        assertTrue(controller.state.value.isInitialized)
        assertEquals(dark, controller.state.value.useDarkTheme)
        assertEquals(listOf(ApplicationNightMode.FOLLOW_SYSTEM), modes)

        controller.onConfigurationChanged(!dark)
        assertEquals(!dark, controller.state.value.useDarkTheme)
        assertEquals(1, modes.size, "Configuration callbacks must not reapply night mode")
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `manual mode overrides configuration and is persisted once`(dark: Boolean) = runTest {
        val modes = mutableListOf<ApplicationNightMode>()
        val preferences = MutableStateFlow(ThemePreferences(followSystem = false, darkMode = dark))
        val controller = ThemeController(!dark, modes::add)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.observe(preferences, { throw it })
        }
        assertTrue(controller.state.value.isInitialized)
        assertEquals(dark, controller.state.value.useDarkTheme)
        controller.onConfigurationChanged(!dark)
        controller.onConfigurationChanged(dark)
        assertEquals(dark, controller.state.value.useDarkTheme)
        assertEquals(listOf(if (dark) ApplicationNightMode.DARK else ApplicationNightMode.LIGHT), modes)
    }

    @Test
    fun `returning to follow system clears override and follows the delivered configuration`() = runTest {
        val modes = mutableListOf<ApplicationNightMode>()
        val preferences = MutableStateFlow(ThemePreferences())
        val controller = ThemeController(false, modes::add)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.observe(preferences, { throw it })
        }
        preferences.value = ThemePreferences(followSystem = false, darkMode = true)
        controller.onConfigurationChanged(true)
        preferences.value = ThemePreferences()
        assertTrue(controller.state.value.useDarkTheme, "Keep the current theme until the override is cleared")
        controller.onConfigurationChanged(false)
        assertFalse(controller.state.value.useDarkTheme)
        assertEquals(listOf(ApplicationNightMode.FOLLOW_SYSTEM, ApplicationNightMode.DARK,
            ApplicationNightMode.FOLLOW_SYSTEM), modes)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `delayed preferences initialize the selected theme before configuration changes`(dark: Boolean) = runTest {
        val preferences = MutableSharedFlow<ThemePreferences>()
        val modes = mutableListOf<ApplicationNightMode>()
        val controller = ThemeController(!dark, modes::add)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.observe(preferences, { throw it })
        }
        advanceTimeBy(2_500)
        runCurrent()
        assertFalse(controller.state.value.isInitialized)
        assertTrue(modes.isEmpty())
        preferences.emit(ThemePreferences(followSystem = false, darkMode = dark))
        assertTrue(controller.state.value.isInitialized)
        assertEquals(dark, controller.state.value.useDarkTheme)
        // A pending platform transition must not replace the saved manual appearance.
        controller.onConfigurationChanged(!dark)
        assertEquals(dark, controller.state.value.useDarkTheme)
        controller.onConfigurationChanged(dark)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(dark, controller.state.value.useDarkTheme)
        assertEquals(listOf(if (dark) ApplicationNightMode.DARK else ApplicationNightMode.LIGHT), modes)
    }

    @Test
    fun `read failure initializes fallback without writing preferences`() = runTest {
        val failure = IOException("unreadable settings")
        val failures = mutableListOf<Throwable>()
        val modes = mutableListOf<ApplicationNightMode>()
        val controller = ThemeController(true, modes::add)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.observe(flow { throw failure }, failures::add)
        }
        assertTrue(controller.state.value.isInitialized)
        assertTrue(controller.state.value.useDarkTheme)
        assertEquals(ThemePreferences(), controller.state.value.preferences)
        assertEquals(listOf<Throwable>(failure), failures)
        assertEquals(listOf(ApplicationNightMode.FOLLOW_SYSTEM), modes)
    }

    @Test
    fun `later read failure preserves the initialized manual setting`() = runTest {
        val modes = mutableListOf<ApplicationNightMode>()
        val controller = ThemeController(false, modes::add)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.observe(flow {
                emit(ThemePreferences(followSystem = false, darkMode = true))
                throw IOException("read failed after initialization")
            }, {})
        }
        assertTrue(controller.state.value.useDarkTheme)
        assertFalse(controller.state.value.preferences.followSystem)
        assertEquals(listOf(ApplicationNightMode.DARK), modes)
    }

    @Test
    fun `stalled initialization falls back and still accepts late preferences`() = runTest {
        val preferences = MutableSharedFlow<ThemePreferences>()
        val modes = mutableListOf<ApplicationNightMode>()
        val controller = ThemeController(true, modes::add)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.observe(preferences, { throw it })
        }
        advanceTimeBy(3_000)
        runCurrent()
        assertTrue(controller.state.value.isInitialized)
        assertTrue(controller.state.value.useDarkTheme)
        assertEquals(listOf(ApplicationNightMode.FOLLOW_SYSTEM), modes)
        preferences.emit(ThemePreferences(followSystem = false, darkMode = false))
        assertFalse(controller.state.value.useDarkTheme)
        assertEquals(listOf(ApplicationNightMode.FOLLOW_SYSTEM, ApplicationNightMode.LIGHT), modes)
    }
}
