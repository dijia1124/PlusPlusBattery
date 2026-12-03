package com.dijia1124.plusplusbattery

import android.app.Application
import android.app.UiModeManager
import android.content.res.Configuration
import android.util.Log
import com.dijia1124.plusplusbattery.data.repository.PrefsRepository
import com.dijia1124.plusplusbattery.ui.theme.ApplicationNightMode
import com.dijia1124.plusplusbattery.ui.theme.ThemeController
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class MainApplication : Application() {

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var themeController: ThemeController
    val themeState get() = themeController.state

    override fun onCreate() {
        super.onCreate()
        themeController = ThemeController(isDark(resources.configuration)) { mode ->
            getSystemService(UiModeManager::class.java).setApplicationNightMode(
                when (mode) {
                    ApplicationNightMode.DARK -> UiModeManager.MODE_NIGHT_YES
                    ApplicationNightMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
                    // AUTO clears the per-app override and restores the system configuration.
                    ApplicationNightMode.FOLLOW_SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
                }
            )
        }
        applicationScope.launch {
            themeController.observe(PrefsRepository(this@MainApplication).themePreferences,
                onReadFailure = { Log.e("AppTheme", "Unable to read theme preferences", it) })
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Follow the delivered configuration after the platform applies/clears its override.
        // Reading resources again here can observe the previous configuration.
        themeController.onConfigurationChanged(isDark(newConfig))
    }

    private fun isDark(configuration: Configuration) =
        configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
}
