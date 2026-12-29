package com.openaudiohub.app.data

import android.content.Context

/**
 * Persistent local storage for:
 *  - Manual MAC / USB VID:PID -> Model ID overrides
 *  - Per-device saved 10-band Parametric EQ curves & preamp
 *  - Experimental protocol TX opt-in flag & AudioFX session routing preference
 */
class DevicePreferencesStore(context: Context) {
    private val prefs = context.getSharedPreferences("openaudiohub_prefs_v2", Context.MODE_PRIVATE)

    fun bindDeviceToModel(deviceKey: String, modelId: String) {
        prefs.edit().putString("bind_$deviceKey", modelId).apply()
    }

    fun clearDeviceBinding(deviceKey: String) {
        prefs.edit().remove("bind_$deviceKey").apply()
    }

    fun getBoundModelId(deviceKey: String): String? =
        prefs.getString("bind_$deviceKey", null)

    fun saveEqProfile(deviceKey: String, profile: SavedEqProfile) {
        val serialized = "${profile.preampDb}|${profile.presetName}|${profile.bandsDb.joinToString(",")}"
        prefs.edit().putString("eq_$deviceKey", serialized).apply()
    }

    fun loadEqProfile(deviceKey: String): SavedEqProfile? {
        val raw = prefs.getString("eq_$deviceKey", null) ?: return null
        val parts = raw.split("|")
        if (parts.size < 3) return null
        val preamp = parts[0].toFloatOrNull() ?: -2.0f
        val name = parts[1].ifBlank { "Custom" }
        val bands = parts[2].split(",").mapNotNull { it.toFloatOrNull() }
        if (bands.size != 10) return null
        return SavedEqProfile(bandsDb = bands, preampDb = preamp, presetName = name)
    }

    fun isExperimentalTxEnabled(): Boolean =
        prefs.getBoolean("allow_experimental_tx", false)

    fun setExperimentalTxEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("allow_experimental_tx", enabled).apply()
    }

    fun isGlobalSession0Mode(): Boolean =
        prefs.getBoolean("dsp_global_session0", true)

    fun setGlobalSession0Mode(globalSession0: Boolean) {
        prefs.edit().putBoolean("dsp_global_session0", globalSession0).apply()
    }
}
