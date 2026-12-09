package com.ehmarquez.ehoverlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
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
        samples = history
        invalidate()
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

        val last = samples.lastOrNull()
        val hasCpu = samples.any { !it.cpu.isNaN() }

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
        drawChart(c, left, top, right, bottom, hasCpu)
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

    private fun drawChart(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, hasCpu: Boolean) {
        val all = samples.flatMap { listOfNotNull(it.battery.takeIf { v -> !v.isNaN() }, it.cpu.takeIf { v -> !v.isNaN() }) }
        if (samples.size < 2 || all.isEmpty()) {
            small.color = Style.TEXT_DIM
            small.textAlign = Paint.Align.CENTER
            c.drawText("Collecting data…", (left + right) / 2f, (top + bottom) / 2f, small)
            small.textAlign = Paint.Align.LEFT
            return
        }
        var lo = floor((all.min() - 1f) / 5f) * 5f
        var hi = ceil((all.max() + 1f) / 5f) * 5f
        if (hi - lo < 10f) hi = lo + 10f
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

        if (hasCpu) drawSeries(c, { it.cpu }, Style.CPU, ::xOf, ::yOf, bottom, false)
        drawSeries(c, { it.battery }, Style.BATTERY, ::xOf, ::yOf, bottom, true)
    }

    private fun drawSeries(
        c: Canvas, pick: (TempSample) -> Float, color: Int,
        xOf: (Long) -> Float, yOf: (Float) -> Float, bottom: Float, withFill: Boolean,
    ) {
        path.reset(); fillPath.reset()
        var started = false
        var firstX = 0f
        var lastX = 0f
        var minY = bottom
        // Downsample to roughly one point per pixel column.
        val stride = max(1, samples.size / max(1, width))
        for (i in samples.indices step stride) {
            val s = samples[i]
            val v = pick(s)
            if (v.isNaN()) continue
            val x = xOf(s.time)
            val y = yOf(v)
            minY = min(minY, y)
            if (!started) {
                path.moveTo(x, y); fillPath.moveTo(x, bottom); fillPath.lineTo(x, y)
                firstX = x; started = true
            } else {
                path.lineTo(x, y); fillPath.lineTo(x, y)
            }
            lastX = x
        }
        if (!started) return
        if (withFill) {
            fillPath.lineTo(lastX, bottom); fillPath.lineTo(firstX, bottom); fillPath.close()
            fill.shader = LinearGradient(
                0f, minY, 0f, bottom,
                (color and 0x00FFFFFF) or (0x55 shl 24), color and 0x00FFFFFF, Shader.TileMode.CLAMP,
            )
            c.drawPath(fillPath, fill)
        }
        line.color = color
        c.drawPath(path, line)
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
