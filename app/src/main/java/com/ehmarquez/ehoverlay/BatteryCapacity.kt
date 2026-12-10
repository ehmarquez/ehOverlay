package com.ehmarquez.ehoverlay

import android.content.Context
import java.io.File
import kotlin.math.roundToInt

/** Finds the battery's rated (design) capacity without the user typing it. */
object BatteryCapacity {
    class Rated(val mah: Int, val source: String)

    private var tried = false
    private var cached: Rated? = null

    /** The phone's design capacity from sysfs or Android's power profile; null if neither is readable. */
    @Synchronized
    fun auto(context: Context): Rated? {
        if (!tried) {
            tried = true
            cached = fromSysfs() ?: fromPowerProfile(context)
        }
        return cached
    }

    // Anything under 1500 mAh or over 20000 mAh is a placeholder, not a phone battery.
    private fun valid(mah: Double) = mah in 1500.0..20000.0

    private fun fromSysfs(): Rated? {
        for (path in listOf(
            "/sys/class/power_supply/battery/charge_full_design",
            "/sys/class/power_supply/bms/charge_full_design",
        )) {
            val raw = runCatching { File(path).readText().trim().toDouble() }.getOrNull() ?: continue
            val mah = if (raw > 100_000) raw / 1000 else raw // microamp-hours or milliamp-hours
            if (valid(mah)) return Rated(mah.roundToInt(), "auto: battery design capacity")
        }
        return null
    }

    /** `PowerProfile` is hidden from apps, so some Android versions refuse this; that is fine. */
    private fun fromPowerProfile(context: Context): Rated? = runCatching {
        val cls = Class.forName("com.android.internal.os.PowerProfile")
        val profile = cls.getConstructor(Context::class.java).newInstance(context)
        val mah = (cls.getMethod("getBatteryCapacity").invoke(profile) as Number).toDouble()
        if (valid(mah)) Rated(mah.roundToInt(), "auto: power profile") else null
    }.getOrNull()
}
