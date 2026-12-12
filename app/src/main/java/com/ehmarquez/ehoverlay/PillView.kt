package com.ehmarquez.ehoverlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * Compact view: a ring gauge for the first selected reading, then one value column per selected
 * reading that this phone can provide. Scaled by the size setting (100% = original size).
 */
class PillView(context: Context) : View(context) {

    private var sample: TempSample? = null
    private var items: List<Sensor> = Sensor.values().toList()
    private var vis: List<Sensor> = items
    private var scale = 1f

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Style.BG }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(1f); color = Style.BG_EDGE
    }
    private val ringTrack = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(3.5f); color = Style.GRID
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(3.5f); strokeCap = Paint.Cap.ROUND
    }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Style.BOLD; textSize = dp(17f); color = Style.TEXT
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Style.REGULAR; textSize = dp(9.5f); color = Style.TEXT_DIM; letterSpacing = 0.12f
    }
    private val ringText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Style.BOLD; textSize = dp(9f); textAlign = Paint.Align.CENTER
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private fun dp(v: Float) = Style.dp(context, v)

    /** Applies which readings to show and the size (percent of the original). */
    fun configure(items: List<Sensor>, sizePct: Int) {
        this.items = items
        scale = sizePct / 100f
        recompute()
        requestLayout()
        invalidate()
    }

    fun update(s: TempSample) {
        sample = s
        val before = vis.size
        recompute()
        if (vis.size != before) requestLayout()
        invalidate()
    }

    /** Selected readings the phone can actually provide (before the first reading, all selected). */
    private fun recompute() {
        val s = sample
        val avail = if (s == null) items else items.filter { !s.value(it).isNaN() }
        vis = if (avail.isEmpty()) items.take(1) else avail
    }

    private fun baseWidth() = dp(44f + 2f + 58f * vis.size + 8f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((baseWidth() * scale).toInt(), (dp(44f) * scale).toInt())
    }

    override fun onDraw(c: Canvas) {
        val w = width / scale
        val h = height / scale
        c.save()
        c.scale(scale, scale)

        val r = h / 2f
        rect.set(dp(0.5f), dp(0.5f), w - dp(0.5f), h - dp(0.5f))
        c.drawRoundRect(rect, r, r, bg)
        c.drawRoundRect(rect, r, r, edge)

        val s = sample
        val first = vis.first()
        val firstVal = s?.value(first) ?: Float.NaN
        val firstColor = first.color(firstVal)

        // Ring gauge for the first reading.
        val cx = r
        val cy = r
        val rr = r - dp(8f)
        rect.set(cx - rr, cy - rr, cx + rr, cy + rr)
        c.drawArc(rect, 120f, 300f, false, ringTrack)
        if (!firstVal.isNaN()) {
            val frac = ((firstVal - first.ringLo) / (first.ringHi - first.ringLo)).coerceIn(0.03f, 1f)
            ring.color = firstColor
            c.drawArc(rect, 120f, 300f * frac, false, ring)
        }
        ringText.color = firstColor
        c.drawText(first.short, cx, cy + dp(3f), ringText)

        // One column per reading.
        var x = h + dp(2f)
        for ((i, sensor) in vis.withIndex()) {
            val v = s?.value(sensor) ?: Float.NaN
            if (i > 0) {
                dot.color = Style.GRID
                c.drawRect(x - dp(8f), dp(12f), x - dp(7f), h - dp(12f), dot)
            }
            c.drawText(sensor.label, x, dp(16f), small)
            big.color = if (i == 0) Style.TEXT else sensor.color(v)
            c.drawText(Style.fmt(v, sensor.decimals), x, dp(34f), big)
            x += dp(58f)
        }

        // Overall level dot (worst of the shown readings) at the right edge.
        val status = Style.overall(vis) { s?.value(it) ?: Float.NaN }
        if (status >= 0) {
            dot.color = Style.levelColor(status)
            c.drawCircle(w - dp(12f), dp(12f), dp(3f), dot)
        }
        c.restore()
    }
}
