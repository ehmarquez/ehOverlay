package com.ehmarquez.ehoverlay

import kotlin.math.abs
import kotlin.math.max

// Pure battery-power maths: no Android classes, so it can be unit-tested on a plain JVM.

const val MINUTE_MS = 60_000L

/** One raw reading. [amps] is signed: positive = charging the battery, negative = using it. */
data class BatterySample(
    val time: Long,
    val amps: Double,
    val volts: Double,
    val level: Int,
    val charging: Boolean,
    val plugged: Boolean,
    val rawCurrent: Long,
    val rawVolts: Int,
    val chargeUah: Long = 0,
    /** Battery temperature in °C, or NaN when the phone doesn't report it. */
    val tempC: Double = Double.NaN,
) {
    val watts: Double get() = amps * volts
}

/** One minute of readings, averaged. [peakAmps] is the reading with the largest magnitude. */
data class PowerPoint(
    val time: Long,
    val amps: Double,
    val volts: Double,
    val peakAmps: Double,
    val level: Int,
    val charging: Boolean,
    val tempC: Double = Double.NaN,
) {
    val watts: Double get() = amps * volts
    val peakWatts: Double get() = peakAmps * volts
}

/** A plug-in-to-unplug charging period, stored as one point per minute. */
class ChargeSession(val points: MutableList<PowerPoint>) {
    val start: Long get() = points.first().time
    val end: Long get() = points.last().time + MINUTE_MS
    val startLevel: Int get() = points.first().level
    val endLevel: Int get() = points.last().level
    fun copy() = ChargeSession(ArrayList(points))
}

/** Averages raw readings into one [PowerPoint] per clock minute. */
class MinuteBucket {
    private var start = -1L
    private var sumI = 0.0
    private var sumV = 0.0
    private var sumT = 0.0
    private var nT = 0
    private var n = 0
    private var peak = 0.0
    private var level = 0
    private var chargingN = 0

    /** Adds a reading; returns the finished previous minute when this one starts a new minute. */
    fun add(s: BatterySample): PowerPoint? {
        val b = s.time / MINUTE_MS * MINUTE_MS
        var done: PowerPoint? = null
        if (n > 0 && b != start) {
            done = current()
            reset()
        }
        if (n == 0) start = b
        sumI += s.amps
        sumV += s.volts
        if (!s.tempC.isNaN()) { sumT += s.tempC; nT++ }
        n++
        if (abs(s.amps) > abs(peak)) peak = s.amps
        level = s.level
        if (s.charging) chargingN++
        return done
    }

    /** The minute in progress, or null when empty. */
    fun current(): PowerPoint? =
        if (n == 0) null else PowerPoint(
            start, sumI / n, sumV / n, peak, level, chargingN * 2 > n,
            if (nT > 0) sumT / nT else Double.NaN,
        )

    fun flush(): PowerPoint? = current().also { reset() }

    fun reset() {
        start = -1L; sumI = 0.0; sumV = 0.0; sumT = 0.0; nT = 0; n = 0; peak = 0.0; level = 0; chargingN = 0
    }
}

/** Groups charging minutes into sessions; a short blip out of charging doesn't split one. */
class SessionTracker(private val maxSessions: Int = 10, private val graceMs: Long = 3 * MINUTE_MS) {
    var active: ChargeSession? = null
        private set

    /** Finished sessions, newest first. */
    val finished = ArrayList<ChargeSession>()
    private var lastChargingTime = 0L

    fun onPoint(p: PowerPoint) {
        val a = active
        if (p.charging) {
            if (a == null) active = ChargeSession(arrayListOf(p)) else a.points.add(p)
            lastChargingTime = p.time
        } else if (a != null && p.time - lastChargingTime > graceMs) {
            finishActive()
        }
    }

    fun finishActive() {
        val a = active ?: return
        active = null
        if (a.points.size >= 2) {
            finished.add(0, a)
            while (finished.size > maxSessions) finished.removeAt(finished.size - 1)
        }
    }

    fun resume(s: ChargeSession) {
        active = s
        lastChargingTime = s.points.last().time
    }

    /** Used when loading from disk, oldest last. */
    fun addFinished(s: ChargeSession) {
        if (finished.size < maxSessions) finished.add(s)
    }

    fun clear() {
        active = null
        finished.clear()
    }
}

class PowerStats(
    val start: Long,
    val end: Long,
    val startLevel: Int,
    val endLevel: Int,
    val chargeMin: Int,
    val dischargeMin: Int,
    val inWh: Double,
    val outWh: Double,
    val inMah: Double,
    val outMah: Double,
    val avgChargeW: Double,
    val avgChargeA: Double,
    val avgDischargeW: Double,
    val avgDischargeA: Double,
    val peakChargeW: Double,
    val peakChargeA: Double,
    val peakChargeAt: PowerPoint?,
    val peakDischargeW: Double,
    val peakDischargeA: Double,
    val peakDischargeAt: PowerPoint?,
    /** Battery temperature over the period; NaN when none was recorded. */
    val avgTempC: Double = Double.NaN,
    val maxTempC: Double = Double.NaN,
    val maxTempLevel: Int = 0,
)

