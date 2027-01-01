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
    private var capEst = prefs.getFloat("cap_est", 0f).toDouble()
    private var capN = prefs.getInt("cap_n", 0)

    fun read(): BatterySample {
        val intent: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else 0
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugType = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val plugged = plugType != 0
        var mv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        // EXTRA_TEMPERATURE is tenths of a degree Celsius.
        val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val tempC = if (tenths != Int.MIN_VALUE && tenths in 1..1500) tenths / 10.0 else Double.NaN

        var raw = manager?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0L
        if (raw == 0L || raw == Long.MIN_VALUE) raw = readSysfs("current_now") ?: 0L
        if (mv <= 0) mv = ((readSysfs("voltage_now") ?: 0L) / 1000).toInt() // sysfs is microvolts

        // Charge counter / level estimates the battery's actual capacity.
        val counter = manager?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: 0L
        if (counter > 0 && counter != Long.MIN_VALUE && pct in 10..95) {
            val x = counter / 1000.0 * 100.0 / pct
            if (x in 1000.0..40000.0) {
                capN = minOf(capN + 1, 300)
                capEst += (x - capEst) / capN
            }
        }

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
            // Plugged-in hold/full minutes belong to the session too (the taper/hold tail is
            // often the thermally interesting part), not just BATTERY_STATUS_CHARGING.
            charging = plugged && status != BatteryManager.BATTERY_STATUS_DISCHARGING,
            plugged = plugged,
            rawCurrent = raw,
            rawVolts = mv,
            chargeUah = counter.coerceAtLeast(0),
            tempC = tempC,
            plugType = plugType,
        )
    }

    /** Saves what was learned about the sign convention. */
    fun saveVotes() {
        prefs.edit().putInt("sign_std", votesStd).putInt("sign_inv", votesInv)
            .putFloat("cap_est", capEst.toFloat()).putInt("cap_n", capN).apply()
    }

    /** "standard" if the phone reports negative current while discharging, else "inverted". */
    fun signConvention(): String = if (votesInv > votesStd) "inverted (corrected)" else "standard"

    private fun readSysfs(name: String): Long? =
        runCatching { File("/sys/class/power_supply/battery/$name").readText().trim().toLong() }.getOrNull()
}
