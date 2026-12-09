package com.ehmarquez.ehoverlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Power chart: watts on the left axis, amps on the right (amps = watts / the average voltage).
 * Above the zero line the battery is charging, below it the phone is using power. Touch and drag
 * to read the exact values at a point.
 */
class PowerChartView(context: Context) : View(context) {

    /** One plotted point. [x] is in the same units as the domain passed to [setData]. */
    class Pt(val x: Double, val w: Double, val a: Double, val label: String, val gapBefore: Boolean)

    private var pts: List<Pt> = emptyList()
    private var xMin = 0.0
    private var xMax = 1.0
    private var vAvg = 3.9
    private var xLabel: (Double) -> String = { "" }
    private var sel = -1

    /** True while a finger is on the chart; the screen skips refreshes meanwhile. */
    var touching = false
        private set

    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Style.GRID; strokeWidth = dp(1f) }
    private val zero = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Style.TEXT_DIM; strokeWidth = dp(1.2f) }
    private val axis = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Style.REGULAR; textSize = dp(10f); color = Style.TEXT_DIM
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(2f); strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND; color = Style.WARM
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Style.WARM }
    private val tipBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color_TIP }
    private val tipText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Style.BOLD; textSize = dp(11f); color = Style.TEXT
    }
    private val path = Path()
    private val fillPath = Path()
    private val rect = RectF()

    private fun dp(v: Float) = Style.dp(context, v)

    fun setData(points: List<Pt>, xMin: Double, xMax: Double, vAvg: Double, xLabel: (Double) -> String) {
        if (points.size != pts.size) sel = -1
        pts = points
        this.xMin = xMin
        this.xMax = if (xMax > xMin) xMax else xMin + 1
        this.vAvg = if (vAvg > 0.5) vAvg else 3.9
        this.xLabel = xLabel
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, dp(250f).toInt())
    }

    private val left get() = dp(40f)
    private val right get() = width - dp(38f)
    private val top get() = dp(18f)
    private val bottom get() = height - dp(24f)

    private fun xOf(x: Double) = left + (right - left) * ((x - xMin) / (xMax - xMin)).toFloat()

    private fun niceStep(raw: Double): Double {
        if (raw <= 0) return 1.0
        val mag = 10.0.pow(floor(log10(raw)))
        val n = raw / mag
        return mag * when {
            n <= 1 -> 1.0
            n <= 2 -> 2.0
            n <= 5 -> 5.0
            else -> 10.0
        }
    }

    override fun onDraw(c: Canvas) {
        val l = left; val r = right; val t = top; val b = bottom
        axis.textAlign = Paint.Align.LEFT
        c.drawText("W", dp(4f), t - dp(5f), axis)
        axis.textAlign = Paint.Align.RIGHT
        c.drawText("A", width - dp(4f), t - dp(5f), axis)

        if (pts.isEmpty()) {
            axis.textAlign = Paint.Align.CENTER
            c.drawText("No data yet", (l + r) / 2f, (t + b) / 2f, axis)
            return
        }
        var lo = min(0.0, pts.minOf { it.w })
        var hi = max(0.0, pts.maxOf { it.w })
        if (hi - lo < 1.0) hi = lo + 1.0
        val step = niceStep((hi - lo) / 4)
        lo = floor(lo / step) * step
        hi = ceil(hi / step) * step
        if (hi <= lo) hi = lo + step
        fun yOf(w: Double) = b - (b - t) * ((w - lo) / (hi - lo)).toFloat()
        val zeroY = yOf(0.0)

        // Grid with watts on the left and amps on the right.
        val decimals = if (step < 1) 1 else 0
        var g = lo
        while (g <= hi + step / 2) {
            val y = yOf(g)
            c.drawLine(l, y, r, y, if (abs(g) < step / 100) zero else grid)
            axis.textAlign = Paint.Align.RIGHT
            c.drawText(String.format("%.${decimals}f", g), l - dp(4f), y + dp(3.5f), axis)
            axis.textAlign = Paint.Align.LEFT
            c.drawText(String.format("%.1f", g / vAvg), r + dp(4f), y + dp(3.5f), axis)
            g += step
        }
        // X labels.
        axis.textAlign = Paint.Align.LEFT
        c.drawText(xLabel(xMin), l, b + dp(16f), axis)
        axis.textAlign = Paint.Align.CENTER
        c.drawText(xLabel((xMin + xMax) / 2), (l + r) / 2f, b + dp(16f), axis)
        axis.textAlign = Paint.Align.RIGHT
        c.drawText(xLabel(xMax), r, b + dp(16f), axis)

        // Segments, split where the data has gaps.
        path.reset()
        var segStart = 0
        for (i in pts.indices) {
            val gap = pts[i].gapBefore
            if (i > 0 && gap) {
                drawSegment(c, segStart, i - 1, zeroY, ::yOf)
                segStart = i
            }
        }
        drawSegment(c, segStart, pts.lastIndex, zeroY, ::yOf)
        c.drawPath(path, line)

        // Selection readout.
        if (sel in pts.indices) {
            val p = pts[sel]
            val px = xOf(p.x); val py = yOf(p.w)
            grid.color = Style.TEXT_DIM
            c.drawLine(px, t, px, b, grid)
            grid.color = Style.GRID
            c.drawCircle(px, py, dp(4f), dot)
            val tw = tipText.measureText(p.label)
            val bx = (px - tw / 2 - dp(8f)).coerceIn(dp(2f), width - tw - dp(18f))
            rect.set(bx, t + dp(2f), bx + tw + dp(16f), t + dp(24f))
            c.drawRoundRect(rect, dp(8f), dp(8f), tipBg)
            c.drawText(p.label, bx + dp(8f), t + dp(17f), tipText)
        }
    }

    private fun drawSegment(c: Canvas, from: Int, to: Int, zeroY: Float, yOf: (Double) -> Float) {
        if (to < from) return
        if (to == from) {
            val p = pts[from]
            c.drawCircle(xOf(p.x), yOf(p.w), dp(2f), dot)
            return
        }
        fillPath.reset()
        fillPath.moveTo(xOf(pts[from].x), zeroY)
        for (i in from..to) {
            val x = xOf(pts[i].x); val y = yOf(pts[i].w)
            fillPath.lineTo(x, y)
            if (i == from) path.moveTo(x, y) else path.lineTo(x, y)
        }
        fillPath.lineTo(xOf(pts[to].x), zeroY)
        fillPath.close()
        // Green above zero (charging), coral below (using power).
        c.save()
        c.clipRect(left, top, right, zeroY)
        fill.color = (Style.COOL and 0x00FFFFFF) or (0x44 shl 24)
        c.drawPath(fillPath, fill)
        c.restore()
        c.save()
        c.clipRect(left, zeroY, right, bottom)
        fill.color = (Style.CPU and 0x00FFFFFF) or (0x44 shl 24)
        c.drawPath(fillPath, fill)
        c.restore()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                touching = true
                var best = -1
                var bestD = Float.MAX_VALUE
                for (i in pts.indices) {
                    val d = abs(xOf(pts[i].x) - e.x)
                    if (d < bestD) { bestD = d; best = i }
                }
                sel = best
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touching = false
        }
        return true
    }

    private companion object {
        const val Color_TIP = 0xEE232838.toInt()
    }
}
