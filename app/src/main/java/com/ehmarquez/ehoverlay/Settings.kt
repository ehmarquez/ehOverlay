package com.ehmarquez.ehoverlay

import android.content.Context
import android.content.SharedPreferences

/** The readings the overlay can show. */
enum class Sensor(
    val key: String,
    val label: String,
    val short: String,
    val accent: Int,
    val ringLo: Float,
    val ringHi: Float,
    val decimals: Int,
) {
    BATTERY("bat", "BATTERY", "BAT", Style.BATTERY, 20f, 50f, 1),
    CPU("cpu", "CPU", "CPU", Style.CPU, 30f, 90f, 0),
    SKIN("skin", "SURFACE", "SKN", Style.SKIN, 20f, 50f, 1);

    fun color(t: Float): Int = when (this) {
        BATTERY -> Style.batteryColor(t)
        CPU -> Style.cpuColor(t)
        SKIN -> Style.skinColor(t)
    }

    companion object {
        fun fromKey(k: String): Sensor? = values().firstOrNull { it.key == k }
    }
}

/** User settings, stored in SharedPreferences so the running overlay can react to changes. */
class Settings(context: Context) {
    val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    var pillItems: List<Sensor>
        get() = parse(prefs.getString("pill", null))
        set(v) = prefs.edit().putString("pill", v.joinToString(",") { it.key }).apply()

    var chartItems: List<Sensor>
        get() = parse(prefs.getString("chart", null))
        set(v) = prefs.edit().putString("chart", v.joinToString(",") { it.key }).apply()

    /** Minutes of history the chart shows (the app always keeps the last hour). */
    var windowMin: Int
        get() = prefs.getInt("window", 60).takeIf { it in WINDOWS } ?: 60
        set(v) = prefs.edit().putInt("window", v).apply()

    /** Pill size, percent of the original size. */
    var sizePct: Int
        get() = prefs.getInt("size", 100).coerceIn(SIZE_MIN, SIZE_MAX)
        set(v) = prefs.edit().putInt("size", v.coerceIn(SIZE_MIN, SIZE_MAX)).apply()

    /** Seconds between readings while the overlay is hidden. */
    var hiddenSec: Int
        get() = prefs.getInt("hidden_sec", 10).takeIf { it in INTERVALS } ?: 10
        set(v) = prefs.edit().putInt("hidden_sec", v).apply()

    /** Reverses the current sign if the phone's charging/using power labels come out backwards. */
    var flipSign: Boolean
        get() = prefs.getBoolean("flip_sign", false)
        set(v) = prefs.edit().putBoolean("flip_sign", v).apply()

    /** Start recording automatically when charging begins (and stop on unplug). */
    var autoStartCharging: Boolean
        get() = prefs.getBoolean("auto_start_charging", true)
        set(v) = prefs.edit().putBoolean("auto_start_charging", v).apply()

    /** Which temperature line the power chart shows: "battery", "cpu", "skin" or "off". */
    var tempSeries: String
        get() = prefs.getString("temp_series", null)
            ?: if (prefs.getBoolean("show_batt_temp", true)) "battery" else "off"
        set(v) = prefs.edit().putString("temp_series", v).apply()

    /** Thermal-zone name to use for surface temperature, or "auto". */
    var skinSensor: String
        get() = prefs.getString("skin_sensor", "auto") ?: "auto"
        set(v) = prefs.edit().putString("skin_sensor", v).apply()

    /** Multiplier for battery current on dual-cell phones that report only one cell. */
    var cellScale: Double
        get() = prefs.getFloat("cell_scale", 1f).toDouble().coerceIn(0.5, 4.0)
        set(v) = prefs.edit().putFloat("cell_scale", v.coerceIn(0.5, 4.0).toFloat()).apply()

    /** "auto", "x1", "x2" or "custom" (use [cellScale]). */
    var cellMode: String
        get() = prefs.getString("cell_mode", null)
            // Someone who set a multiplier in 1.4 keeps it.
            ?: if (prefs.contains("cell_scale") && cellScale != 1.0) "custom" else "auto"
        set(v) = prefs.edit().putString("cell_mode", v).apply()

    /** Running estimate of the battery's actual capacity (charge counter / level), 0 if unknown. */
    val capEstMah: Double get() = prefs.getFloat("cap_est", 0f).toDouble()

    /** Rated capacity in mAh typed by the user (0 = use the automatic value). */
    var ratedMah: Int
        get() = prefs.getInt("rated_mah", 0)
        set(v) = prefs.edit().putInt("rated_mah", v.coerceIn(0, 20000)).apply()

    private fun parse(s: String?): List<Sensor> {
        val l = s?.split(",")?.mapNotNull { Sensor.fromKey(it) }?.distinct()?.sortedBy { it.ordinal }
            ?.take(MAX_ITEMS)
        return if (l.isNullOrEmpty()) Sensor.values().toList() else l
    }

    companion object {
        private const val NAME = "settings"
        const val MAX_ITEMS = 3
        const val SIZE_MIN = 25
        const val SIZE_MAX = 125
        const val VISIBLE_MS = 2000L
        val WINDOWS = listOf(5, 15, 30, 60)
        val INTERVALS = listOf(2, 5, 10, 30)
    }
}
