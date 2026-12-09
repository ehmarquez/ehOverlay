package com.ehmarquez.ehoverlay

import java.io.File
import java.util.ArrayDeque

/** Rolling history, capped to the last [windowMs] (1 hour), that can be saved to and loaded from a file. */
class TempHistory(private val windowMs: Long = 60 * 60 * 1000L) {
    private val samples = ArrayDeque<TempSample>()

    @Synchronized
    fun add(s: TempSample) {
        samples.addLast(s)
        val cutoff = s.time - windowMs
        while (samples.isNotEmpty() && samples.first().time < cutoff) samples.removeFirst()
    }

    @Synchronized
    fun snapshot(): List<TempSample> = samples.toList()

    @Synchronized
    fun clear() = samples.clear()

    /** Writes the history to [f] (via a temp file, so a crash mid-write can't corrupt it). */
    @Synchronized
    fun save(f: File) {
        runCatching {
            val tmp = File(f.path + ".tmp")
            tmp.bufferedWriter().use { w ->
                for (s in samples) w.write("${s.time},${s.battery},${s.cpu},${s.skin},${s.thermalStatus}\n")
            }
            tmp.renameTo(f)
        }
    }

    /** Loads readings from the last hour out of [f]; older ones are dropped. */
    @Synchronized
    fun load(f: File, now: Long) {
        if (!f.exists()) return
        runCatching {
            f.forEachLine { line ->
                val p = line.split(",")
                if (p.size == 5) {
                    val t = p[0].toLong()
                    if (t >= now - windowMs && t <= now) {
                        samples.addLast(TempSample(t, p[1].toFloat(), p[2].toFloat(), p[3].toFloat(), p[4].toInt()))
                    }
                }
            }
        }
    }
}
