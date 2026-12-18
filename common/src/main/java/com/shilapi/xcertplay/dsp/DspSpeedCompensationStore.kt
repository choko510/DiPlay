package com.shilapi.xcertplay.dsp

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.shilapi.xcertplay.speed.SpeedCompensationCurve
import com.shilapi.xcertplay.speed.SpeedCompensationPreset
import com.shilapi.xcertplay.speed.SpeedCompensationSettings
import com.shilapi.xcertplay.speed.SpeedCurvePoint

/**
 * Persists the speed compensation settings.
 *
 * The saved DSP profile is never touched: only the feature toggle, the preset, and the
 * custom curve are stored here. Corrupt or unknown data falls back to the defaults
 * (master OFF) instead of throwing, and no location data is written.
 *
 * Schema 2 is volume-only. Loading a schema 1 file drops the legacy speed EQ values and
 * rewrites the curve on the current six editor points, so an old EQ setting can never
 * become effective again.
 */
internal class DspSpeedCompensationStore(
    context: Context,
    preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE),
) {
    private val preferences = preferences

    fun load(): SpeedCompensationSettings {
        val migrated = runCatching {
            preferences.getInt(KEY_SCHEMA, 0) == LEGACY_SCHEMA_VERSION
        }.getOrDefault(false)
        val settings = runCatching { loadOrNull() }.getOrNull() ?: SpeedCompensationSettings()
        if (migrated) runCatching { save(settings) }
        return settings
    }

    private fun loadOrNull(): SpeedCompensationSettings {
        val schema = preferences.getInt(KEY_SCHEMA, SCHEMA_VERSION)
        if (schema != SCHEMA_VERSION && schema != LEGACY_SCHEMA_VERSION) {
            // Unknown versions fall back to safe defaults rather than guessing at incompatible data.
            return SpeedCompensationSettings()
        }
        val preset = runCatching {
            SpeedCompensationPreset.valueOf(preferences.getString(KEY_PRESET, null) ?: return@runCatching null)
        }.getOrNull() ?: return SpeedCompensationSettings()
        val legacyVolumeEnabled = schema == LEGACY_SCHEMA_VERSION &&
            preferences.getBoolean(KEY_VOLUME_ENABLED, true)
        val curve = loadCurve()?.volumeOnly()?.normalizedToDefaultSpeeds() ?: SpeedCompensationCurve.STANDARD
        return SpeedCompensationSettings(
            masterEnabled = preset != SpeedCompensationPreset.OFF &&
                preferences.getBoolean(KEY_MASTER_ENABLED, false) &&
                (schema != LEGACY_SCHEMA_VERSION || legacyVolumeEnabled),
            preset = preset,
            customCurve = curve,
        )
    }

    fun save(settings: SpeedCompensationSettings) {
        val curve = settings.customCurve.volumeOnly().normalizedToDefaultSpeeds()
        preferences.edit {
            putInt(KEY_SCHEMA, SCHEMA_VERSION)
            putBoolean(KEY_MASTER_ENABLED, settings.masterEnabled)
            putString(KEY_PRESET, settings.preset.name)
            putInt(KEY_POINT_COUNT, curve.points.size)
            remove(KEY_VOLUME_ENABLED)
            remove(KEY_EQ_ENABLED)
            curve.points.forEachIndexed { index, point ->
                putLong("${KEY_POINT_PREFIX}${index}_speed", point.speedKmh.toRawBits())
                putLong("${KEY_POINT_PREFIX}${index}_volume", point.volumeDb.toRawBits())
                remove("${KEY_POINT_PREFIX}${index}_low")
                remove("${KEY_POINT_PREFIX}${index}_mid")
                remove("${KEY_POINT_PREFIX}${index}_high")
            }
            // Remove any trailing legacy points, including their old EQ bands.
            for (index in curve.points.size until MAX_POINTS) {
                remove("${KEY_POINT_PREFIX}${index}_speed")
                remove("${KEY_POINT_PREFIX}${index}_volume")
                remove("${KEY_POINT_PREFIX}${index}_low")
                remove("${KEY_POINT_PREFIX}${index}_mid")
                remove("${KEY_POINT_PREFIX}${index}_high")
            }
        }
    }

    fun reset() {
        preferences.edit { clear() }
    }

    private fun loadCurve(): SpeedCompensationCurve? = runCatching {
        val count = preferences.getInt(KEY_POINT_COUNT, 0)
        if (count < SpeedCompensationCurve.MIN_POINTS || count > MAX_POINTS) return@runCatching null
        val points = (0 until count).map { index ->
            SpeedCurvePoint(
                speedKmh = readDouble(index, "speed"),
                volumeDb = readDouble(index, "volume"),
            )
        }
        SpeedCompensationCurve(points)
    }.getOrNull()

    private fun readDouble(index: Int, name: String): Double =
        Double.fromBits(preferences.getLong("${KEY_POINT_PREFIX}${index}_$name", 0L))

    private companion object {
        const val PREFERENCES_NAME = "diplay_speed_compensation"
        const val SCHEMA_VERSION = 2
        const val LEGACY_SCHEMA_VERSION = 1
        const val MAX_POINTS = 16
        const val KEY_SCHEMA = "schema_version"
        const val KEY_MASTER_ENABLED = "master_enabled"
        const val KEY_VOLUME_ENABLED = "volume_enabled"
        const val KEY_EQ_ENABLED = "eq_enabled"
        const val KEY_PRESET = "preset"
        const val KEY_POINT_COUNT = "curve_point_count"
        const val KEY_POINT_PREFIX = "curve_point_"
    }
}