class LevelBand(val from: Int, val to: Int, val minutes: Int, val avgW: Double, val avgA: Double)
class LevelAvg(
    val level: Int, val minutes: Int, val avgW: Double, val avgA: Double,
    val avgV: Double = 0.0, val avgT: Double = Double.NaN,
)

object PowerMath {
    /** Readings smaller than this (amps) count as idle, not charging or using power. */
    const val IDLE_A = 0.01

    /** Below this a battery sitting at its top level is holding, not charging. */
    const val HOLD_A = 0.5
    private const val HOURS_PER_POINT = MINUTE_MS / 3_600_000.0

    fun stats(points: List<PowerPoint>): PowerStats? {
        if (points.isEmpty()) return null
        var inWh = 0.0; var outWh = 0.0; var inMah = 0.0; var outMah = 0.0
        var chargeMin = 0; var dischargeMin = 0
        var sumCW = 0.0; var sumCA = 0.0; var sumDW = 0.0; var sumDA = 0.0
        var peakCW = 0.0; var peakCA = 0.0; var peakCAt: PowerPoint? = null
        var peakDW = 0.0; var peakDA = 0.0; var peakDAt: PowerPoint? = null
        for (p in points) {
            if (p.amps > IDLE_A) {
                inWh += p.watts * HOURS_PER_POINT
                inMah += p.amps * 1000 * HOURS_PER_POINT
                chargeMin++; sumCW += p.watts; sumCA += p.amps
                val pa = if (p.peakAmps > 0) p.peakAmps else p.amps
                if (pa * p.volts > peakCW) { peakCW = pa * p.volts; peakCA = pa; peakCAt = p }
            } else if (p.amps < -IDLE_A) {
                outWh += -p.watts * HOURS_PER_POINT
                outMah += -p.amps * 1000 * HOURS_PER_POINT
                dischargeMin++; sumDW += -p.watts; sumDA += -p.amps
                val pa = if (p.peakAmps < 0) -p.peakAmps else -p.amps
                if (pa * p.volts > peakDW) { peakDW = pa * p.volts; peakDA = pa; peakDAt = p }
            }
        }
        val temps = points.filter { !it.tempC.isNaN() }
        return PowerStats(
            start = points.first().time, end = points.last().time + MINUTE_MS,
            startLevel = points.first().level, endLevel = points.last().level,
            chargeMin = chargeMin, dischargeMin = dischargeMin,
            inWh = inWh, outWh = outWh, inMah = inMah, outMah = outMah,
            avgChargeW = if (chargeMin > 0) sumCW / chargeMin else 0.0,
            avgChargeA = if (chargeMin > 0) sumCA / chargeMin else 0.0,
            avgDischargeW = if (dischargeMin > 0) sumDW / dischargeMin else 0.0,
            avgDischargeA = if (dischargeMin > 0) sumDA / dischargeMin else 0.0,
            peakChargeW = peakCW, peakChargeA = peakCA, peakChargeAt = peakCAt,
            peakDischargeW = peakDW, peakDischargeA = peakDA, peakDischargeAt = peakDAt,
            avgTempC = temps.let { t -> if (t.isEmpty()) Double.NaN else t.map { it.tempC }.average() },
            maxTempC = temps.maxOfOrNull { it.tempC } ?: Double.NaN,
            maxTempLevel = temps.maxByOrNull { it.tempC }?.level ?: 0,
        )
    }

    /** Average power and current at each battery percentage. */
    fun levelCurve(points: List<PowerPoint>): List<LevelAvg> {
        // Drop trailing readings where the battery just sits at its final level (e.g. an 80% charge limit),
        // so the hold does not drag that level's average down.
        var end = points.size
        val topLevel = points.maxOfOrNull { it.level } ?: 0
        while (end > 1 && points[end - 1].level == topLevel && abs(points[end - 1].amps) < HOLD_A &&
            points[end - 2].level == topLevel
        ) end--
        return points.subList(0, end).groupBy { it.level }.toSortedMap().map { (lvl, ps) ->
            LevelAvg(
                lvl, ps.size, ps.sumOf { it.watts } / ps.size, ps.sumOf { it.amps } / ps.size,
                ps.sumOf { it.volts } / ps.size,
                ps.filter { !it.tempC.isNaN() }.let { t -> if (t.isEmpty()) Double.NaN else t.map { it.tempC }.average() },
            )
        }
    }

