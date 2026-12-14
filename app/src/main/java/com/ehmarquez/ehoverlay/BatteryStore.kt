package com.ehmarquez.ehoverlay

import java.io.File

/**
 * Process-wide store for battery power history: a minute-by-minute log for the last 24 hours and the
 * last 10 charging sessions. The overlay service writes to it; the Battery stats screen reads it.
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
        bucket.add(s)?.let { commit(it) }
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

    fun isChargingSessionActive(): Boolean = synchronized(this) { tracker.active != null }

    /** Finishes the minute in progress and saves. Call when the service stops. */
    @Synchronized
    fun stop() {
        bucket.flush()?.let { commit(it) }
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
            tmp.renameTo(f)
        }
    }

    private fun writeSession(w: java.io.Writer, s: ChargeSession, active: Boolean) {
        w.write("S,${if (active) 1 else 0}\n")
        for (p in s.points) w.write(line("P", p))
    }

    private fun line(tag: String, p: PowerPoint) =
        "$tag,${p.time},${p.amps},${p.volts},${p.peakAmps},${p.level},${if (p.charging) 1 else 0},${p.tempC}\n"

    private fun parse(p: List<String>): PowerPoint? = runCatching {
        PowerPoint(p[1].toLong(), p[2].toDouble(), p[3].toDouble(), p[4].toDouble(), p[5].toInt(), p[6] == "1",
            p.getOrNull(7)?.toDoubleOrNull() ?: Double.NaN)
    }.getOrNull()

    private fun load(now: Long) {
        val f = file ?: return
        if (!f.exists()) return
        runCatching {
            val sessions = ArrayList<Pair<Boolean, ArrayList<PowerPoint>>>()
            f.forEachLine { l ->
                val p = l.split(",")
                when (p[0]) {
                    "L" -> parse(p)?.let { if (it.time >= now - LOG_MS) log.add(it) }
                    "S" -> sessions.add((p.getOrNull(1) == "1") to ArrayList())
                    "P" -> parse(p)?.let { sessions.lastOrNull()?.second?.add(it) }
                }
            }
            for ((active, pts) in sessions) {
                if (active && pts.isNotEmpty() && now - pts.last().time <= RESUME_MS) {
                    tracker.resume(ChargeSession(pts))
                } else if (pts.size >= 2) {
                    tracker.addFinished(ChargeSession(pts))
                }
            }
        }
    }
}
