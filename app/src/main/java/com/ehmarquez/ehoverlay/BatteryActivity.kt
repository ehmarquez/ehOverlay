package com.ehmarquez.ehoverlay

import android.app.Activity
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
class BatteryActivity : Activity() {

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
    private lateinit var useButton: Button

    // Selection: a time range in minutes, or a charging session identified by its start time.
    private var rangeMin = 60
    private var sessionStart = -1L
    private var xByLevel = false
    private var initialised = false

    private val refresh = object : Runnable {
        override fun run() {
            if (!chart.touching) render()
            handler.postDelayed(this, 3000)
        }
    }

    private fun dp(v: Float) = Style.dp(this, v).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        reader = BatteryReader(this, settings)
        BatteryStore.init(filesDir)
        window.setBackgroundDrawable(ColorDrawable(BG))
        window.statusBarColor = BG
        window.navigationBarColor = BG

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
            addView(TextView(this@BatteryActivity).apply {
                text = "← Battery stats"
                typeface = Style.BOLD
                setTextColor(Style.TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                setOnClickListener { finish() }
            })
            addView(
                text(
                    "Power going into (+) or out of the battery, from its voltage and current. " +
                        "Recorded while the overlay is running, hidden or not.", 12f, Style.TEXT_DIM,
                ),
                lp(top = 4f),
            )
            addView(liveText, lp(top = 14f))

            addView(label("Time range"), lp(top = 18f))
            addView(HorizontalScrollView(this@BatteryActivity).apply {
                isHorizontalScrollBarEnabled = false
                addView(rangeRow)
            }, lp(top = 6f))
            addView(label("Charging sessions"), lp(top = 16f))
            addView(sessionBox, lp(top = 6f))

            addView(modeRow, lp(top = 16f))
            addView(chart, lp(top = 8f))
            addView(statsBox, lp(top = 8f))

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
            cellField = numberField(fmtK(settings.cellScale), "1.0")
            addView(
                fieldRow("Multiplier ×", cellField, "Apply") {
                    cellField.text.toString().toDoubleOrNull()?.let { settings.cellScale = it }
                    cellField.setText(fmtK(settings.cellScale))
                    render()
                },
                lp(top = 8f),
            )
            addView(LinearLayout(this@BatteryActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                for (k in listOf(1.0, 2.0)) {
                    addView(chip("×${fmtK(k)}", false) {
                        settings.cellScale = k
                        cellField.setText(fmtK(k))
                        render()
                    })
                }
            }, lp(top = 8f))
            capField = numberField(if (settings.ratedMah > 0) settings.ratedMah.toString() else "", "e.g. 5400", decimal = false)
            addView(
                fieldRow("Rated capacity (mAh)", capField, "Save") {
                    settings.ratedMah = capField.text.toString().toIntOrNull() ?: 0
                    render()
                },
                lp(top = 12f),
            )
            checkText = text("", 12f, Style.TEXT_DIM)
            addView(checkText, lp(top = 8f))
            useButton = button("Use suggested multiplier") { }.apply { visibility = View.GONE }
            addView(useButton, lp(top = 8f, height = 44f))

            addView(label("Diagnostics"), lp(top = 24f))
            addView(CheckBox(this@BatteryActivity).apply {
                text = "Flip current sign (use if charging shows as using power)"
                setTextColor(Style.TEXT)
                buttonTintList = ColorStateList.valueOf(Style.BATTERY)
                isChecked = settings.flipSign
                setOnCheckedChangeListener { _, checked -> settings.flipSign = checked }
            }, lp(top = 4f))
            addView(diagText, lp(top = 4f))
        }
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(content)
        })
    }

    override fun onResume() {
        super.onResume()
        if (!initialised) {
            initialised = true
            chooseDefault()
        }
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        super.onPause()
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
        val points = scaled(raw)
        renderModeRow(session != null)
        renderChart(points, domain, session != null && xByLevel)
        renderStats(points, session != null)
        renderCheck(if (session != null) session.points else null)
        renderDiag()
    }

    private fun renderLive(now: Long) {
        val s = BatteryStore.latest
        if (s == null || now - s.time > 20_000) {
            liveText.text = "Not recording. Start the overlay (it can be hidden) to record battery power."
            liveText.setTextColor(Style.TEXT_DIM)
            return
        }
        val k = settings.cellScale
        val amps = s.amps * k
        val w = amps * s.volts
        val what = when {
            s.amps > PowerMath.IDLE_A -> "Charging"
            s.amps < -PowerMath.IDLE_A -> "Using"
            else -> "Idle"
        }
        liveText.setTextColor(if (s.amps > PowerMath.IDLE_A) Style.COOL else Style.TEXT)
        liveText.text = "$what  ${fmt(abs(w))} W  ·  ${fmt(abs(amps), 2)} A  ·  ${fmt(s.volts, 2)} V  ·  ${s.level}%"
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

    private fun renderSessions(sessions: List<ChargeSession>) {
        sessionBox.removeAllViews()
        if (sessions.isEmpty()) {
            sessionBox.addView(text("None yet. A session is recorded each time you plug in while the overlay is running.", 12f, Style.TEXT_DIM))
            return
        }
        for (s in sessions) {
            val st = PowerMath.stats(scaled(s.points)) ?: continue
            val active = BatteryStore.isChargingSessionActive() && s === sessions.first()
            val head = if (active) "Charging now" else dateFmt().format(Date(s.start))
            val row = TextView(this).apply {
                text = "$head  ·  ${s.startLevel}% → ${s.endLevel}%  ·  ${dur(s.end - s.start)}\n" +
                    "peak ${fmt(st.peakChargeW)} W / ${fmt(st.peakChargeA, 1)} A  ·  avg ${fmt(st.avgChargeW)} W"
                setTextColor(Style.TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
                background = rounded(if (s.start == sessionStart) SELECTED else CARD, 12f)
                setOnClickListener {
                    sessionStart = s.start
                    render()
                }
            }
            sessionBox.addView(row, lp(top = 6f))
        }
    }

    private fun renderModeRow(isSession: Boolean) {
        modeRow.removeAllViews()
        modeRow.visibility = if (isSession) View.VISIBLE else View.GONE
        if (!isSession) return
        modeRow.addView(chip("Over time", !xByLevel) { xByLevel = false; render() })
        modeRow.addView(chip("By charge %", xByLevel) { xByLevel = true; render() })
    }

    private fun renderChart(points: List<PowerPoint>, domain: Pair<Long, Long>, byLevel: Boolean) {
        val vAvg = if (points.isEmpty()) 3.9 else points.sumOf { it.volts } / points.size
        if (byLevel) {
            val curve = PowerMath.levelCurve(points)
            val pts = curve.map {
                PowerChartView.Pt(
                    it.level.toDouble(), it.avgW, it.avgA,
                    "${it.level}%  ·  ${fmt(it.avgW)} W  ·  ${fmt(it.avgA, 2)} A", false,
                )
            }
            val lo = curve.firstOrNull()?.level ?: 0
            val hi = curve.lastOrNull()?.level ?: 100
            chart.setData(pts, lo.toDouble(), max(hi, lo + 1).toDouble(), vAvg) { "${it.toInt()}%" }
        } else {
            val timeFmt = DateFormat.getTimeFormat(this)
            val pts = ArrayList<PowerChartView.Pt>()
            for ((i, p) in points.withIndex()) {
                val gap = i > 0 && p.time - points[i - 1].time > 5 * MINUTE_MS
                pts.add(
                    PowerChartView.Pt(
                        (p.time - domain.first).toDouble(), p.watts, p.amps,
                        "${timeFmt.format(Date(p.time))}  ·  ${p.level}%  ·  ${fmt(p.watts)} W  ·  ${fmt(p.amps, 2)} A", gap,
                    )
                )
            }
            chart.setData(pts, 0.0, (domain.second - domain.first).toDouble(), vAvg) {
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
                    kv("${b.from}–${b.to}%", "${fmt(b.avgW)} W  ·  ${fmt(b.avgA, 2)} A  ·  ${b.minutes}m"),
                )
            }
        }
    }

    private fun renderDiag() {
        val s = BatteryStore.latest
        diagText.text = if (s == null) "No reading yet."
        else "Raw current_now: ${s.rawCurrent} → ${fmt(s.amps, 3)} A (sign: ${reader.signConvention()})" +
            (if (settings.cellScale != 1.0) ", shown ×${fmtK(settings.cellScale)}" else "") + "\n" +
            "Raw voltage: ${s.rawVolts} → ${fmt(s.volts, 3)} V\n" +
            "Power is measured at the battery, so it is lower than what the charger supplies and includes " +
            "whatever the phone is using at the same time. Some dual-cell phones report only half the current."
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** Applies the dual-cell multiplier to amps (and so watts). */
    private fun scaled(points: List<PowerPoint>): List<PowerPoint> {
        val k = settings.cellScale
        return if (k == 1.0) points else points.map { it.copy(amps = it.amps * k, peakAmps = it.peakAmps * k) }
    }

    private fun fmtK(k: Double) = if (k == Math.rint(k)) k.toInt().toString() else String.format(Locale.US, "%.2f", k)

    /** Compares a charging session's measured mAh with what its charge percentage implies. */
    private fun renderCheck(rawSession: List<PowerPoint>?) {
        useButton.visibility = View.GONE
        if (rawSession == null) {
            checkText.text = "Select a charging session above to check the multiplier against the rated capacity."
            return
        }
        val rated = settings.ratedMah
        val st = PowerMath.stats(rawSession)
        if (rated <= 0) {
            checkText.text = "Enter the rated capacity, then select a charging session to check the multiplier."
            return
        }
        val gained = if (st == null) 0 else st.endLevel - st.startLevel
        if (st == null || gained < 10 || st.inMah <= 0) {
            checkText.text = "This session only covers $gained% of charge. Pick one that covers at least 10%."
            return
        }
        val expected = gained / 100.0 * rated
        val ratio = expected / st.inMah
        val suggested = (Math.round(ratio * 2) / 2.0).coerceIn(1.0, 4.0)
        checkText.text = "This session: measured ${st.inMah.toInt()} mAh (raw reading) vs ${expected.toInt()} mAh " +
            "expected for $gained% of $rated mAh, a ratio of ${fmt(ratio, 2)}. " +
            if (suggested == 1.0) "×1 looks right." else "That suggests ×${fmtK(suggested)}."
        if (suggested != settings.cellScale) {
            useButton.text = "Use ×${fmtK(suggested)}"
            useButton.visibility = View.VISIBLE
            useButton.setOnClickListener {
                settings.cellScale = suggested
                cellField.setText(fmtK(suggested))
                render()
            }
        }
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
        cornerRadius = Style.dp(this@BatteryActivity, radiusDp)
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
