package com.ehmarquez.ehoverlay

import android.app.Activity
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Battery stats: charging speed and power use in watts and amps. Pick a charging session (e.g. right
 * after unplugging) or a time range (e.g. after a gaming stretch) to see a chart and totals.
 */
class BatteryScreen(private val activity: Activity) : ContextWrapper(activity) {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var settings: Settings
    private lateinit var reader: BatteryReader

    private lateinit var liveText: TextView
    private lateinit var rangeRow: LinearLayout
    private lateinit var sessionBox: LinearLayout
    private lateinit var modeRow: LinearLayout
    private lateinit var chart: PowerChartView
    private lateinit var statsBox: LinearLayout
    private lateinit var diagText: TextView
    private lateinit var cellField: EditText
    private lateinit var capField: EditText
    private lateinit var checkText: TextView
    private lateinit var cellModeRow: LinearLayout
    private lateinit var cellInfo: TextView
    private lateinit var customRow: LinearLayout
    private lateinit var capInfo: TextView
    private lateinit var labelField: EditText
    private lateinit var labelRow: LinearLayout
    private var scaleNow = 1.0

    // Selection: a time range in minutes, or a charging session identified by its start time.
    private var rangeMin = 60
    private var sessionStart = -1L
    private var xByLevel = false
    private var sessionsOpen = false
    private var initialised = false

    private val refresh = object : Runnable {
        override fun run() {
            if (!chart.touching) render()
            handler.postDelayed(this, 3000)
        }
    }

    private fun dp(v: Float) = Style.dp(this, v).toInt()

    /** Builds the screen's view; call once, then forward [onResume] and [onPause]. */
    fun build(): View {
        settings = Settings(this)
        reader = BatteryReader(this, settings)
        BatteryStore.init(filesDir)

        liveText = text("", 15f, Style.TEXT)
        rangeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        sessionBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        chart = PowerChartView(this)
        statsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        diagText = text("", 12f, Style.TEXT_DIM)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(24f), dp(20f), dp(32f))
            addView(TextView(this@BatteryScreen).apply {
                text = "Battery stats"
                typeface = Style.BOLD
                setTextColor(Style.TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            })
            addView(
                text(
                    "Power going into (+) or out of the battery, from its voltage and current. " +
                        "Recorded while recording is running, hidden or not. With auto-start on, plugging in starts it.", 12f, Style.TEXT_DIM,
                ),
                lp(top = 4f),
            )
            addView(liveText, lp(top = 14f))

            addView(label("Time range"), lp(top = 18f))
            addView(HorizontalScrollView(this@BatteryScreen).apply {
                isHorizontalScrollBarEnabled = false
                addView(rangeRow)
            }, lp(top = 6f))
            addView(label("Charging sessions (last 50 kept)"), lp(top = 16f))
            addView(sessionBox, lp(top = 6f))

            addView(HorizontalScrollView(this@BatteryScreen).apply {
                isHorizontalScrollBarEnabled = false
                addView(modeRow)
            }, lp(top = 16f))
            addView(chart, lp(top = 8f))
            addView(text("Drag on the chart to inspect a minute.", 11f, Style.TEXT_DIM), lp(top = 2f))
            addView(statsBox, lp(top = 8f))
            labelField = EditText(this@BatteryScreen).apply {
                hint = "Name this charger/session (e.g. 65W USB-C)"
                setTextColor(Style.TEXT)
                setHintTextColor(Style.TEXT_DIM)
                setSingleLine()
            }
            labelRow = fieldRow("Session name", labelField, "Save") {
                if (sessionStart >= 0) BatteryStore.setLabel(sessionStart, labelField.text.toString())
                render()
            }
            addView(labelRow, lp(top = 12f))
            addView(
                button("Export sessions as CSV") { exportCsv() },
                lp(top = 12f, height = 48f),
            )

            addView(
                button("Clear battery stats") {
                    BatteryStore.clear()
                    sessionStart = -1L
                    rangeMin = 60
                    render()
                },
                lp(top = 24f, height = 48f),
            )
            addView(label("Battery cells"), lp(top = 24f))
            addView(
                text(
                    "Dual-cell phones often report the current of only one cell, so amps and watts come out low. " +
                        "The multiplier scales amps and watts everywhere on this screen, including past sessions.",
                    12f, Style.TEXT_DIM,
                ),
                lp(top = 4f),
            )
            cellModeRow = LinearLayout(this@BatteryScreen).apply { orientation = LinearLayout.HORIZONTAL }
            addView(cellModeRow, lp(top = 8f))
            cellInfo = text("", 12f, Style.TEXT_DIM)
            addView(cellInfo, lp(top = 6f))
            cellField = numberField(fmtK(settings.cellScale), "1.0")
            customRow = fieldRow("Custom multiplier ×", cellField, "Apply") {
                cellField.text.toString().toDoubleOrNull()?.let { settings.cellScale = it }
                cellField.setText(fmtK(settings.cellScale))
                render()
            }
            addView(customRow, lp(top = 8f))

            addView(label("Rated capacity"), lp(top = 16f))
            capInfo = text("", 12f, Style.TEXT_DIM)
            addView(capInfo, lp(top = 4f))
            capField = numberField(if (settings.ratedMah > 0) settings.ratedMah.toString() else "", "auto", decimal = false)
            addView(
                fieldRow("Your value (mAh)", capField, "Save") {
                    settings.ratedMah = capField.text.toString().toIntOrNull() ?: 0
                    render()
                },
                lp(top = 8f),
            )
            addView(LinearLayout(this@BatteryScreen).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(chip("Use automatic value", false) {
                    settings.ratedMah = 0
                    capField.setText("")
                    render()
                })
            }, lp(top = 8f))
            checkText = text("", 12f, Style.TEXT_DIM)
            addView(checkText, lp(top = 10f))

