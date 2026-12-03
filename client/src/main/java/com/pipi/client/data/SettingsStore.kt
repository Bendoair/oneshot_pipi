package com.pipi.client.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class AppSettings(
    val serverUrl: String,
    /** Public IP/host to announce; blank = let the server use the observed address. */
    val advertisedHost: String,
    /** Local UDP port the QUIC listener binds. */
    val quicPort: Int,
    /** Port friends should dial; 0 = same as [quicPort]. Useful behind a router port-forward. */
    val advertisedPort: Int,
) {
    val effectiveAdvertisedPort: Int get() = if (advertisedPort in 1..65535) advertisedPort else quicPort

    val wsUrl: String
        get() = serverUrl.trimEnd('/')
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://")
}

/** Non-secret, device-local configuration. */
class SettingsStore(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("pipi_settings", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<AppSettings> = _settings

    private fun read() = AppSettings(
        serverUrl = prefs.getString(KEY_SERVER, DEFAULT_SERVER) ?: DEFAULT_SERVER,
        advertisedHost = prefs.getString(KEY_ADVERTISED_HOST, "") ?: "",
        quicPort = prefs.getInt(KEY_QUIC_PORT, DEFAULT_QUIC_PORT),
        advertisedPort = prefs.getInt(KEY_ADVERTISED_PORT, 0),
    )

    fun setServerUrl(url: String) {
        prefs.edit { putString(KEY_SERVER, url.trim()) }
        _settings.value = read()
    }

    fun setAdvertisedHost(host: String) {
        prefs.edit { putString(KEY_ADVERTISED_HOST, host.trim()) }
        _settings.value = read()
    }

    fun setQuicPort(port: Int) {
        prefs.edit { putInt(KEY_QUIC_PORT, port.coerceIn(1024, 65535)) }
        _settings.value = read()
    }

    fun setAdvertisedPort(port: Int) {
        prefs.edit { putInt(KEY_ADVERTISED_PORT, if (port in 1..65535) port else 0) }
        _settings.value = read()
    }

    companion object {
        const val DEFAULT_SERVER = "http://10.0.2.2:8080"
        const val DEFAULT_QUIC_PORT = 4433
        private const val KEY_SERVER = "server_url"
        private const val KEY_ADVERTISED_HOST = "advertised_host"
        private const val KEY_QUIC_PORT = "quic_port"
        private const val KEY_ADVERTISED_PORT = "advertised_port"
    }
}
