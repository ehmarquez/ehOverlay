package com.ehmarquez.ehoverlay

import java.io.File

/**
 * Process-wide store for battery power history: a minute-by-minute log for the last 24 hours and the
 * last 50 charging sessions. The overlay service writes to it; the Battery stats screen reads it.
 * Saved to a CSV file so it survives restarts.
 */
object BatteryStore {
    private const val LOG_MS = 24 * 60 * MINUTE_MS
    private const val RESUME_MS = 5 * MINUTE_MS

    private val log = ArrayList<PowerPoint>()
    private val bucket = MinuteBucket()
    private val tracker = SessionTracker()
    private var file: File? = null
    private var loaded = false

    /** Most recent raw reading, for the live card. */
    @Volatile
    var latest: BatterySample? = null
        private set

    @Synchronized
    fun init(dir: File, now: Long = System.currentTimeMillis()) {
        if (loaded) return
        loaded = true
        file = File(dir, "battery.csv")
        load(now)
    }

    @Synchronized
    fun record(s: BatterySample) {
        latest = s
        // Save on every committed minute so a kill loses at most the partial minute.
        bucket.add(s)?.let { commit(it); save() }
    }

    private fun commit(p: PowerPoint) {
        log.add(p)
        val cutoff = p.time - LOG_MS
        while (log.isNotEmpty() && log[0].time < cutoff) log.removeAt(0)
        tracker.onPoint(p)
    }

    /** The last 24 hours, one point per minute, including the minute in progress. */
    @Synchronized
    fun logSnapshot(): List<PowerPoint> {
        val cur = bucket.current()
        return if (cur != null && (log.isEmpty() || cur.time > log.last().time)) log + cur else ArrayList(log)
    }

    /** Charging sessions, newest first; the one in progress (if any) comes first. */
    @Synchronized
    fun sessions(): List<ChargeSession> {
        val out = ArrayList<ChargeSession>()
        tracker.active?.let { a ->
            val c = a.copy()
            bucket.current()?.let { cur -> if (cur.charging && cur.time > c.points.last().time) c.points.add(cur) }
            out.add(c)
        }
        for (s in tracker.finished) out.add(s.copy())
        return out
    }

    /** Names a session (e.g. "65W USB-C", "car") so chargers can be told apart later. */
    @Synchronized
    fun setLabel(start: Long, label: String) {
        val clean = label.trim().take(40)
        tracker.active?.takeIf { it.start == start }?.label = clean
        tracker.finished.firstOrNull { it.start == start }?.label = clean
        save()
    }

    /** Every session minute as CSV, for analysis outside the app. [scale] is the cell multiplier. */
    @Synchronized
    fun exportCsv(scale: Double): String {
        val sb = StringBuilder()
        sb.append("session_start_iso,label,plug,time_iso,level_pct,amps,volts,watts,peak_amps," +
            "battery_c,cpu_c,skin_c,cpu_max_c,skin_max_c,thermal_status\n")
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
        for (s in sessions().reversed()) {
            for (p in s.points) {
                val a = p.amps * scale
                sb.append(
                    "${fmt.format(java.util.Date(s.start))},\"${s.label.replace('"', ' ')}\"," +
                        "${p.plugLabel},${fmt.format(java.util.Date(p.time))},${p.level}," +
                        "$a,${p.volts},${a * p.volts},${p.peakAmps * scale}," +
                        "${p.tempC},${p.cpuC},${p.skinC},${p.cpuMaxC},${p.skinMaxC},${p.thermalStatus}\n"
                )
            }
        }
        return sb.toString()
    }

    fun isChargingSessionActive(): Boolean = synchronized(this) { tracker.active != null }

    /** Finishes the minute in progress and saves. Call when the service stops. */
    @Synchronized
    fun stop() {
        bucket.flush()?.let { commit(it) }
        // Stopping while still plugged in truncates the session; say so instead of
        // presenting the stop point as the unplug.
        val a = tracker.active
        if (a != null && latest?.plugged == true) {
            a.truncated = true
            tracker.finishActive()
        }
        save()
    }

