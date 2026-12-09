package com.ehmarquez.ehoverlay

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import java.io.File

/** One reading of every sensor we can see without root. Temps are in °C, NaN when unavailable. */
data class TempSample(
    val time: Long,
    val battery: Float,
    val cpu: Float,
    val thermalStatus: Int,
)

/**
 * Reads phone temperatures.
 *
 * Battery temperature always works (BatteryManager). CPU/SoC temperature comes from
 * /sys/class/thermal, which many phones expose read-only to apps but some lock down with
 * SELinux; when nothing is readable the CPU value is NaN and the UI hides it.
 * The system thermal status (API 29+) is a coarse "how hot is the phone" level from Android itself.
 */
class TempReader(private val context: Context) {

    private val powerManager = context.getSystemService(PowerManager::class.java)
    private var cpuZones: List<File>? = null

    fun read(): TempSample = TempSample(
        time = System.currentTimeMillis(),
        battery = readBattery(),
        cpu = readCpu(),
        thermalStatus = readThermalStatus(),
    )

    private fun readBattery(): Float {
        val intent: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        return if (tenths == Int.MIN_VALUE) Float.NaN else tenths / 10f
    }

    private fun readThermalStatus(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) powerManager?.currentThermalStatus ?: -1 else -1

    /** Hottest readable CPU/SoC thermal zone. */
    private fun readCpu(): Float {
        val zones = cpuZones ?: findCpuZones().also { cpuZones = it }
        var max = Float.NaN
        for (f in zones) {
            val t = readZone(f)
            if (!t.isNaN() && (max.isNaN() || t > max)) max = t
        }
        return max
    }

    private fun findCpuZones(): List<File> {
        val root = File("/sys/class/thermal")
        val dirs = root.listFiles { f -> f.name.startsWith("thermal_zone") } ?: return emptyList()
        val readable = dirs.mapNotNull { dir ->
            val type = runCatching { File(dir, "type").readText().trim().lowercase() }.getOrNull()
                ?: return@mapNotNull null
            val temp = File(dir, "temp")
            if (readZone(temp).isNaN()) null else type to temp
        }
        val cpuLike = readable.filter { (type, _) -> CPU_KEYWORDS.any { type.contains(it) } }
        return cpuLike.map { it.second }
    }

    private fun readZone(f: File): Float {
        val raw = runCatching { f.readText().trim().toFloat() }.getOrNull() ?: return Float.NaN
        // Kernels report either millidegrees or degrees.
        val c = if (raw > 1000f || raw < -1000f) raw / 1000f else raw
        return if (c in 1f..150f) c else Float.NaN
    }

    companion object {
        private val CPU_KEYWORDS = listOf("cpu", "soc", "tsens", "mtktscpu", "cluster", "big", "little", "apc", "kryo", "gold", "silver")

        fun thermalLabel(status: Int): String = when (status) {
            0 -> "Cool"
            1 -> "Light"
            2 -> "Warm"
            3 -> "Hot"
            4 -> "Critical"
            5 -> "Emergency"
            6 -> "Shutdown"
            else -> ""
        }
    }
}
