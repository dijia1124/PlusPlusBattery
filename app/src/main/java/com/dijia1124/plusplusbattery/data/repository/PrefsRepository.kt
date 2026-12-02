package com.dijia1124.plusplusbattery.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.dijia1124.plusplusbattery.data.model.BatteryInfoType
import com.dijia1124.plusplusbattery.data.model.ThemePreferences
import com.dijia1124.plusplusbattery.data.util.DAILY_HISTORY_ENABLED
import com.dijia1124.plusplusbattery.data.util.DARK_MODE_KEY
import com.dijia1124.plusplusbattery.data.util.FLOATING_WINDOW_ALPHA
import com.dijia1124.plusplusbattery.data.util.FLOATING_WINDOW_BACKGROUND_COLOR
import com.dijia1124.plusplusbattery.data.util.FLOATING_WINDOW_FONT_WEIGHT
import com.dijia1124.plusplusbattery.data.util.FLOATING_WINDOW_SIZE
import com.dijia1124.plusplusbattery.data.util.FLOATING_WINDOW_TEXT_COLOR
import com.dijia1124.plusplusbattery.data.util.FLOATING_WINDOW_TEXT_SHADOW
import com.dijia1124.plusplusbattery.data.util.FLOATING_WINDOW_TEXT_STROKE_ENABLED
import com.dijia1124.plusplusbattery.data.util.FLOATING_WINDOW_TOUCHABLE
import com.dijia1124.plusplusbattery.data.util.FOLLOW_SYSTEM_THEME_KEY
import com.dijia1124.plusplusbattery.data.util.MONITOR_VISIBLE_ENTRIES
import com.dijia1124.plusplusbattery.data.util.POWER_CHART_EXPANDED_KEY
import com.dijia1124.plusplusbattery.data.util.REFRESH_INTERVAL_KEY
import com.dijia1124.plusplusbattery.data.util.ROOT_MODE_KEY
import com.dijia1124.plusplusbattery.data.util.SHOW_OPLUS_FIELDS
import com.dijia1124.plusplusbattery.data.util.SHOW_SWITCH_ON_DASHBOARD
import com.dijia1124.plusplusbattery.data.util.IS_CELSIUS
import com.dijia1124.plusplusbattery.data.util.dataStore
import com.dijia1124.plusplusbattery.service.DailyHistoryWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit
import javax.inject.Inject

