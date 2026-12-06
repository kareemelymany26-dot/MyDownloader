package com.me.downloader.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.me.downloader.domain.model.AppSettings
import com.me.downloader.domain.model.StorageLocation
import com.me.downloader.domain.model.ThemeMode
import com.me.downloader.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "mydownloader_settings")

class SettingsDataStore(private val context: Context) : SettingsRepository {

    private object Keys {
        val DEFAULT_QUALITY = stringPreferencesKey("default_quality")
        val MAX_CONCURRENT = intPreferencesKey("max_concurrent")
        val STORAGE_LOCATION = stringPreferencesKey("storage_location")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val LANGUAGE_CODE = stringPreferencesKey("language_code")
    }

    override val settingsFlow: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        AppSettings(
            defaultQuality = prefs[Keys.DEFAULT_QUALITY] ?: "1080p",
            maxConcurrentDownloads = (prefs[Keys.MAX_CONCURRENT] ?: 3).coerceIn(1, 5),
            storageLocation = runCatching {
                StorageLocation.valueOf(prefs[Keys.STORAGE_LOCATION] ?: StorageLocation.MEDIA_STORE.name)
            }.getOrDefault(StorageLocation.MEDIA_STORE),
            themeMode = runCatching {
                ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name)
            }.getOrDefault(ThemeMode.SYSTEM),
            languageCode = prefs[Keys.LANGUAGE_CODE] ?: "en"
        )
    }

    override suspend fun setDefaultQuality(quality: String) {
        context.settingsDataStore.edit { it[Keys.DEFAULT_QUALITY] = quality }
    }

    override suspend fun setMaxConcurrentDownloads(count: Int) {
        context.settingsDataStore.edit { it[Keys.MAX_CONCURRENT] = count.coerceIn(1, 5) }
    }

    override suspend fun setStorageLocation(location: StorageLocation) {
        context.settingsDataStore.edit { it[Keys.STORAGE_LOCATION] = location.name }
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        context.settingsDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    override suspend fun setLanguageCode(code: String) {
        context.settingsDataStore.edit { it[Keys.LANGUAGE_CODE] = code }
    }
}
