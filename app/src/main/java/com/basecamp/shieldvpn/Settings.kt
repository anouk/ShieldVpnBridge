package com.basecamp.shieldvpn

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "shield_vpn_settings")

data class VpnSettings(
    val confText: String,
    val autoStart: Boolean,
    val killSwitch: Boolean,
)

object Settings {
    private val KEY_CONF = stringPreferencesKey("conf_text")
    private val KEY_AUTO_START = booleanPreferencesKey("auto_start")
    private val KEY_KILL_SWITCH = booleanPreferencesKey("kill_switch")

    const val DEFAULT_AUTO_START = true

    // On by default: the selected apps must never silently fall back to the
    // clear gateway. Turning it off requires a confirmation dialog in the UI.
    const val DEFAULT_KILL_SWITCH = true

    fun flow(ctx: Context): Flow<VpnSettings> = ctx.dataStore.data.map { prefs ->
        VpnSettings(
            confText = prefs[KEY_CONF].orEmpty(),
            autoStart = prefs[KEY_AUTO_START] ?: DEFAULT_AUTO_START,
            killSwitch = prefs[KEY_KILL_SWITCH] ?: DEFAULT_KILL_SWITCH,
        )
    }

    suspend fun saveConfText(ctx: Context, confText: String) {
        ctx.dataStore.edit { it[KEY_CONF] = confText }
    }

    suspend fun saveAutoStart(ctx: Context, autoStart: Boolean) {
        ctx.dataStore.edit { it[KEY_AUTO_START] = autoStart }
    }

    suspend fun saveKillSwitch(ctx: Context, killSwitch: Boolean) {
        ctx.dataStore.edit { it[KEY_KILL_SWITCH] = killSwitch }
    }
}
