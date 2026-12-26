package tw.taichung.trafficreport.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.updatePrefsDataStore: DataStore<Preferences> by preferencesDataStore(name = "app_update_prefs")

data class UpdatePreferences(
    val autoCheckEnabled: Boolean = true,
    val lastCheckedAtMillis: Long = 0L,
    val ignoredTag: String = ""
)

class UpdatePreferencesStore(private val context: Context) {

    private val autoCheckKey = booleanPreferencesKey("auto_check_enabled")
    private val lastCheckedKey = longPreferencesKey("last_checked_at_millis")
    private val ignoredTagKey = stringPreferencesKey("ignored_release_tag")

    val prefsFlow: Flow<UpdatePreferences> = context.updatePrefsDataStore.data
        .catch { ex -> if (ex is IOException) emit(emptyPreferences()) else throw ex }
        .map { p ->
            UpdatePreferences(
                autoCheckEnabled = p[autoCheckKey] ?: true,
                lastCheckedAtMillis = p[lastCheckedKey] ?: 0L,
                ignoredTag = p[ignoredTagKey].orEmpty()
            )
        }

    suspend fun getOnce(): UpdatePreferences = prefsFlow.first()

    suspend fun setAutoCheckEnabled(enabled: Boolean) {
        context.updatePrefsDataStore.edit { it[autoCheckKey] = enabled }
    }

    suspend fun recordCheckTimestamp(millis: Long = System.currentTimeMillis()) {
        context.updatePrefsDataStore.edit { it[lastCheckedKey] = millis }
    }

    suspend fun ignoreTag(tag: String) {
        context.updatePrefsDataStore.edit { it[ignoredTagKey] = tag }
    }

    suspend fun clearIgnoredTag() {
        context.updatePrefsDataStore.edit { it.remove(ignoredTagKey) }
    }
}