    /**
     * Average power and current in each [step]% band from [lo] to [hi]. A band runs from the first
     * reading at or above its lower edge to the first reading at or above its upper edge, so time spent
     * sitting at a full-charge limit (e.g. 80%) after the band is done is not counted in it.
     */
    fun bands(points: List<PowerPoint>, lo: Int = 20, hi: Int = 80, step: Int = 10): List<LevelBand> {
        val out = ArrayList<LevelBand>()
        var b = lo
        while (b < hi) {
            val top = b + step
            val enterIdx = points.indexOfFirst { it.level >= b }
            if (enterIdx >= 0) {
                val exitIdx = (enterIdx until points.size).firstOrNull { points[it].level >= top } ?: -1
                val ps = points.subList(enterIdx, if (exitIdx >= 0) exitIdx else points.size)
                if (ps.isNotEmpty()) {
                    val minutes = if (exitIdx >= 0) {
                        max(1L, (points[exitIdx].time - points[enterIdx].time) / MINUTE_MS).toInt()
                    } else ps.size
                    out.add(LevelBand(b, top, minutes, ps.sumOf { it.watts } / ps.size, ps.sumOf { it.amps } / ps.size))
                }
            }
            b = top
        }
        return out
    }

    /** Measured vs expected charge for a session; null unless it covers at least 10% of charge. */
    fun sessionCheck(points: List<PowerPoint>, ratedMah: Int): SessionCheck? {
        val st = stats(points) ?: return null
        val gain = st.endLevel - st.startLevel
        if (gain < 10 || st.inMah <= 0 || ratedMah <= 0) return null
        val expected = gain / 100.0 * ratedMah
        return SessionCheck(expected / st.inMah, gain, st.inMah, expected)
    }

    /** Minutes the battery took to go from [from]% to [to]%, or null if the points don't cover both. */
    fun minutesBetween(points: List<PowerPoint>, from: Int = 20, to: Int = 80): Long? {
        val a = points.firstOrNull { it.level >= from } ?: return null
        if (points.first().level > from) return null
        val b = points.firstOrNull { it.time >= a.time && it.level >= to } ?: return null
        return max(1L, (b.time - a.time) / MINUTE_MS)
    }
}

/** Converts raw values from the phone into amps and volts. */
object BatteryUnits {
    /** A raw current this large can only be microamps. */
    fun looksMicro(raw: Long): Boolean = abs(raw) >= 100_000

    /**
     * Phones report current as microamps or milliamps. Once microamps has been seen ([micro]) it
     * sticks; before that, a milliamp reading above 20 A is implausible, so it must be microamps.
     */
    fun amps(raw: Long, micro: Boolean): Double {
        if (micro) return raw / 1e6
        val a = raw / 1e3
        return if (abs(a) > 20) raw / 1e6 else a
    }

    /** `EXTRA_VOLTAGE` is millivolts, but a few phones report volts. */
    fun volts(raw: Int): Double = if (raw > 100) raw / 1000.0 else raw.toDouble()
}

/** What a charging session says about how much of the real current the phone reports. */
class SessionCheck(val ratio: Double, val gainPct: Int, val measuredMah: Double, val expectedMah: Double)

/** The dual-cell verdict. [scale] is only applied when [strong]; [suggested] is a weaker hint. */
class CellDecision(val scale: Double, val reason: String, val strong: Boolean, val suggested: Double?)

object CellDetector {
    /**
     * Decides the current multiplier for a dual-cell phone from the evidence available:
     * pack voltage (series cells report the full current), a charging session compared with the
     * rated capacity (most reliable), and the charge counter compared with the rated capacity.
     */
    fun decide(volts: Double, ratedMah: Int?, estMah: Double?, session: SessionCheck?): CellDecision {
        if (volts >= 6.0) {
            return CellDecision(
                1.0, "The phone reports ${f1(volts)} V, which means the cells are in series, so the current is already the full current.",
                true, null,
            )
        }
        if (session != null) {
            val r = session.ratio
            return when {
                r in 0.7..1.4 -> CellDecision(
                    1.0, "A ${session.gainPct}% charge matched the rated capacity (ratio ${f2(r)}), so the phone reports the full current.",
                    true, null,
                )
                r in 1.6..2.6 -> CellDecision(
                    2.0, "A ${session.gainPct}% charge measured about half the expected charge (ratio ${f2(r)}), so the phone reports one of two cells.",
                    true, null,
                )
                else -> CellDecision(
                    1.0, "A ${session.gainPct}% charge gave an unclear ratio (${f2(r)}). Set the multiplier by hand if the numbers look wrong.",
                    false, null,
                )
            }
        }
        if (ratedMah != null && estMah != null && estMah > 0) {
            val r = ratedMah / estMah
            if (r in 1.7..2.4) {
                return CellDecision(
                    1.0, "The charge counter reads about half the rated capacity, which suggests the phone reports one of two cells. " +
                        "Charge at least 10% with the overlay running to confirm.",
                    false, 2.0,
                )
            }
        }
        return CellDecision(
            1.0,
            if (ratedMah == null) "Enter the rated capacity so a charge can be checked against it."
            else "Not enough data yet. Charge at least 10% with the overlay running.",
            false, null,
        )
    }

    private fun f1(v: Double) = String.format(java.util.Locale.US, "%.1f", v)
    private fun f2(v: Double) = String.format(java.util.Locale.US, "%.2f", v)
}
