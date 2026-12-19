package com.philj56.gbcc.romm

import android.content.Context
import androidx.preference.PreferenceManager

object RommPrefs {
    const val KEY_SERVER_URL = "romm_server_url"
    const val KEY_USERNAME = "romm_username"
    const val KEY_PASSWORD = "romm_password"
    const val KEY_AUTO_SYNC_SAVES = "romm_auto_sync_saves"

    fun load(context: Context): RommConfig {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return RommConfig(
            serverUrl = normalizeUrl(prefs.getString(KEY_SERVER_URL, "") ?: ""),
            username = (prefs.getString(KEY_USERNAME, "") ?: "").trim(),
            password = prefs.getString(KEY_PASSWORD, "") ?: "",
            autoSyncSaves = prefs.getBoolean(KEY_AUTO_SYNC_SAVES, true)
        )
    }

    fun save(context: Context, config: RommConfig) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit()
            .putString(KEY_SERVER_URL, normalizeUrl(config.serverUrl))
            .putString(KEY_USERNAME, config.username.trim())
            .putString(KEY_PASSWORD, config.password)
            .putBoolean(KEY_AUTO_SYNC_SAVES, config.autoSyncSaves)
            .apply()
    }

    fun isConfigured(context: Context): Boolean = load(context).isConfigured

    fun isAutoSyncEnabled(context: Context): Boolean = load(context).autoSyncSaves

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }
}
