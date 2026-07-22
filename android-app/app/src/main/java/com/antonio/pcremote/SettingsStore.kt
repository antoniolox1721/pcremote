package com.antonio.pcremote

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "pcremote_settings")

// No real host/token defaults here on purpose: this file is committed to a
// public repo, and the token is a live bearer credential for the relay.
// Enter your own values once in the app's Connection settings; they persist
// in DataStore from then on.
data class RemoteSettings(
    val host: String = "",
    val port: String = "5758",
    val token: String = "",
)

class SettingsStore(private val context: Context) {
    private object Keys {
        val HOST = stringPreferencesKey("host")
        val PORT = stringPreferencesKey("port")
        val TOKEN = stringPreferencesKey("token")
    }

    val settingsFlow: Flow<RemoteSettings> = context.dataStore.data.map { prefs ->
        val defaults = RemoteSettings()
        RemoteSettings(
            host = prefs[Keys.HOST] ?: defaults.host,
            port = prefs[Keys.PORT] ?: defaults.port,
            token = prefs[Keys.TOKEN] ?: defaults.token,
        )
    }

    suspend fun current(): RemoteSettings = settingsFlow.first()

    suspend fun save(settings: RemoteSettings) {
        context.dataStore.edit { prefs ->
            prefs[Keys.HOST] = settings.host
            prefs[Keys.PORT] = settings.port
            prefs[Keys.TOKEN] = settings.token
        }
    }
}
