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
    val skin: Float,
    val thermalStatus: Int,
    /** Unsmoothed CPU temperature, for recording (the smoothed [cpu] is for display). */
    val cpuRaw: Float = Float.NaN,
) {
    fun value(s: Sensor): Float = when (s) {
        Sensor.BATTERY -> battery
        Sensor.CPU -> cpu
        Sensor.SKIN -> skin
    }
}

private class Zone(val type: String, val file: File)

/**
 * Reads phone temperatures.
 *
 * Battery temperature always works (BatteryManager). CPU and surface (skin) temperatures come from
 * /sys/class/thermal, which many phones expose read-only to apps but some lock down with SELinux;
 * when nothing is readable the value is NaN and the UI hides it. Android's own skin-temperature API
 * is restricted to system apps, so surface temperature uses the phone's skin-type thermal sensors.
 * The system thermal status (API 29+) is a coarse "how hot is the phone" level from Android itself.
 */
class TempReader(private val context: Context, private val settings: Settings = Settings(context)) {

    private val powerManager = context.getSystemService(PowerManager::class.java)
    private var cpuZones: List<Zone>? = null
    private var skinZones: List<Zone>? = null
    private var skinChoice = ""

    /** What the CPU number is made of, e.g. "avg of 8 cpu sensors". Empty when nothing is readable. */
    var cpuSource: String = ""
        private set

    /** Name of the sensor(s) behind the surface temperature, e.g. "skin-therm". */
    var skinSource: String = ""
        private set

    private var cpuEma = Float.NaN

    fun read(): TempSample {
        val raw = readCpuRaw()
        return TempSample(
            time = System.currentTimeMillis(),
            battery = readBattery(),
            cpu = smoothCpu(raw),
            skin = readSkin(),
            thermalStatus = readThermalStatus(),
            cpuRaw = raw,
        )
    }

    fun skinAvailable(): Boolean = skinZones().isNotEmpty()

    private fun readBattery(): Float {
        val intent: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        return if (tenths == Int.MIN_VALUE) Float.NaN else tenths / 10f
    }

    private fun readThermalStatus(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) powerManager?.currentThermalStatus ?: -1 else -1

    private fun cpuZones(): List<Zone> = cpuZones ?: findCpuZones().also { cpuZones = it }

    private fun skinZones(): List<Zone> {
        val choice = settings.skinSensor
        val cached = skinZones
        if (cached != null && choice == skinChoice) return cached
        skinChoice = choice
        return findSkinZones(choice).also { skinZones = it }
    }

    /**
     * Average of the per-core CPU thermal zones (cpu-0-0-usr, mtktscpu, ...), which is how most
     * hardware-info apps arrive at one "CPU" figure. Falls back to SoC-level zones, then nothing.
     */
    private fun readCpuRaw(): Float {
        val temps = cpuZones().mapNotNull { z -> readZone(z.file).takeIf { !it.isNaN() } }
        return if (temps.isEmpty()) Float.NaN else temps.sum() / temps.size
    }

    private fun smoothCpu(raw: Float): Float {
        if (raw.isNaN()) return Float.NaN
        // Light smoothing so a single noisy sample doesn't jump the display. Recording
        // uses the raw value: smoothing would shift temp-vs-power timing.
        cpuEma = if (cpuEma.isNaN()) raw else cpuEma + 0.5f * (raw - cpuEma)
        return cpuEma
    }

    private fun readSkin(): Float {
        val temps = skinZones().mapNotNull { z -> readZone(z.file).takeIf { !it.isNaN() } }
        return if (temps.isEmpty()) Float.NaN else temps.sum() / temps.size
    }

    private fun findCpuZones(): List<Zone> {
        val readable = readableZones()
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

    /**
     * Surface sensor: the one you picked, else the best available match for the outside of the
     * phone: real skin sensors, then shell/back/case/frame sensors, then board sensors
     * (quiet-therm, xo-therm), which sit near the chip and read hot.
     */
    private fun findSkinZones(choice: String): List<Zone> {
        val readable = readableZones()
        if (choice != "auto") {
            val m = readable.filter { it.type == choice }
            if (m.isNotEmpty()) {
                skinSource = "$choice (selected)"
                return m
            }
        }
        val groups = listOf(
            readable.filter { it.type in SKIN_NAMES },
            readable.filter { z -> SHELL_WORDS.any { z.type.contains(it) } },
            readable.filter { it.type == "quiet-therm" },
            readable.filter { it.type == "xo-therm" },
        )
        for ((i, g) in groups.withIndex()) {
            if (g.isEmpty()) continue
            val name = g.map { it.type }.distinct().take(2).joinToString("+")
            skinSource = if (i >= 2) "$name (chip sensor, reads hot)" else name
            return g
        }
        skinSource = ""
        return emptyList()
    }

    private fun readableZones(): List<Zone> {
        val dirs = File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") }
            ?: return emptyList()
        return dirs.sortedBy { it.name }.mapNotNull { dir ->
            val type = runCatching { File(dir, "type").readText().trim().lowercase() }.getOrNull()
                ?: return@mapNotNull null
            val temp = File(dir, "temp")
            if (readZone(temp).isNaN()) null else Zone(type, temp)
        }
    }

    companion object {
        private val CORE_REGEX =
            Regex("^(cpu|cpuss|mtktscpu|cpu_thermal|big|mid|little|apc|kryo|gold|silver|cluster)")
        private val SOC_KEYWORDS = listOf("soc", "tsens", "mtk", "ap_ntc", "ap-therm")
        private val SKIN_NAMES = setOf("skin-therm", "skin_therm", "skin", "skin_temp", "sys-therm-skin")
        private val SHELL_WORDS = listOf("skin", "shell", "case-", "back_temp", "frame")

        /** Every thermal zone this app can read, as (sensor name, °C). Used by the settings screen. */
        fun listZones(): List<Pair<String, Float>> {
            val dirs = File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") }
                ?: return emptyList()
            return dirs.sortedBy { it.name }.mapNotNull { dir ->
                val type = runCatching { File(dir, "type").readText().trim() }.getOrNull()
                    ?: return@mapNotNull null
                val t = readZone(File(dir, "temp"))
                if (t.isNaN()) null else type to t
            }
        }

        private fun readZone(f: File): Float {
            val raw = runCatching { f.readText().trim().toFloat() }.getOrNull() ?: return Float.NaN
            // Kernels report either millidegrees or degrees.
            val c = if (raw > 1000f || raw < -1000f) raw / 1000f else raw
            return if (c in 1f..150f) c else Float.NaN
        }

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
