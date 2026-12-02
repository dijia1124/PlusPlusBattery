package com.dijia1124.plusplusbattery.ui.theme

import com.dijia1124.plusplusbattery.data.model.ThemePreferences
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

enum class ApplicationNightMode { FOLLOW_SYSTEM, LIGHT, DARK }

data class ThemeState(
    val preferences: ThemePreferences = ThemePreferences(),
    val useDarkTheme: Boolean,
    val isInitialized: Boolean = false,
)

/** Owns the app theme; configuration callbacks only update the effective resource mode. */
class ThemeController(
    initialResourceDark: Boolean,
    private val applyNightMode: (ApplicationNightMode) -> Unit,
) {
    private var resourceDark = initialResourceDark
    private var appliedMode: ApplicationNightMode? = null
    private val mutableState = MutableStateFlow(ThemeState(useDarkTheme = resourceDark))
    val state = mutableState.asStateFlow()

    suspend fun observe(
        preferences: Flow<ThemePreferences>,
        onReadFailure: (Throwable) -> Unit,
        initializationTimeoutMillis: Long = 3_000,
    ): Unit = coroutineScope {
        // A slow or failed read must not leave the starting window up indefinitely.
        // Keep collecting after a timeout so a late successful read still takes effect.
        val fallback = launch {
            delay(initializationTimeoutMillis)
            if (!state.value.isInitialized) updatePreferences(ThemePreferences())
        }
        try {
            preferences.catch {
                onReadFailure(it)
                if (!state.value.isInitialized) updatePreferences(ThemePreferences())
            }.collect {
                updatePreferences(it)
                fallback.cancel()
            }
        } finally {
            fallback.cancel()
        }
    }

    fun onConfigurationChanged(isDark: Boolean) {
        resourceDark = isDark
        val current = state.value
        if (current.preferences.followSystem) {
            mutableState.value = current.copy(useDarkTheme = isDark)
        }
    }

    private fun updatePreferences(preferences: ThemePreferences) {
        val mode = when {
            preferences.followSystem -> ApplicationNightMode.FOLLOW_SYSTEM
            preferences.darkMode -> ApplicationNightMode.DARK
            else -> ApplicationNightMode.LIGHT
        }
        mutableState.value = ThemeState(
            preferences = preferences,
            useDarkTheme = if (preferences.followSystem) resourceDark else preferences.darkMode,
            isInitialized = true,
        )
        if (mode != appliedMode) {
            // Store before calling the platform, which can trigger configuration callbacks.
            appliedMode = mode
            applyNightMode(mode)
        }
    }
}
