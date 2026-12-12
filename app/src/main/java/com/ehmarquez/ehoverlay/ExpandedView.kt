package com.ehmarquez.ehoverlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Expanded card: current / max / min for each selected reading and a line chart of the history
 * over the selected time window. Tap anywhere to collapse, tap — to hide the overlay (it keeps
 * recording), tap × to stop it.
 */
class ExpandedView(context: Context) : View(context) {

    private var samples: List<TempSample> = emptyList()
    private var items: List<Sensor> = Sensor.values().toList()
    private var windowMs = 60 * 60 * 1000L

    /** One line describing where the CPU / surface numbers come from. */
    var sources: String = ""

    // Update animation: the newest point glides from where the previous one was.
    private var prevLast: TempSample? = null
    private var animFrac = 1f
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 700
        interpolator = DecelerateInterpolator(1.6f)
        addUpdateListener { animFrac = it.animatedValue as Float; invalidate() }
    }
    private var dispLo = Float.NaN
    private var dispHi = Float.NaN

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Style.BG }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(1f); color = Style.BG_EDGE
    }
    private val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Style.BOLD; textSize = dp(13f); color = Style.TEXT; letterSpacing = 0.08f
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Style.REGULAR; textSize = dp(10f); color = Style.TEXT_DIM
    }
    private val tiny = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Style.REGULAR; textSize = dp(9f); color = Style.TEXT_DIM
    }
    private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Style.BOLD; textSize = dp(20f); color = Style.TEXT
    }
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Style.GRID; strokeWidth = dp(1f)
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(2f); strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val close = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(1.8f); color = Style.TEXT_DIM; strokeCap = Paint.Cap.ROUND
    }
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chipText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Style.BOLD; textSize = dp(9.5f); textAlign = Paint.Align.CENTER; letterSpacing = 0.1f
    }
    private val rect = RectF()
    private val linePath = Path()
    private val segPath = Path()
    private val fillPath = Path()

    private fun dp(v: Float) = Style.dp(context, v)

    /** Applies which readings to plot and how much time the chart covers. */
    fun configure(items: List<Sensor>, windowMin: Int) {
        this.items = items
        windowMs = windowMin * 60_000L
        dispLo = Float.NaN
        dispHi = Float.NaN
        invalidate()
    }

    fun update(history: List<TempSample>) {
        val shownLast = shownSamples().lastOrNull()
        val grew = history.size > samples.size || (history.lastOrNull()?.time != samples.lastOrNull()?.time)
        samples = history
        if (grew && shownLast != null && history.size >= 2) {
            prevLast = shownLast
            animator.cancel()
            animFrac = 0f
            animator.start()
        } else {
            invalidate()
        }
    }

    private fun lerp(a: Float, b: Float, f: Float) = when {
        a.isNaN() -> b
        b.isNaN() -> a
        else -> a + (b - a) * f
    }

    /** The samples as currently drawn: all of them, with the newest one mid-glide. */
    private fun shownSamples(): List<TempSample> {
        val last = samples.lastOrNull() ?: return samples
        val prev = prevLast
        if (prev == null || animFrac >= 1f || samples.size < 2) return samples
        val f = animFrac
        val mid = TempSample(
            time = prev.time + ((last.time - prev.time) * f).toLong(),
            battery = lerp(prev.battery, last.battery, f),
            cpu = lerp(prev.cpu, last.cpu, f),
            skin = lerp(prev.skin, last.skin, f),
            thermalStatus = last.thermalStatus,
        )
        return samples.dropLast(1) + mid
    }

    /** Only the readings inside the selected time window. */
    private fun windowed(list: List<TempSample>): List<TempSample> {
        val last = list.lastOrNull() ?: return list
        val cutoff = last.time - windowMs
        return if (list.first().time >= cutoff) list else list.filter { it.time >= cutoff }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(dp(300f).toInt(), dp(244f).toInt())
    }

    /** What a tap at (x, y) hits: [HIT_CLOSE], [HIT_HIDE] or [HIT_NONE]. */
    fun hit(x: Float, y: Float): Int = when {
        y > dp(40f) -> HIT_NONE
        x > width - dp(38f) -> HIT_CLOSE
        x > width - dp(72f) -> HIT_HIDE
        else -> HIT_NONE
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = dp(14f)
        rect.set(dp(0.5f), dp(0.5f), w - dp(0.5f), h - dp(0.5f))
        c.drawRoundRect(rect, dp(18f), dp(18f), bg)
        c.drawRoundRect(rect, dp(18f), dp(18f), edge)

        val shown = windowed(shownSamples())
        val last = shown.lastOrNull()

        // Header.
        c.drawText("TEMPERATURE", pad, dp(24f), title)
        val span = if (shown.size > 1) shown.last().time - shown.first().time else 0L
        c.drawText("last ${durationLabel(span)}", pad + title.measureText("TEMPERATURE") + dp(8f), dp(24f), small)

        // Hide (—) and close (×).
        val cy = dp(20f)
        val k = dp(5f)
        val hx = w - dp(54f)
        c.drawLine(hx - k, cy, hx + k, cy, close)
        val cx = w - dp(22f)
        c.drawLine(cx - k, cy - k, cx + k, cy + k, close)
        c.drawLine(cx - k, cy + k, cx + k, cy - k, close)

        // Overall level chip (worst of the plotted readings, using the app limits).
        val status = Style.overall(items) { last?.value(it) ?: Float.NaN }
        if (status >= 0) {
            val label = Style.levelLabel(status).uppercase()
            val cw = chipText.measureText(label) + dp(14f)
            val right = w - dp(76f)
            val col = Style.levelColor(status)
            chip.color = (col and 0x00FFFFFF) or (0x33 shl 24)
            rect.set(right - cw, dp(11f), right, dp(29f))
            c.drawRoundRect(rect, dp(9f), dp(9f), chip)
            chipText.color = col
            c.drawText(label, rect.centerX(), dp(23.5f), chipText)
        }

        // One stat column per plotted reading.
        val colW = (w - 2 * pad) / max(1, items.size)
        for ((i, sensor) in items.withIndex()) drawStat(c, pad + colW * i, dp(44f), sensor, shown)

        if (sources.isNotEmpty()) {
            tiny.color = Style.TEXT_DIM
            c.drawText(ellipsize(sources, w - 2 * pad), pad, dp(112f), tiny)
        }

        drawChart(c, shown, pad + dp(24f), dp(124f), w - pad, h - dp(24f))
    }

    private fun drawStat(c: Canvas, x: Float, y: Float, sensor: Sensor, shown: List<TempSample>) {
        val values = shown.map { it.value(sensor) }
        val valid = values.filter { !it.isNaN() }
        val now = values.lastOrNull() ?: Float.NaN
        chip.color = sensor.accent
        c.drawCircle(x + dp(3f), y + dp(10f), dp(3f), chip)
        small.color = Style.TEXT_DIM
        c.drawText(sensor.label, x + dp(11f), y + dp(14f), small)
        value.color = sensor.color(now)
        c.drawText(Style.fmt(now, sensor.decimals), x, y + dp(38f), value)
        if (valid.isNotEmpty()) {
            tiny.color = Style.TEXT_DIM
            c.drawText(
                "▲${Style.fmt(valid.max(), sensor.decimals)} ▼${Style.fmt(valid.min(), sensor.decimals)}",
                x, y + dp(52f), tiny,
            )
        }
    }

    private fun ellipsize(s: String, maxW: Float): String {
        if (tiny.measureText(s) <= maxW) return s
        var end = s.length
        while (end > 1 && tiny.measureText(s, 0, end) + tiny.measureText("…") > maxW) end--
        return s.substring(0, end) + "…"
    }

    private fun drawChart(c: Canvas, shown: List<TempSample>, left: Float, top: Float, right: Float, bottom: Float) {
        val all = ArrayList<Float>()
        for (s in shown) for (sensor in items) {
            val v = s.value(sensor)
            if (!v.isNaN()) all.add(v)
        }
        if (shown.size < 2 || all.isEmpty()) {
            small.color = Style.TEXT_DIM
            small.textAlign = Paint.Align.CENTER
            c.drawText("Collecting data…", (left + right) / 2f, (top + bottom) / 2f, small)
            small.textAlign = Paint.Align.LEFT
            return
        }
        val targetLo = floor((all.min() - 1f) / 5f) * 5f
        var targetHi = ceil((all.max() + 1f) / 5f) * 5f
        if (targetHi - targetLo < 10f) targetHi = targetLo + 10f
        // Ease the Y range toward its target so the grid doesn't snap when the range changes.
        if (dispLo.isNaN()) { dispLo = targetLo; dispHi = targetHi }
        dispLo += (targetLo - dispLo) * 0.2f
        dispHi += (targetHi - dispHi) * 0.2f
        if (abs(targetLo - dispLo) > 0.02f || abs(targetHi - dispHi) > 0.02f) postInvalidateOnAnimation()
        val lo = dispLo
        val hi = dispHi
        val steps = 4
        val t1 = max(shown.last().time, shown.first().time + 1)
        val t0 = max(shown.first().time, t1 - windowMs)

        fun xOf(t: Long) = left + (right - left) * (t - t0).toFloat() / (t1 - t0).toFloat()
        fun yOf(v: Float) = bottom - (bottom - top) * (v - lo) / (hi - lo)

        // Grid + Y labels.
        small.color = Style.TEXT_DIM
        small.textAlign = Paint.Align.RIGHT
        for (i in 0..steps) {
            val v = lo + (hi - lo) * i / steps
            val y = yOf(v)
            c.drawLine(left, y, right, y, grid)
            c.drawText("${v.toInt()}°", left - dp(4f), y + dp(3.5f), small)
        }
        small.textAlign = Paint.Align.LEFT

        // X labels.
        c.drawText("-${durationLabel(t1 - t0)}", left, bottom + dp(15f), small)
        small.textAlign = Paint.Align.RIGHT
        c.drawText("now", right, bottom + dp(15f), small)
        small.textAlign = Paint.Align.LEFT

        // Draw the later items first so the first selected reading ends up on top.
        for (idx in items.indices.reversed()) {
            drawSeries(c, shown, items[idx], ::xOf, ::yOf, bottom, withFill = idx == 0)
        }
    }

    private class Seg {
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
    }

    private fun drawSeries(
        c: Canvas, shown: List<TempSample>, sensor: Sensor,
        xOf: (Long) -> Float, yOf: (Float) -> Float, bottom: Float, withFill: Boolean,
    ) {
        // Split into segments wherever readings are far apart (the overlay was stopped), so a
        // gap shows as a gap instead of a misleading straight line. Long histories are
        // downsampled to roughly one point per 2px.
        val stride = max(1, shown.size / max(1, width / 2))
        val segs = ArrayList<Seg>()
        var seg: Seg? = null
        var prevT = Long.MIN_VALUE
        for (i in shown.indices) {
            val s = shown[i]
            val v = s.value(sensor)
            if (v.isNaN()) continue
            val gap = prevT != Long.MIN_VALUE && s.time - prevT > GAP_MS
            val include: Boolean
            if (seg == null || gap) {
                seg = Seg().also { segs.add(it) }
                include = true
            } else {
                include = i % stride == 0 || i == shown.lastIndex
            }
            prevT = s.time
            if (include) {
                seg.xs.add(xOf(s.time))
                seg.ys.add(yOf(v))
            }
        }
        if (segs.isEmpty()) return

        linePath.reset()
        chip.color = sensor.accent
        for (sg in segs) {
            val n = sg.xs.size
            if (n == 1) {
                c.drawCircle(sg.xs[0], sg.ys[0], dp(1.5f), chip)
                continue
            }
            segPath.reset()
            segPath.moveTo(sg.xs[0], sg.ys[0])
            // Catmull-Rom spline as cubic Béziers; control-point heights are clamped between the
            // neighbouring points so the curve never overshoots a reading.
            for (i in 0 until n - 1) {
                val x0 = sg.xs[max(i - 1, 0)]; val y0 = sg.ys[max(i - 1, 0)]
                val x1 = sg.xs[i]; val y1 = sg.ys[i]
                val x2 = sg.xs[i + 1]; val y2 = sg.ys[i + 1]
                val x3 = sg.xs[min(i + 2, n - 1)]; val y3 = sg.ys[min(i + 2, n - 1)]
                val lowY = min(y1, y2); val highY = max(y1, y2)
                val c1x = x1 + (x2 - x0) / 6f
                val c1y = (y1 + (y2 - y0) / 6f).coerceIn(lowY, highY)
                val c2x = x2 - (x3 - x1) / 6f
                val c2y = (y2 - (y3 - y1) / 6f).coerceIn(lowY, highY)
                segPath.cubicTo(c1x, c1y, c2x, c2y, x2, y2)
            }
            if (withFill) {
                fillPath.set(segPath)
                fillPath.lineTo(sg.xs[n - 1], bottom); fillPath.lineTo(sg.xs[0], bottom); fillPath.close()
                fill.shader = LinearGradient(
                    0f, sg.ys.min(), 0f, bottom,
                    (sensor.accent and 0x00FFFFFF) or (0x55 shl 24), sensor.accent and 0x00FFFFFF,
                    Shader.TileMode.CLAMP,
                )
                c.drawPath(fillPath, fill)
            }
            linePath.addPath(segPath)
        }
        line.color = sensor.accent
        c.drawPath(linePath, line)
        // Marker on the live end of the line.
        val endSeg = segs.last()
        c.drawCircle(endSeg.xs.last(), endSeg.ys.last(), dp(3f), chip)
    }

    private fun durationLabel(ms: Long): String {
        val sec = ms / 1000
        return when {
            sec < 60 -> "${sec}s"
            sec < 3600 -> "${sec / 60}m"
            else -> "60m"
        }
    }

    companion object {
        const val HIT_NONE = 0
        const val HIT_CLOSE = 1
        const val HIT_HIDE = 2
        private const val GAP_MS = 120_000L
    }
}
