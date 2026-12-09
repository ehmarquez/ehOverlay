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
 * Expanded card: current / min / max for each sensor and a line chart of the history
 * (up to the last hour). Tap anywhere to collapse, tap the × to stop the overlay.
 */
class ExpandedView(context: Context) : View(context) {

    private var samples: List<TempSample> = emptyList()

    /** Short description of where the CPU number comes from, shown under the CPU stat. */
    var cpuSource: String = ""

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
    private val path = Path()
    private val fillPath = Path()

    private fun dp(v: Float) = Style.dp(context, v)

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
            thermalStatus = last.thermalStatus,
        )
        return samples.dropLast(1) + mid
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(dp(300f).toInt(), dp(220f).toInt())
    }

    /** True when (x, y) is on the close button. */
    fun hitClose(x: Float, y: Float): Boolean = x > width - dp(40f) && y < dp(40f)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = dp(14f)
        rect.set(dp(0.5f), dp(0.5f), w - dp(0.5f), h - dp(0.5f))
        c.drawRoundRect(rect, dp(18f), dp(18f), bg)
        c.drawRoundRect(rect, dp(18f), dp(18f), edge)

        val shown = shownSamples()
        val last = shown.lastOrNull()
        val hasCpu = shown.any { !it.cpu.isNaN() }

        // Header.
        c.drawText("TEMPERATURE", pad, dp(24f), title)
        val span = if (samples.size > 1) samples.last().time - samples.first().time else 0L
        c.drawText("last ${durationLabel(span)}", pad + title.measureText("TEMPERATURE") + dp(8f), dp(24f), small)

        // Close (×).
        val cx = w - dp(22f)
        val cy = dp(20f)
        val k = dp(5f)
        c.drawLine(cx - k, cy - k, cx + k, cy + k, close)
        c.drawLine(cx - k, cy + k, cx + k, cy - k, close)

        // System thermal status chip.
        val status = last?.thermalStatus ?: -1
        if (status >= 0) {
            val label = TempReader.thermalLabel(status).uppercase()
            val cw = chipText.measureText(label) + dp(14f)
            val right = w - dp(42f)
            val col = Style.statusColor(status)
            chip.color = (col and 0x00FFFFFF) or (0x33 shl 24)
            rect.set(right - cw, dp(11f), right, dp(29f))
            c.drawRoundRect(rect, dp(9f), dp(9f), chip)
            chipText.color = col
            c.drawText(label, rect.centerX(), dp(23.5f), chipText)
        }

        // Stats.
        drawStat(c, pad, dp(44f), "BATTERY", Style.BATTERY, samples.map { it.battery }, Style::batteryColor)
        if (hasCpu) {
            drawStat(c, w / 2f + dp(4f), dp(44f), "CPU", Style.CPU, samples.map { it.cpu }, Style::cpuColor)
            if (cpuSource.isNotEmpty()) {
                small.color = Style.TEXT_DIM
                c.drawText(cpuSource, w / 2f + dp(4f), dp(94f), small)
            }
        } else {
            small.color = Style.TEXT_DIM
            c.drawText("CPU sensor not readable", w / 2f + dp(4f), dp(58f), small)
            c.drawText("on this phone", w / 2f + dp(4f), dp(72f), small)
        }

        // Chart.
        val left = pad + dp(24f)
        val top = dp(100f)
        val right = w - pad
        val bottom = h - dp(24f)
        drawChart(c, shown, left, top, right, bottom, hasCpu)
    }

    private fun drawStat(
        c: Canvas, x: Float, y: Float, label: String, accent: Int,
        values: List<Float>, colorFor: (Float) -> Int,
    ) {
        val valid = values.filter { !it.isNaN() }
        val now = values.lastOrNull() ?: Float.NaN
        chip.color = accent
        c.drawCircle(x + dp(3f), y + dp(10f), dp(3f), chip)
        small.color = Style.TEXT_DIM
        c.drawText(label, x + dp(11f), y + dp(14f), small)
        value.color = colorFor(now)
        c.drawText(Style.fmt(now), x, y + dp(38f), value)
        if (valid.isNotEmpty()) {
            val vx = x + value.measureText(Style.fmt(now)) + dp(8f)
            c.drawText("▲ ${Style.fmt(valid.max())}", vx, y + dp(26f), small)
            c.drawText("▼ ${Style.fmt(valid.min())}", vx, y + dp(39f), small)
        }
    }

    private fun drawChart(c: Canvas, samples: List<TempSample>, left: Float, top: Float, right: Float, bottom: Float, hasCpu: Boolean) {
        val all = samples.flatMap { listOfNotNull(it.battery.takeIf { v -> !v.isNaN() }, it.cpu.takeIf { v -> !v.isNaN() }) }
        if (samples.size < 2 || all.isEmpty()) {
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
        val t0 = samples.first().time
        val t1 = max(samples.last().time, t0 + 1)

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

        if (hasCpu) drawSeries(c, samples, { it.cpu }, Style.CPU, ::xOf, ::yOf, bottom, false)
        drawSeries(c, samples, { it.battery }, Style.BATTERY, ::xOf, ::yOf, bottom, true)
    }

    private fun drawSeries(
        c: Canvas, samples: List<TempSample>, pick: (TempSample) -> Float, color: Int,
        xOf: (Long) -> Float, yOf: (Float) -> Float, bottom: Float, withFill: Boolean,
    ) {
        // Downsample to roughly one point per 2px so long histories stay cheap and smooth.
        val stride = max(1, samples.size / max(1, width / 2))
        val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
        for (i in samples.indices) {
            if (i % stride != 0 && i != samples.lastIndex) continue
            val v = pick(samples[i])
            if (v.isNaN()) continue
            xs.add(xOf(samples[i].time)); ys.add(yOf(v))
        }
        val n = xs.size
        if (n == 0) return

        path.reset(); fillPath.reset()
        path.moveTo(xs[0], ys[0])
        // Catmull-Rom spline as cubic Béziers; control-point heights are clamped between the
        // neighbouring points so the curve never overshoots a reading.
        for (i in 0 until n - 1) {
            val x0 = xs[max(i - 1, 0)]; val y0 = ys[max(i - 1, 0)]
            val x1 = xs[i]; val y1 = ys[i]
            val x2 = xs[i + 1]; val y2 = ys[i + 1]
            val x3 = xs[min(i + 2, n - 1)]; val y3 = ys[min(i + 2, n - 1)]
            val lowY = min(y1, y2); val highY = max(y1, y2)
            val c1x = x1 + (x2 - x0) / 6f
            val c1y = (y1 + (y2 - y0) / 6f).coerceIn(lowY, highY)
            val c2x = x2 - (x3 - x1) / 6f
            val c2y = (y2 - (y3 - y1) / 6f).coerceIn(lowY, highY)
            path.cubicTo(c1x, c1y, c2x, c2y, x2, y2)
        }
        if (withFill) {
            fillPath.set(path)
            fillPath.lineTo(xs[n - 1], bottom); fillPath.lineTo(xs[0], bottom); fillPath.close()
            fill.shader = LinearGradient(
                0f, ys.min(), 0f, bottom,
                (color and 0x00FFFFFF) or (0x55 shl 24), color and 0x00FFFFFF, Shader.TileMode.CLAMP,
            )
            c.drawPath(fillPath, fill)
        }
        line.color = color
        c.drawPath(path, line)
        // Marker on the live end of the line.
        chip.color = color
        c.drawCircle(xs[n - 1], ys[n - 1], dp(3f), chip)
    }

    private fun durationLabel(ms: Long): String {
        val sec = ms / 1000
        return when {
            sec < 60 -> "${sec}s"
            sec < 3600 -> "${sec / 60}m"
            else -> "60m"
        }
    }
}
