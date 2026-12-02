package com.dijia1124.plusplusbattery

import com.dijia1124.plusplusbattery.data.model.ThemePreferences
import com.dijia1124.plusplusbattery.ui.theme.ApplicationNightMode
import com.dijia1124.plusplusbattery.ui.theme.ThemeController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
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
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ThemeControllerTest {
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

    @Test
    fun `startup remains uninitialized until preferences arrive`() = runTest {
        val preferences = MutableSharedFlow<ThemePreferences>()
        val modes = mutableListOf<ApplicationNightMode>()
        val controller = ThemeController(true, modes::add)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.observe(preferences, { throw it })
        }
        assertFalse(controller.state.value.isInitialized)
        assertTrue(modes.isEmpty())
        preferences.emit(ThemePreferences(followSystem = false, darkMode = false))
        assertTrue(controller.state.value.isInitialized)
        assertFalse(controller.state.value.useDarkTheme)
        assertEquals(listOf(ApplicationNightMode.LIGHT), modes)
    }

    @Test
    fun `read failure initializes fallback without writing preferences`() = runTest {
        val failure = IOException("unreadable settings")
        val failures = mutableListOf<Throwable>()
        val modes = mutableListOf<ApplicationNightMode>()
        val controller = ThemeController(true, modes::add)
        controller.observe(flow { throw failure }, failures::add)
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
        controller.observe(flow {
            emit(ThemePreferences(followSystem = false, darkMode = true))
            throw IOException("read failed after initialization")
        }, {})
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