            addView(label("Diagnostics"), lp(top = 24f))
            addView(CheckBox(this@BatteryScreen).apply {
                text = "Flip current sign (use if charging shows as using power)"
                setTextColor(Style.TEXT)
                buttonTintList = ColorStateList.valueOf(Style.BATTERY)
                isChecked = settings.flipSign
                setOnCheckedChangeListener { _, checked -> settings.flipSign = checked }
            }, lp(top = 4f))
            addView(diagText, lp(top = 4f))
        }
        return ScrollView(this).apply { addView(content) }
    }

    fun onResume() {
        if (!initialised) {
            initialised = true
            chooseDefault()
        }
        handler.post(refresh)
    }

    fun onPause() {
        handler.removeCallbacks(refresh)
    }

    /** Opens on what you most likely want: the session charging now, one that just ended, else the last hour. */
    private fun chooseDefault() {
        val sessions = BatteryStore.sessions()
        val now = System.currentTimeMillis()
        val s = sessions.firstOrNull()
        if (s != null && (BatteryStore.isChargingSessionActive() || now - s.end < 30 * MINUTE_MS)) {
            sessionStart = s.start
        }
    }

    // ---- rendering --------------------------------------------------------------------------

    private fun render() {
        val now = System.currentTimeMillis()
        val log = BatteryStore.logSnapshot()
        val sessions = BatteryStore.sessions()
        val rated = ratedInfo()
        val decision = decide(sessions, rated)
        scaleNow = when (settings.cellMode) {
            "x1" -> 1.0
            "x2" -> 2.0
            "custom" -> settings.cellScale
            else -> decision.scale
        }
        renderLive(now)
        renderRanges()
        renderSessions(sessions)

        val session = sessions.firstOrNull { it.start == sessionStart }
        if (sessionStart >= 0 && session == null) sessionStart = -1L // it was cleared
        val raw: List<PowerPoint>
        val domain: Pair<Long, Long>
        if (session != null) {
            raw = session.points
            domain = session.start to max(session.end, session.start + 2 * MINUTE_MS)
        } else {
            val from = now - rangeMin * MINUTE_MS
            raw = log.filter { it.time >= from - MINUTE_MS }
            domain = from to now
        }
        labelRow.visibility = if (session != null) View.VISIBLE else View.GONE
        if (session != null && labelField.tag != session.start) {
            labelField.tag = session.start
            labelField.setText(session.label)
        }
        val points = scaled(raw)
        renderModeRow(session != null)
        renderChart(points, domain, session != null && xByLevel)
        renderStats(points, session != null)
        renderCells(decision, rated)
        renderCheck(if (session != null) session.points else null, rated)
        renderDiag()
    }

    private fun renderLive(now: Long) {
        val s = BatteryStore.latest
        if (s == null || now - s.time > 20_000) {
            liveText.text = if (settings.autoStartCharging) "Not recording. Plug in to auto-start, or start recording on the Overlay tab." else "Not recording — sessions will be missed. Start recording on the Overlay tab, or enable auto-start there."
            liveText.setTextColor(Style.TEXT_DIM)
            return
        }
        val k = scaleNow
        val amps = s.amps * k
        val w = amps * s.volts
        val what = when {
            s.amps > PowerMath.IDLE_A -> "Charging"
            s.amps < -PowerMath.IDLE_A -> "Using"
            else -> "Idle"
        }
        liveText.setTextColor(if (s.amps > PowerMath.IDLE_A) Style.COOL else Style.TEXT)
        liveText.text = "$what  ${fmt(abs(w))} W  ·  ${fmt(abs(amps), 2)} A  ·  ${fmt(s.volts, 2)} V  ·  ${s.level}%" +
            tempPart(s.tempC)
    }

    private fun renderRanges() {
        rangeRow.removeAllViews()
        for ((label, min) in listOf("15m" to 15, "1h" to 60, "3h" to 180, "6h" to 360, "24h" to 1440)) {
            rangeRow.addView(chip(label, sessionStart < 0 && rangeMin == min) {
                sessionStart = -1L
                rangeMin = min
                render()
            })
        }
    }

    private fun rangeLabel(): String = when {
        rangeMin >= 1440 -> "24 hours"
        rangeMin >= 60 -> "${rangeMin / 60} hour${if (rangeMin >= 120) "s" else ""}"
        else -> "$rangeMin minutes"
    }

    private fun renderSessions(sessions: List<ChargeSession>) {
        sessionBox.removeAllViews()
        if (sessions.isEmpty()) {
            sessionBox.addView(text("None yet. Plug in with auto-start on (Overlay tab) and the session records itself.", 12f, Style.TEXT_DIM))
            return
        }
        fun rowText(s: ChargeSession): String? {
            val st = PowerMath.stats(scaled(s.points)) ?: return null
            val active = BatteryStore.isChargingSessionActive() && s === sessions.first()
            val head = if (active) "Charging now" else dateFmt().format(Date(s.start))
            val tag = listOf(
                s.label, s.plugLabel,
                if (s.truncated) "partial" else "",
                if (s.points.size < 2) "short" else "",
            ).filter { it.isNotEmpty() }.joinToString(" · ")
            return "$head  ·  ${s.startLevel}% → ${s.endLevel}%  ·  ${dur(s.end - s.start)}" +
                (if (tag.isNotEmpty()) "  ·  $tag" else "") + "\n" +
                "peak ${fmt(st.peakChargeW)} W / ${fmt(st.peakChargeA, 1)} A  ·  avg ${fmt(st.avgChargeW)} W" +
                "  ·  +${fmt(st.inWh, 1)} Wh" +
                (if (!st.maxTempC.isNaN()) "  ·  batt peak ${fmt(st.maxTempC)}°C" else "")
        }
        fun rowView(label: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
            text = label
            setTextColor(Style.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            background = rounded(color, 12f)
            setOnClickListener { onClick() }
        }

        // Collapsed: one row for the selected session (or a hint when a time range is shown).
        val chosen = sessions.firstOrNull { it.start == sessionStart }
        val arrow = if (sessionsOpen) "▴" else "▾"
        val headLabel = (chosen?.let { rowText(it) } ?: "Showing the last ${rangeLabel()}\nTap to pick a charging session") +
            "   $arrow"
        sessionBox.addView(
            rowView(headLabel, if (chosen != null) SELECTED else CARD) {
                sessionsOpen = !sessionsOpen
                renderSessions(sessions)
            },
            lp(top = 6f),
        )
        if (!sessionsOpen) return
        for (s in sessions) {
            val label = rowText(s) ?: continue
            sessionBox.addView(
                rowView(label, if (s.start == sessionStart) SELECTED else CARD) {
                    sessionStart = s.start
                    sessionsOpen = false
                    render()
                },
                lp(top = 6f),
            )
        }
    }

    private fun renderModeRow(isSession: Boolean) {
        modeRow.removeAllViews()
        if (isSession) {
            modeRow.addView(chip("Over time", !xByLevel) { xByLevel = false; render() })
            modeRow.addView(chip("By charge %", xByLevel) { xByLevel = true; render() })
        }
        for ((label, key) in listOf("Batt °C" to "battery", "CPU °C" to "cpu", "Surface °C" to "skin", "No temp" to "off")) {
            modeRow.addView(chip(label, settings.tempSeries == key) {
                settings.tempSeries = key
                render()
            })
        }
    }

    private fun tempOf(p: PowerPoint): Double = when (settings.tempSeries) {
        "cpu" -> p.cpuC
        "skin" -> p.skinC
        else -> p.tempC
    }

    private fun renderChart(points: List<PowerPoint>, domain: Pair<Long, Long>, byLevel: Boolean) {
        val series = settings.tempSeries
        chart.setShowTemp(
            series != "off",
            when (series) { "cpu" -> "CPU temp"; "skin" -> "Surface temp"; else -> "Battery temp" },
        )
        if (byLevel) {
            val curve = PowerMath.levelCurve(points)
            val pts = curve.map {
                val t = when (series) { "cpu" -> it.avgCpu; "skin" -> it.avgSkin; else -> it.avgT }
                PowerChartView.Pt(
                    it.level.toDouble(), it.avgW, t,
                    "${it.level}%  ·  ${fmt(it.avgW)} W  ·  ${fmt(it.avgA, 2)} A" +
                        tempPart("batt", it.avgT) + tempPart("cpu", it.avgCpu) + tempPart("skin", it.avgSkin) +
                        "  ·  ${fmt(it.avgV, 2)} V", false,
                )
            }
            val lo = curve.firstOrNull()?.level ?: 0
            val hi = curve.lastOrNull()?.level ?: 100
            chart.setData(pts, lo.toDouble(), max(hi, lo + 1).toDouble()) { "${it.toInt()}%" }
        } else {
            val timeFmt = DateFormat.getTimeFormat(this)
            val pts = ArrayList<PowerChartView.Pt>()
            for ((i, p) in points.withIndex()) {
                val gap = i > 0 && p.time - points[i - 1].time > 150_000
                pts.add(
                    PowerChartView.Pt(
                        (p.time - domain.first).toDouble(), p.watts, tempOf(p),
                        "${timeFmt.format(Date(p.time))}  ·  ${p.level}%  ·  ${fmt(p.watts)} W  ·  ${fmt(p.amps, 2)} A" +
                            tempPart("batt", p.tempC) + tempPart("cpu", p.cpuC) + tempPart("skin", p.skinC) +
                            "  ·  ${fmt(p.volts, 2)} V", gap,
                    )
                )
            }
            chart.setData(pts, 0.0, (domain.second - domain.first).toDouble()) {
                timeFmt.format(Date(domain.first + it.toLong()))
            }
        }
    }

    private fun renderStats(points: List<PowerPoint>, isSession: Boolean) {
        statsBox.removeAllViews()
        val st = PowerMath.stats(points)
        if (st == null) {
            statsBox.addView(text("No readings in this range yet.", 13f, Style.TEXT_DIM))
            return
        }
        val timeFmt = DateFormat.getTimeFormat(this)
        statsBox.addView(
            kv("Period", "${timeFmt.format(Date(st.start))} – ${timeFmt.format(Date(st.end))}  (${dur(st.end - st.start)})"),
        )
        statsBox.addView(kv("Battery", "${st.startLevel}% → ${st.endLevel}%"))
        if (st.gapMinutes > 0) {
            statsBox.addView(
                kv(
                    "Coverage",
                    "${st.coveragePct}% recorded · ${st.gapMinutes}m gap" +
                        (if (st.largestGapMinutes > 0) " (largest ${st.largestGapMinutes}m)" else "") +
                        " — totals only count recorded minutes",
                ),
            )
        }
        if (!st.maxTempC.isNaN()) {
            statsBox.addView(
                kv("Temperature", "avg ${fmt(st.avgTempC)}°C  ·  peak ${fmt(st.maxTempC)}°C at ${st.maxTempLevel}%"),
            )
        }

        if (st.chargeMin > 0) {
            statsBox.addView(header("CHARGING", Style.COOL), lp(top = 12f))
            statsBox.addView(kv("Average", "${fmt(st.avgChargeW)} W  ·  ${fmt(st.avgChargeA, 2)} A"))
            val at = st.peakChargeAt
            statsBox.addView(
                kv(
                    "Maximum",
                    "${fmt(st.peakChargeW)} W  ·  ${fmt(st.peakChargeA, 2)} A" +
                        (if (at != null) "  at ${timeFmt.format(Date(at.time))}, ${at.level}%" else ""),
                ),
            )
            statsBox.addView(kv("Energy added", "${fmt(st.inWh, 2)} Wh  ·  ${st.inMah.toInt()} mAh  (${dur(st.chargeMin * MINUTE_MS)})"))
        }
        if (st.dischargeMin > 0) {
            statsBox.addView(header("USING POWER", Style.CPU), lp(top = 12f))
            statsBox.addView(kv("Average", "${fmt(st.avgDischargeW)} W  ·  ${fmt(st.avgDischargeA, 2)} A"))
            val at = st.peakDischargeAt
            statsBox.addView(
                kv(
                    "Maximum",
                    "${fmt(st.peakDischargeW)} W  ·  ${fmt(st.peakDischargeA, 2)} A" +
                        (if (at != null) "  at ${timeFmt.format(Date(at.time))}" else ""),
                ),
            )
            statsBox.addView(kv("Energy used", "${fmt(st.outWh, 2)} Wh  ·  ${st.outMah.toInt()} mAh  (${dur(st.dischargeMin * MINUTE_MS)})"))
        }
        if (st.chargeMin == 0 && st.dischargeMin == 0) {
            statsBox.addView(text("Idle: no measurable current in this period.", 13f, Style.TEXT_DIM), lp(top = 8f))
        }

        if (isSession) {
            statsBox.addView(header("20% → 80%", Style.BATTERY), lp(top = 14f))
            val mins = PowerMath.minutesBetween(points)
            statsBox.addView(
                kv(
                    "Time taken",
                    if (mins != null) dur(mins * MINUTE_MS)
                    else "not covered (this session ran ${st.startLevel}% → ${st.endLevel}%)",
                ),
            )
            for (b in PowerMath.bands(points)) {
                statsBox.addView(
                    kv(
                        "${b.from}–${b.to}%",
                        "${fmt(b.avgW)} W  ·  ${fmt(b.avgA, 2)} A  ·  ${b.minutes}m" +
                            tempPart("batt", b.avgT) + tempPart("skin", b.avgSkin),
                    ),
                )
            }
            renderInsights(points, timeFmt)
        }
    }

    /** The temperature story: rise, peaks, time hot, and any sustained power drop. */
    private fun renderInsights(points: List<PowerPoint>, timeFmt: java.text.DateFormat) {
        val ins = PowerMath.insights(points) ?: return
        statsBox.addView(header("HEAT vs POWER", Style.SKIN), lp(top = 14f))
        if (!ins.startTempC.isNaN() && !ins.endTempC.isNaN()) {
            val delta = ins.endTempC - ins.startTempC
            statsBox.addView(
                kv(
                    "Battery temp",
                    "${fmt(ins.startTempC)}° → ${fmt(ins.endTempC)}°C (${if (delta >= 0) "+" else ""}${fmt(delta)}°)" +
                        (ins.peakTempAt?.let { "  ·  peak ${fmt(ins.peakTempC)}° at ${timeFmt.format(Date(it.time))}, ${it.level}%" } ?: ""),
                ),
            )
        }
        val peaks = listOfNotNull(
            if (!ins.peakSkinC.isNaN()) "surface peak ${fmt(ins.peakSkinC)}°C" else null,
            if (!ins.peakCpuC.isNaN()) "CPU peak ${fmt(ins.peakCpuC)}°C" else null,
        )
        if (peaks.isNotEmpty()) statsBox.addView(kv("Other temps", peaks.joinToString("  ·  ")))
        if (!ins.tempAtPeakPowerC.isNaN()) {
            statsBox.addView(
                kv(
                    "At peak power",
                    "battery ${fmt(ins.tempAtPeakPowerC)}°C" + tempPart("surface", ins.skinAtPeakPowerC),
                ),
            )
        }
        if (ins.minutesAbove35 > 0) {
            statsBox.addView(
                kv(
                    "Time hot",
                    "${ins.minutesAbove35}m above 35°C" +
                        (if (ins.minutesAbove40 > 0) "  ·  ${ins.minutesAbove40}m above 40°C" else ""),
                ),
            )
        }
        val d = ins.drop
        if (d != null) {
            val levelRise = d.toLevel - d.fromLevel
            statsBox.addView(
                kv(
                    "Power drop",
                    "${fmt(d.fromW)} W → ${fmt(d.toW)} W (−${fmt(d.pct, 0)}%) between " +
                        "${timeFmt.format(Date(d.fromTime))} and ${timeFmt.format(Date(d.toTime))}, " +
                        "level ${d.fromLevel}% → ${d.toLevel}%" +
                        tempPart("batt", d.fromTempC) + (if (!d.toTempC.isNaN()) " → ${fmt(d.toTempC)}°" else "") +
                        tempPart("skin", d.fromSkinC) + (if (!d.toSkinC.isNaN()) " → ${fmt(d.toSkinC)}°" else "") +
                        (if (levelRise <= 10) ". Small level rise, so heat is the likely cause."
                         else ". Level rose a lot too, so some of this is normal taper."),
                ),
            )
        } else if (points.size >= 10) {
            statsBox.addView(kv("Power drop", "No sustained drop of 25%+ detected."))
        }
    }

    private fun exportCsv() {
        val act = activity as? MainActivity ?: return
        act.requestExport { uri ->
            runCatching {
                act.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                    it.write(BatteryStore.exportCsv(scaleNow))
                }
            }
        }
    }

    private fun renderDiag() {
        val s = BatteryStore.latest
        diagText.text = if (s == null) "No reading yet."
        else "Raw current_now: ${s.rawCurrent} → ${fmt(s.amps, 3)} A (sign: ${reader.signConvention()})" +
            (if (scaleNow != 1.0) ", shown ×${fmtK(scaleNow)}" else "") + "\n" +
            "Raw voltage: ${s.rawVolts} → ${fmt(s.volts, 3)} V\n" +
            "Power is measured at the battery, so it is lower than what the charger supplies and includes " +
            "whatever the phone is using at the same time. Some dual-cell phones report only half the current."
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** Applies the dual-cell multiplier to amps (and so watts). */
    private fun scaled(points: List<PowerPoint>): List<PowerPoint> {
        val k = scaleNow
        return if (k == 1.0) points else points.map { it.copy(amps = it.amps * k, peakAmps = it.peakAmps * k) }
    }

    private fun tempPart(t: Double) = if (t.isNaN()) "" else "  ·  ${fmt(t)}°C"

    private fun tempPart(name: String, t: Double) = if (t.isNaN()) "" else "  ·  $name ${fmt(t)}°"

    private fun fmtK(k: Double) = if (k == Math.rint(k)) k.toInt().toString() else String.format(Locale.US, "%.2f", k)

    private fun ratedInfo(): BatteryCapacity.Rated? {
        val mine = settings.ratedMah
        return if (mine > 0) BatteryCapacity.Rated(mine, "set by you") else BatteryCapacity.auto(this)
    }

    /** Voltage the phone reports, from the live reading or the last logged minute. */
    private fun currentVolts(): Double =
        BatteryStore.latest?.volts?.takeIf { it > 0 } ?: BatteryStore.logSnapshot().lastOrNull()?.volts ?: 0.0

    /** The charging session with the biggest charge gain, checked against the rated capacity. */
    private fun bestSessionCheck(sessions: List<ChargeSession>, rated: BatteryCapacity.Rated?): SessionCheck? {
        if (rated == null) return null
        return sessions.mapNotNull { PowerMath.sessionCheck(it.points, rated.mah) }.maxByOrNull { it.gainPct }
    }

    private fun decide(sessions: List<ChargeSession>, rated: BatteryCapacity.Rated?): CellDecision {
        val est = settings.capEstMah.takeIf { it > 0 }
        return CellDetector.decide(currentVolts(), rated?.mah, est, bestSessionCheck(sessions, rated))
    }

    private fun renderCells(decision: CellDecision, rated: BatteryCapacity.Rated?) {
        cellModeRow.removeAllViews()
        val mode = settings.cellMode
        for ((label, key) in listOf("Auto" to "auto", "×1" to "x1", "×2" to "x2", "Custom" to "custom")) {
            cellModeRow.addView(chip(label, mode == key) {
                settings.cellMode = key
                render()
            })
        }
        customRow.visibility = if (mode == "custom") View.VISIBLE else View.GONE
        cellInfo.text = when (mode) {
            "auto" -> "Using ×${fmtK(decision.scale)} (automatic). ${decision.reason}" +
                (decision.suggested?.let { " Suggested: ×${fmtK(it)}; choose it above to use it now." } ?: "")
            "custom" -> "Using your custom ×${fmtK(settings.cellScale)}. Automatic would say: ${decision.reason}"
            else -> "Using ×${fmtK(scaleNow)} (set by you). Automatic would say: ${decision.reason}"
        }
        val est = settings.capEstMah
        capInfo.text = (if (rated != null) "Rated: ${rated.mah} mAh (${rated.source})." else "Rated capacity: unknown. Enter it below.") +
            (if (est > 0) " Estimated actual capacity now: about ${est.toInt()} mAh" +
                (if (rated != null) " (${(est * 100 / rated.mah).toInt()}% of rated)." else ".")
            else " Actual capacity is estimated once the overlay has recorded for a while.")
    }

    /** Shows what the selected charging session says about the cell multiplier. */
    private fun renderCheck(rawSession: List<PowerPoint>?, rated: BatteryCapacity.Rated?) {
        if (rawSession == null) {
            checkText.text = "Select a charging session above to see how it compares with the rated capacity."
            return
        }
        if (rated == null) {
            checkText.text = "Enter the rated capacity to check this session."
            return
        }
        val chk = PowerMath.sessionCheck(rawSession, rated.mah)
        if (chk == null) {
            val st = PowerMath.stats(rawSession)
            val gained = if (st == null) 0 else st.endLevel - st.startLevel
            checkText.text = "This session only covers $gained% of charge. Pick one that covers at least 10%."
            return
        }
        checkText.text = "This session: measured ${chk.measuredMah.toInt()} mAh (raw reading) vs ${chk.expectedMah.toInt()} mAh " +
            "expected for ${chk.gainPct}% of ${rated.mah} mAh, a ratio of ${fmt(chk.ratio, 2)}."
    }

    private fun numberField(initial: String, hint: String, decimal: Boolean = true) = EditText(this).apply {
        setText(initial)
        this.hint = hint
        setTextColor(Style.TEXT)
        setHintTextColor(Style.TEXT_DIM)
        setSingleLine()
        inputType = InputType.TYPE_CLASS_NUMBER or (if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
    }

    private fun fieldRow(label: String, field: EditText, action: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(text(label, 13f, Style.TEXT_DIM), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(field, LinearLayout.LayoutParams(dp(90f), LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(chip(action, false) { onClick() }.apply {
            (layoutParams as LinearLayout.LayoutParams).leftMargin = dp(8f)
        })
    }

    private fun max(a: Long, b: Long) = if (a > b) a else b
    private fun max(a: Int, b: Int) = if (a > b) a else b

    private fun fmt(v: Double, decimals: Int = 1): String = String.format(Locale.US, "%.${decimals}f", v)

    private fun dur(ms: Long): String {
        val m = ms / MINUTE_MS
        return if (m >= 60) "${m / 60}h ${String.format(Locale.US, "%02d", m % 60)}m" else "${m}m"
    }

    private fun dateFmt() = SimpleDateFormat(
        if (DateFormat.is24HourFormat(this)) "MMM d, HH:mm" else "MMM d, h:mm a", Locale.getDefault(),
    )

    private fun text(t: String, sp: Float, color: Int) = TextView(this).apply {
        text = t
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
    }

    private fun label(t: String) = text(t, 15f, Style.TEXT).apply { typeface = Style.BOLD }
    private fun header(t: String, color: Int) = text(t, 12f, color).apply { typeface = Style.BOLD; letterSpacing = 0.1f }

    private fun kv(k: String, v: String) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(text(k, 13f, Style.TEXT_DIM), LinearLayout.LayoutParams(dp(104f), LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(text(v, 13f, Style.TEXT), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        setPadding(0, dp(2f), 0, dp(2f))
    }

    private fun chip(label: String, selected: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(if (selected) BG else Style.TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        gravity = Gravity.CENTER
        setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
        background = rounded(if (selected) Style.BATTERY else CARD, 18f)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { rightMargin = dp(8f) }
        setOnClickListener { onClick() }
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(BG)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        stateListAnimator = null
        background = rounded(Style.BATTERY, 24f)
        setOnClickListener { onClick() }
    }

    private fun rounded(color: Int, radiusDp: Float) = GradientDrawable().apply {
        cornerRadius = Style.dp(this@BatteryScreen, radiusDp)
        setColor(color)
    }

    private fun lp(top: Float = 0f, height: Float = -1f) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        if (height < 0) LinearLayout.LayoutParams.WRAP_CONTENT else dp(height),
    ).apply { topMargin = dp(top) }

    private companion object {
        const val BG = 0xFF0E111A.toInt()
        const val CARD = 0xFF232838.toInt()
        const val SELECTED = 0xFF2E4A5C.toInt()
    }
}
