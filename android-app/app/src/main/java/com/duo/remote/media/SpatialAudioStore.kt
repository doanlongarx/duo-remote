package com.duo.remote.media

import android.content.Context
import org.json.JSONObject

data class SpatialCalibrationResult(
    val measuredAtMs: Long = 0L,
    val stable: Boolean = false,
    val measuredRmsDb: Double = -120.0,
    val snrDb: Double = 0.0,
    val residualMs: Double = 0.0,
    val spreadMs: Double = 0.0,
    val reason: String? = null
)

data class SpatialSpeakerConfig(
    val deviceId: String,
    val xMeters: Double,
    val yMeters: Double,
    val manualTrimDb: Double = 0.0,
    val micGainOffsetDb: Double = 0.0,
    val micDelayOffsetMs: Double = 0.0,
    val lastCalibration: SpatialCalibrationResult? = null
)

data class SpatialAudioConfig(
    val schemaVersion: Int = 1,
    val mode: String = "auto", // "auto" | "manual"
    val attenuationK: Double = 0.7,
    val masterGainDb: Double = 0.0,
    val gridCellMeters: Double = 0.5,
    val stabilitySpreadThresholdMs: Double = 5.0,
    val selectedMicDeviceId: String = "default",
    val speakerCardTransparencyPct: Int = 50,
    val measureDistanceBySound: Boolean = false,
    val speakers: Map<String, SpatialSpeakerConfig> = emptyMap()
)

/**
 * Unified SharedPreferences persistence for DUO Spatial Audio layout & Host Mic Calibration.
 * Fault-tolerant: corrupt/missing JSON always falls back safely to defaults.
 */
object SpatialAudioStore {
    private const val PREFS_NAME = "duo_spatial_audio_prefs"
    private const val KEY_CONFIG = "duo_spatial_audio_config_v1"

    fun load(context: Context): SpatialAudioConfig {
        return try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_CONFIG, null) ?: return SpatialAudioConfig()
            fromJsonString(raw)
        } catch (_: Throwable) {
            SpatialAudioConfig()
        }
    }

    fun save(context: Context, config: SpatialAudioConfig): Boolean {
        return try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_CONFIG, toJsonString(config)).apply()
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun toJsonString(config: SpatialAudioConfig): String {
        val root = JSONObject()
        root.put("schemaVersion", 1)
        root.put("mode", if (config.mode == "manual") "manual" else "auto")
        root.put("attenuationK", config.attenuationK.coerceIn(0.5, 1.0))
        root.put("masterGainDb", config.masterGainDb.coerceIn(-12.0, 12.0))
        root.put("gridCellMeters", config.gridCellMeters.coerceIn(0.1, 2.0))
        root.put("stabilitySpreadThresholdMs", config.stabilitySpreadThresholdMs.coerceIn(1.0, 20.0))
        root.put("selectedMicDeviceId", config.selectedMicDeviceId.ifBlank { "default" })
        root.put("speakerCardTransparencyPct", config.speakerCardTransparencyPct.coerceIn(0, 100))
        root.put("measureDistanceBySound", config.measureDistanceBySound)

        val spObj = JSONObject()
        config.speakers.forEach { (id, sp) ->
            val o = JSONObject()
            o.put("deviceId", sp.deviceId.ifBlank { id })
            o.put("xMeters", sp.xMeters)
            o.put("yMeters", sp.yMeters)
            o.put("manualTrimDb", sp.manualTrimDb)
            o.put("micGainOffsetDb", sp.micGainOffsetDb)
            o.put("micDelayOffsetMs", sp.micDelayOffsetMs)
            sp.lastCalibration?.let { cal ->
                val c = JSONObject()
                c.put("measuredAtMs", cal.measuredAtMs)
                c.put("stable", cal.stable)
                c.put("measuredRmsDb", cal.measuredRmsDb)
                c.put("snrDb", cal.snrDb)
                c.put("residualMs", cal.residualMs)
                c.put("spreadMs", cal.spreadMs)
                if (!cal.reason.isNullOrBlank()) c.put("reason", cal.reason)
                o.put("lastCalibration", c)
            }
            spObj.put(id, o)
        }
        root.put("speakers", spObj)
        return root.toString()
    }

    fun fromJsonString(raw: String): SpatialAudioConfig {
        val root = JSONObject(raw)
        val spMap = LinkedHashMap<String, SpatialSpeakerConfig>()
        val spObj = root.optJSONObject("speakers")
        if (spObj != null) {
            val keys = spObj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val o = spObj.optJSONObject(id) ?: continue
                val calObj = o.optJSONObject("lastCalibration")
                val cal = if (calObj != null) {
                    SpatialCalibrationResult(
                        measuredAtMs = calObj.optLong("measuredAtMs", 0L),
                        stable = calObj.optBoolean("stable", false),
                        measuredRmsDb = calObj.optDouble("measuredRmsDb", -120.0),
                        snrDb = calObj.optDouble("snrDb", 0.0),
                        residualMs = calObj.optDouble("residualMs", 0.0),
                        spreadMs = calObj.optDouble("spreadMs", 0.0),
                        reason = calObj.optString("reason", "").ifBlank { null }
                    )
                } else null
                spMap[id] = SpatialSpeakerConfig(
                    deviceId = o.optString("deviceId", id),
                    xMeters = o.optDouble("xMeters", 0.0),
                    yMeters = o.optDouble("yMeters", 1.0),
                    manualTrimDb = o.optDouble("manualTrimDb", 0.0),
                    micGainOffsetDb = o.optDouble("micGainOffsetDb", 0.0),
                    micDelayOffsetMs = o.optDouble("micDelayOffsetMs", 0.0),
                    lastCalibration = cal
                )
            }
        }
        return SpatialAudioConfig(
            schemaVersion = 1,
            mode = if (root.optString("mode", "auto") == "manual") "manual" else "auto",
            attenuationK = root.optDouble("attenuationK", 0.7).coerceIn(0.5, 1.0),
            masterGainDb = root.optDouble("masterGainDb", 0.0).coerceIn(-12.0, 12.0),
            gridCellMeters = root.optDouble("gridCellMeters", 0.5).coerceIn(0.1, 2.0),
            stabilitySpreadThresholdMs = root.optDouble("stabilitySpreadThresholdMs", 5.0).coerceIn(1.0, 20.0),
            selectedMicDeviceId = root.optString("selectedMicDeviceId", "default").ifBlank { "default" },
            speakerCardTransparencyPct = root.optInt("speakerCardTransparencyPct", 50).coerceIn(0, 100),
            measureDistanceBySound = root.optBoolean("measureDistanceBySound", false),
            speakers = spMap
        )
    }
}
