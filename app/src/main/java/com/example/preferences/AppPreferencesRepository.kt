package com.example.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.models.DistanceFilter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

enum class AppThemeMode(val label: String) {
    DARK("Dark"),
    LIGHT("Light"),
    SYSTEM("System");

    companion object {
        fun fromRaw(raw: String?): AppThemeMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: DARK
    }
}

data class AppPreferences(
    val themeMode: AppThemeMode = AppThemeMode.DARK,
    val defaultRadiusKm: Int = DistanceFilter.KM_10.km,
    val meetupAlertsEnabled: Boolean = true,
    val eventAlertsEnabled: Boolean = true,
    val lastUpdateCheckMillis: Long = 0L,
    val lastKnownLatestVersionCode: Long = 0L,
    val lastKnownLatestTag: String = "",
    val notificationPermissionPrompted: Boolean = false
)

private val Context.airMatePrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "airmate_app_preferences"
)

class AppPreferencesRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DEFAULT_RADIUS_KM = intPreferencesKey("default_radius_km")
        val MEETUP_ALERTS = booleanPreferencesKey("meetup_alerts_enabled")
        val EVENT_ALERTS = booleanPreferencesKey("event_alerts_enabled")
        val LAST_UPDATE_CHECK_MILLIS = longPreferencesKey("last_update_check_millis")
        val LAST_KNOWN_LATEST_VERSION_CODE = longPreferencesKey("last_known_latest_version_code")
        val LAST_KNOWN_LATEST_TAG = stringPreferencesKey("last_known_latest_tag")
        val NOTIFICATION_PERMISSION_PROMPTED = booleanPreferencesKey("notification_permission_prompted")
    }

    val preferences: Flow<AppPreferences> = context.airMatePrefsDataStore.data
        .catch { err ->
            if (err is IOException) {
                emit(androidx.datastore.preferences.core.emptyPreferences())
            } else {
                throw err
            }
        }
        .map { prefs ->
            val rawRadius = prefs[Keys.DEFAULT_RADIUS_KM] ?: DistanceFilter.KM_10.km
            val validRadius = DistanceFilter.entries.firstOrNull { it.km == rawRadius }?.km
                ?: DistanceFilter.KM_10.km
            AppPreferences(
                themeMode = AppThemeMode.fromRaw(prefs[Keys.THEME_MODE]),
                defaultRadiusKm = validRadius,
                meetupAlertsEnabled = prefs[Keys.MEETUP_ALERTS] ?: true,
                eventAlertsEnabled = prefs[Keys.EVENT_ALERTS] ?: true,
                lastUpdateCheckMillis = prefs[Keys.LAST_UPDATE_CHECK_MILLIS] ?: 0L,
                lastKnownLatestVersionCode = prefs[Keys.LAST_KNOWN_LATEST_VERSION_CODE] ?: 0L,
                lastKnownLatestTag = prefs[Keys.LAST_KNOWN_LATEST_TAG] ?: "",
                notificationPermissionPrompted = prefs[Keys.NOTIFICATION_PERMISSION_PROMPTED] ?: false
            )
        }

    suspend fun setThemeMode(mode: AppThemeMode) {
        context.airMatePrefsDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setDefaultRadiusKm(km: Int) {
        val valid = DistanceFilter.entries.firstOrNull { it.km == km }?.km ?: DistanceFilter.KM_10.km
        context.airMatePrefsDataStore.edit { it[Keys.DEFAULT_RADIUS_KM] = valid }
    }

    suspend fun setMeetupAlertsEnabled(enabled: Boolean) {
        context.airMatePrefsDataStore.edit { it[Keys.MEETUP_ALERTS] = enabled }
    }

    suspend fun setEventAlertsEnabled(enabled: Boolean) {
        context.airMatePrefsDataStore.edit { it[Keys.EVENT_ALERTS] = enabled }
    }

    suspend fun setNotificationPermissionPrompted(prompted: Boolean) {
        context.airMatePrefsDataStore.edit { it[Keys.NOTIFICATION_PERMISSION_PROMPTED] = prompted }
    }

    suspend fun recordUpdateCheck(
        checkedAtMillis: Long,
        latestVersionCode: Long? = null,
        latestTag: String? = null
    ) {
        context.airMatePrefsDataStore.edit { prefs ->
            prefs[Keys.LAST_UPDATE_CHECK_MILLIS] = checkedAtMillis
            if (latestVersionCode != null && latestVersionCode > 0L) {
                prefs[Keys.LAST_KNOWN_LATEST_VERSION_CODE] = latestVersionCode
            }
            if (!latestTag.isNullOrBlank()) {
                prefs[Keys.LAST_KNOWN_LATEST_TAG] = latestTag
            }
        }
    }

    suspend fun clearUserPreferences() {
        context.airMatePrefsDataStore.edit { prefs -> prefs.clear() }
    }
}
