package com.ehmarquez.ehoverlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * Compact view: a ring gauge for battery temperature, the battery value, and the CPU value
 * when the phone exposes it. Tap to expand.
 */
class PillView(context: Context) : View(context) {

    private var sample: TempSample? = null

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

    fun update(s: TempSample) {
        val oldCpu = sample?.cpu?.isNaN()
        sample = s
        if (oldCpu != s.cpu.isNaN()) requestLayout()
        invalidate()
    }

    private val hasCpu get() = sample?.cpu?.isNaN() == false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = dp(if (hasCpu) 168f else 112f)
        setMeasuredDimension(w.toInt(), dp(44f).toInt())
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2f
        rect.set(dp(0.5f), dp(0.5f), w - dp(0.5f), h - dp(0.5f))
        c.drawRoundRect(rect, r, r, bg)
        c.drawRoundRect(rect, r, r, edge)

        val s = sample
        val bat = s?.battery ?: Float.NaN
        val batColor = Style.batteryColor(bat)

        // Ring gauge: 20°C..50°C mapped onto 300° of arc.
        val cx = r
        val cy = r
        val rr = r - dp(8f)
        rect.set(cx - rr, cy - rr, cx + rr, cy + rr)
        c.drawArc(rect, 120f, 300f, false, ringTrack)
        if (!bat.isNaN()) {
            val frac = ((bat - 20f) / 30f).coerceIn(0.03f, 1f)
            ring.color = batColor
            c.drawArc(rect, 120f, 300f * frac, false, ring)
        }
        ringText.color = batColor
        c.drawText("BAT", cx, cy + dp(3f), ringText)

        // Battery value.
        var x = h + dp(2f)
        c.drawText("BATTERY", x, dp(16f), small)
        big.color = Style.TEXT
        c.drawText(Style.fmt(bat), x, dp(34f), big)

        if (hasCpu) {
            x += dp(58f)
            dot.color = Style.GRID
            c.drawRect(x - dp(8f), dp(12f), x - dp(7f), h - dp(12f), dot)
            c.drawText("CPU", x, dp(16f), small)
            big.color = Style.cpuColor(s!!.cpu)
            c.drawText(Style.fmt(s.cpu, 0), x, dp(34f), big)
        }

        // System thermal status dot at the right edge.
        val status = s?.thermalStatus ?: -1
        if (status >= 0) {
            dot.color = Style.statusColor(status)
            c.drawCircle(w - dp(12f), dp(12f), dp(3f), dot)
        }
    }
}
