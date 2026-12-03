package com.dijia1124.plusplusbattery

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.ContextThemeWrapper
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dijia1124.plusplusbattery.data.repository.PrefsRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class ThemeLaunchTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as MainApplication

    @Test
    fun startingAndWindowThemesUseNightQualifiedColors() {
        for (dark in listOf(false, true)) {
            val config = Configuration(app.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            val context = app.createConfigurationContext(config)
            val expected = Color.parseColor(if (dark) "#1C1B1F" else "#FFFBFE")
            val starting = ContextThemeWrapper(context, R.style.Theme_PlusPlusBattery_Starting)
            starting.obtainStyledAttributes(intArrayOf(
                androidx.core.splashscreen.R.attr.windowSplashScreenBackground,
                androidx.core.splashscreen.R.attr.postSplashScreenTheme,
                android.R.attr.windowLightStatusBar,
                android.R.attr.windowLightNavigationBar,
            )).use {
                assertEquals(expected, it.getColor(0, Color.MAGENTA))
                assertEquals(R.style.Theme_PlusPlusBattery, it.getResourceId(1, 0))
                assertEquals(!dark, it.getBoolean(2, dark))
                assertEquals(!dark, it.getBoolean(3, dark))
            }
            ContextThemeWrapper(context, R.style.Theme_PlusPlusBattery)
                .obtainStyledAttributes(intArrayOf(android.R.attr.windowBackground)).use {
                    assertEquals(expected, (it.getDrawable(0) as ColorDrawable).color)
                }
        }
    }

    @Test
    fun manualModesSurviveRecreationAndReturningToFollowClearsOverride() {
        val prefs = PrefsRepository(app)
        val original = runBlocking { prefs.themePreferences.first() }
        try {
            // Establish the device's current mode without a per-app override.
            runBlocking { prefs.setFollowSystemTheme(true) }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                awaitTheme(scenario, follow = true)
                var systemDark = false
                scenario.onActivity { systemDark = it.resources.configuration.isDark() }
                for (dark in listOf(true, false)) {
                    runBlocking {
                        prefs.setDarkMode(dark)
                        prefs.setFollowSystemTheme(false)
                    }
                    awaitTheme(scenario, follow = false, dark = dark)
                    scenario.recreate()
                    awaitTheme(scenario, follow = false, dark = dark)
                }
                // Exercise the return path with an override opposite to the device mode.
                runBlocking { prefs.setDarkMode(!systemDark) }
                awaitTheme(scenario, follow = false, dark = !systemDark)
                runBlocking { prefs.setFollowSystemTheme(true) }
                awaitTheme(scenario, follow = true, dark = systemDark)
                assertFalse(app.themeState.value.preferences.darkMode)
                scenario.recreate()
                awaitTheme(scenario, follow = true, dark = systemDark)
            }
        } finally {
            runBlocking {
                prefs.setFollowSystemTheme(original.followSystem)
                prefs.setDarkMode(original.darkMode)
            }
        }
    }

    private fun awaitTheme(scenario: ActivityScenario<MainActivity>, follow: Boolean, dark: Boolean? = null) {
        val deadline = android.os.SystemClock.uptimeMillis() + 10_000
        val drawnActivity = AtomicReference<MainActivity>()
        var observedActivity: MainActivity? = null
        var matches = false
        while (!matches && android.os.SystemClock.uptimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                if (observedActivity !== activity) {
                    observedActivity = activity
                    activity.window.decorView.apply {
                        viewTreeObserver.registerFrameCommitCallback { drawnActivity.set(activity) }
                        invalidate()
                    }
                }
                val theme = app.themeState.value
                matches = theme.isInitialized && theme.preferences.followSystem == follow &&
                    (dark == null || theme.useDarkTheme == dark) &&
                    activity.resources.configuration.isDark() == theme.useDarkTheme &&
                    drawnActivity.get() === activity
            }
            if (!matches) android.os.SystemClock.sleep(50)
        }
        assertTrue("Theme/resources failed to converge: ${app.themeState.value}", matches)
    }

    private fun Configuration.isDark() =
        uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
}