    @Synchronized
    fun clear() {
        log.clear()
        bucket.reset()
        tracker.clear()
        save()
    }

    @Synchronized
    fun save() {
        val f = file ?: return
        runCatching {
            val tmp = File(f.path + ".tmp")
            tmp.bufferedWriter().use { w ->
                for (p in log) w.write(line("L", p))
                tracker.active?.let { writeSession(w, it, true) }
                for (s in tracker.finished) writeSession(w, s, false)
            }
            if (!tmp.renameTo(f)) {
                // Rename can fail across filesystems; fall back to a direct write.
                f.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    private fun writeSession(w: java.io.Writer, s: ChargeSession, active: Boolean) {
        // Label is last and comma-free (commas/newlines stripped on save).
        w.write("S,${if (active) 1 else 0},${if (s.truncated) 1 else 0},${s.label.replace(',', ' ').replace('\n', ' ')}\n")
        for (p in s.points) w.write(line("P", p))
    }

    private fun line(tag: String, p: PowerPoint) =
        "$tag,${p.time},${p.amps},${p.volts},${p.peakAmps},${p.level},${if (p.charging) 1 else 0}," +
            "${p.tempC},${p.cpuC},${p.skinC},${p.cpuMaxC},${p.skinMaxC},${p.thermalStatus},${p.plugType}\n"

    private fun parse(p: List<String>): PowerPoint? = runCatching {
        // Fields after tempC were added later; older lines simply lack them.
        PowerPoint(
            p[1].toLong(), p[2].toDouble(), p[3].toDouble(), p[4].toDouble(), p[5].toInt(), p[6] == "1",
            p.getOrNull(7)?.toDoubleOrNull() ?: Double.NaN,
            p.getOrNull(8)?.toDoubleOrNull() ?: Double.NaN,
            p.getOrNull(9)?.toDoubleOrNull() ?: Double.NaN,
            p.getOrNull(10)?.toDoubleOrNull() ?: Double.NaN,
            p.getOrNull(11)?.toDoubleOrNull() ?: Double.NaN,
            p.getOrNull(12)?.toIntOrNull() ?: -1,
            p.getOrNull(13)?.toIntOrNull() ?: 0,
        )
    }.getOrNull()

    private fun load(now: Long) {
        val f = file ?: return
        if (!f.exists()) return
        runCatching {
            // (active, truncated, label, points)
            val sessions = ArrayList<Array<Any>>()
            f.forEachLine { l ->
                val p = l.split(",")
                when (p[0]) {
                    "L" -> parse(p)?.let { if (it.time >= now - LOG_MS) log.add(it) }
                    "S" -> {
                        // Older lines: S,active,label. Newer: S,active,truncated,label.
                        val newer = p.size >= 4 && (p[2] == "0" || p[2] == "1")
                        sessions.add(
                            arrayOf(
                                p.getOrNull(1) == "1",
                                newer && p[2] == "1",
                                if (newer) p.getOrNull(3) ?: "" else p.getOrNull(2) ?: "",
                                ArrayList<PowerPoint>(),
                            )
                        )
                    }
                    "P" -> parse(p)?.let {
                        @Suppress("UNCHECKED_CAST")
                        (sessions.lastOrNull()?.get(3) as? ArrayList<PowerPoint>)?.add(it)
                    }
                }
            }
            for (entry in sessions) {
                val active = entry[0] as Boolean
                var truncated = entry[1] as Boolean
                val label = entry[2] as String
                @Suppress("UNCHECKED_CAST")
                val pts = entry[3] as ArrayList<PowerPoint>
                if (pts.isEmpty()) continue
                if (active && now - pts.last().time <= RESUME_MS) {
                    tracker.resume(ChargeSession(pts, label, truncated))
                } else {
                    // An active session that went stale was cut off by a kill/stop.
                    if (active) truncated = true
                    tracker.addFinished(ChargeSession(pts, label, truncated))
                }
            }
        }
    }
}
