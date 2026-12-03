package com.dijia1124.plusplusbattery

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.dijia1124.plusplusbattery.data.model.ThemePreferences
import com.dijia1124.plusplusbattery.data.repository.PrefsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals

class ThemePreferencesTest {
    @TempDir
    lateinit var directory: File

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun repository() = PrefsRepository(PreferenceDataStoreFactory.create(scope = scope) {
        File(directory, "settings.preferences_pb")
    })

    @AfterEach
    fun close() = scope.cancel()

    @Test
    fun `new installs follow system by default`() = runBlocking {
        assertEquals(ThemePreferences(followSystem = true, darkMode = false), repository().themePreferences.first())
    }

    @Test
    fun `manual dark preference is retained when follow system is disabled`() = runBlocking {
        val prefs = repository()
        prefs.setDarkMode(true)
        prefs.setFollowSystemTheme(false)
        assertEquals(ThemePreferences(followSystem = false, darkMode = true), prefs.themePreferences.first())
    }

    @Test
    fun `reading legacy preferences preserves the stored manual flag`() = runBlocking {
        val prefs = repository()
        prefs.setDarkMode(true)
        assertEquals(ThemePreferences(followSystem = true, darkMode = true), prefs.themePreferences.first())
        assertEquals(ThemePreferences(followSystem = true, darkMode = true), prefs.themePreferences.first())
    }

    @Test
    fun `returning to follow system resets manual dark in the same snapshot`() = runBlocking {
        val prefs = repository()
        prefs.setFollowSystemTheme(false)
        prefs.setDarkMode(true)
        prefs.setFollowSystemTheme(true)
        assertEquals(ThemePreferences(followSystem = true, darkMode = false), prefs.themePreferences.first())
    }
}