class PrefsRepository internal constructor(
    private val dataStore: DataStore<Preferences>
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.dataStore)

    private val defaultVisibleEntries = emptySet<BatteryInfoType>()

    val refreshInterval: Flow<Int> =
        dataStore.data.map { it[REFRESH_INTERVAL_KEY] ?: 1000 }

    suspend fun setRefreshInterval(rate: Int) {
        dataStore.edit { it[REFRESH_INTERVAL_KEY] = rate }
    }

    val isRootModeFlow: Flow<Boolean> =
        dataStore.data.map { it[ROOT_MODE_KEY] == true }

    val showSwitchOnDashboardFlow: Flow<Boolean> =
        dataStore.data.map { it[SHOW_SWITCH_ON_DASHBOARD] != false }

    suspend fun setRootMode(enabled: Boolean) =
        dataStore.edit { it[ROOT_MODE_KEY] = enabled }

    private val keyToType = BatteryInfoType.entries.associateBy { it.key }

    val visibleEntriesFlow: Flow<Set<BatteryInfoType>> = dataStore.data
        .map { prefs ->
            (prefs[MONITOR_VISIBLE_ENTRIES]
                ?.takeIf(String::isNotBlank)
                ?.split(',')
                ?.mapNotNull { raw -> keyToType[ raw.trim() ] }
                ?.toSet()
                ?: defaultVisibleEntries)
        }

    suspend fun setVisibleEntries(keys: Set<BatteryInfoType>) {
        dataStore.edit { prefs ->
            prefs[MONITOR_VISIBLE_ENTRIES] = keys.joinToString(",") { it.key }
        }
    }

    suspend fun setShowSwitchOnDashboard(show: Boolean) =
        dataStore.edit { it[SHOW_SWITCH_ON_DASHBOARD] = show }

    val themePreferences: Flow<ThemePreferences> = dataStore.data.map {
        ThemePreferences(
            followSystem = it[FOLLOW_SYSTEM_THEME_KEY] != false,
            darkMode = it[DARK_MODE_KEY] == true,
        )
    }.distinctUntilChanged()

    val darkModeEnabled: Flow<Boolean> = themePreferences.map { it.darkMode }

    val followSystemTheme: Flow<Boolean> = themePreferences.map { it.followSystem }

    suspend fun setDarkMode(enabled: Boolean) =
        dataStore.edit { it[DARK_MODE_KEY] = enabled }

    suspend fun setFollowSystemTheme(enabled: Boolean) = dataStore.edit {
        it[FOLLOW_SYSTEM_THEME_KEY] = enabled
        // Preserve the settings switch behavior with a single atomic update.
        if (enabled) it[DARK_MODE_KEY] = false
    }

    // show oplus fields by default
    val showOplusFields: Flow<Boolean> =
        dataStore.data.map { it[SHOW_OPLUS_FIELDS] != false }

    suspend fun setShowOplusFields(enabled: Boolean) =
        dataStore.edit { it[SHOW_OPLUS_FIELDS] = enabled }

    val isPowerChartExpanded: Flow<Boolean> =
        dataStore.data.map { it[POWER_CHART_EXPANDED_KEY] ?: false }

    suspend fun setPowerChartExpanded(expanded: Boolean) {
        dataStore.edit { it[POWER_CHART_EXPANDED_KEY] = expanded }
    }

    val dailyHistoryEnabled: Flow<Boolean> =
        dataStore.data.map { it[DAILY_HISTORY_ENABLED] ?: false }

    suspend fun setDailyHistoryEnabled(context: Context, enabled: Boolean) {
        dataStore.edit { it[DAILY_HISTORY_ENABLED] = enabled }

        val workManager = WorkManager.getInstance(context)
        if (enabled) {
            val dailyWorkRequest = PeriodicWorkRequestBuilder<DailyHistoryWorker>(24, TimeUnit.HOURS)
                .build()

            workManager.enqueueUniquePeriodicWork(
                "DailyHistoryLog",
                ExistingPeriodicWorkPolicy.REPLACE,
                dailyWorkRequest
            )
        } else {
            workManager.cancelUniqueWork("DailyHistoryLog")
        }
    }

    val floatingWindowAlpha: Flow<Float> =
        dataStore.data.map { it[FLOATING_WINDOW_ALPHA] ?: 0.75f }

    suspend fun setFloatingWindowAlpha(alpha: Float) {
        dataStore.edit { it[FLOATING_WINDOW_ALPHA] = alpha }
    }

    val floatingWindowSize: Flow<Float> =
        dataStore.data.map { it[FLOATING_WINDOW_SIZE] ?: 1.0f }

    suspend fun setFloatingWindowSize(size: Float) {
        dataStore.edit { it[FLOATING_WINDOW_SIZE] = size }
    }

    val floatingWindowTouchable: Flow<Boolean> =
        dataStore.data.map { it[FLOATING_WINDOW_TOUCHABLE] ?: true }

    suspend fun setFloatingWindowTouchable(touchable: Boolean) {
        dataStore.edit { it[FLOATING_WINDOW_TOUCHABLE] = touchable }
    }

    val floatingWindowTextColor: Flow<String> =
        dataStore.data.map { it[FLOATING_WINDOW_TEXT_COLOR] ?: "auto" }

    suspend fun setFloatingWindowTextColor(colorKey: String) {
        dataStore.edit { it[FLOATING_WINDOW_TEXT_COLOR] = colorKey }
    }

    val floatingWindowBackgroundColor: Flow<String> =
        dataStore.data.map { it[FLOATING_WINDOW_BACKGROUND_COLOR] ?: "auto" }

    suspend fun setFloatingWindowBackgroundColor(colorKey: String) {
        dataStore.edit { it[FLOATING_WINDOW_BACKGROUND_COLOR] = colorKey }
    }

    val floatingWindowTextShadowEnabled: Flow<Boolean> =
        dataStore.data.map { it[FLOATING_WINDOW_TEXT_SHADOW] ?: false }

    suspend fun setFloatingWindowTextShadowEnabled(enabled: Boolean) {
        dataStore.edit { it[FLOATING_WINDOW_TEXT_SHADOW] = enabled }
    }

    val floatingWindowFontWeight: Flow<Int> =
        dataStore.data.map { it[FLOATING_WINDOW_FONT_WEIGHT] ?: 400 }

    suspend fun setFloatingWindowFontWeight(fontWeight: Int) {
        dataStore.edit { it[FLOATING_WINDOW_FONT_WEIGHT] = fontWeight }
    }

    val floatingWindowTextStrokeEnabled: Flow<Boolean> =
        dataStore.data.map { it[FLOATING_WINDOW_TEXT_STROKE_ENABLED] ?: false }

    suspend fun setFloatingWindowTextStrokeEnabled(enabled: Boolean) {
        dataStore.edit { it[FLOATING_WINDOW_TEXT_STROKE_ENABLED] = enabled }
    }

    val isCelsiusFlow: Flow<Boolean> =
        dataStore.data.map { it[IS_CELSIUS] ?: true }

    suspend fun setIsCelsius(isCelsius: Boolean) {
        dataStore.edit { it[IS_CELSIUS] = isCelsius }
    }
}
