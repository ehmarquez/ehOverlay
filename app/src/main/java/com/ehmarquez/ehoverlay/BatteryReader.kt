package com.ehmarquez.ehoverlay

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.io.File
import kotlin.math.abs

/**
 * Reads battery current and voltage. Current comes from BatteryManager (falling back to sysfs),
 * and is normalised to amps with + meaning "charging the battery". Phones disagree on the units
 * (µA vs mA) and on the sign, so both are learned from the readings: the unit from the size of the
 * numbers, the sign from which way the current goes while unplugged (always discharging).
 */
class BatteryReader(private val context: Context, private val settings: Settings) {

    private val manager = context.getSystemService(BatteryManager::class.java)
    private val prefs = settings.prefs
    private var micro = prefs.getBoolean("unit_micro", false)
    private var votesStd = prefs.getInt("sign_std", 0)
    private var votesInv = prefs.getInt("sign_inv", 0)

    fun read(): BatterySample {
        val intent: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else 0
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = (intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        var mv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0

        var raw = manager?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0L
        if (raw == 0L || raw == Long.MIN_VALUE) raw = readSysfs("current_now") ?: 0L
        if (mv <= 0) mv = ((readSysfs("voltage_now") ?: 0L) / 1000).toInt() // sysfs is microvolts

        if (!micro && BatteryUnits.looksMicro(raw)) {
            micro = true
            prefs.edit().putBoolean("unit_micro", true).apply()
        }
        var amps = BatteryUnits.amps(raw, micro)

        // Unplugged means discharging, so the raw sign tells us the phone's convention.
        if (!plugged && abs(amps) > 0.05) {
            if (amps < 0) votesStd++ else votesInv++
            if (votesStd + votesInv > 2000) { votesStd /= 2; votesInv /= 2 }
        }
        if (votesInv > votesStd) amps = -amps
        if (settings.flipSign) amps = -amps

        return BatterySample(
            time = System.currentTimeMillis(),
            amps = amps,
            volts = BatteryUnits.volts(mv),
            level = pct,
            charging = plugged && status == BatteryManager.BATTERY_STATUS_CHARGING,
            plugged = plugged,
            rawCurrent = raw,
            rawVolts = mv,
        )
    }

    /** Saves what was learned about the sign convention. */
    fun saveVotes() {
        prefs.edit().putInt("sign_std", votesStd).putInt("sign_inv", votesInv).apply()
    }

    /** "standard" if the phone reports negative current while discharging, else "inverted". */
    fun signConvention(): String = if (votesInv > votesStd) "inverted (corrected)" else "standard"

    private fun readSysfs(name: String): Long? =
        runCatching { File("/sys/class/power_supply/battery/$name").readText().trim().toLong() }.getOrNull()
}
