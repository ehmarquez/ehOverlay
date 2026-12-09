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
    private var cpuZones: List<Zone>? = null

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

    /** What the CPU number is made of, e.g. "avg of 8 cpu zones". Empty when nothing is readable. */
    @Volatile
    var cpuSource: String = ""
        private set

    private var cpuEma = Float.NaN

    /**
     * Average of the per-core CPU thermal zones (cpu-0-0-usr, mtktscpu, ...), which is how most
     * hardware-info apps arrive at one "CPU" figure. Falls back to SoC-level zones, then nothing.
     */
    private fun readCpu(): Float {
        val zones = cpuZones ?: findCpuZones().also { cpuZones = it }
        val temps = zones.mapNotNull { z -> readZone(z.file).takeIf { !it.isNaN() } }
        if (temps.isEmpty()) return Float.NaN
        val avg = temps.sum() / temps.size
        // Light smoothing so a single noisy sample doesn't jump the display.
        cpuEma = if (cpuEma.isNaN()) avg else cpuEma + 0.5f * (avg - cpuEma)
        return cpuEma
    }

    private class Zone(val type: String, val file: File)

    private fun findCpuZones(): List<Zone> {
        val root = File("/sys/class/thermal")
        val dirs = root.listFiles { f -> f.name.startsWith("thermal_zone") } ?: return emptyList()
        val readable = dirs.sortedBy { it.name }.mapNotNull { dir ->
            val type = runCatching { File(dir, "type").readText().trim().lowercase() }.getOrNull()
                ?: return@mapNotNull null
            val temp = File(dir, "temp")
            if (readZone(temp).isNaN()) null else Zone(type, temp)
        }
        // Tier 1: individual CPU core / cluster sensors. "-step" zones are virtual throttling
        // zones and gpu/npu zones are not CPU.
        val cores = readable.filter { z ->
            CORE_REGEX.containsMatchIn(z.type) && !z.type.contains("step") && !z.type.contains("gpu")
        }
        if (cores.isNotEmpty()) {
            cpuSource = "avg of ${cores.size} cpu sensor${if (cores.size == 1) "" else "s"}"
            return cores
        }
        // Tier 2: SoC-level sensors.
        val soc = readable.filter { z -> SOC_KEYWORDS.any { z.type.contains(it) } && !z.type.contains("gpu") }
        if (soc.isNotEmpty()) {
            cpuSource = "avg of ${soc.size} soc sensor${if (soc.size == 1) "" else "s"}"
            return soc
        }
        return emptyList()
    }

    private fun readZone(f: File): Float {
        val raw = runCatching { f.readText().trim().toFloat() }.getOrNull() ?: return Float.NaN
        // Kernels report either millidegrees or degrees.
        val c = if (raw > 1000f || raw < -1000f) raw / 1000f else raw
        return if (c in 1f..150f) c else Float.NaN
    }

    companion object {
        private val CORE_REGEX = Regex("^(cpu|cpuss|mtktscpu|cpu_thermal|big|mid|little|apc|kryo|gold|silver|cluster)")
        private val SOC_KEYWORDS = listOf("soc", "tsens", "mtk", "ap_ntc", "ap-therm")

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
