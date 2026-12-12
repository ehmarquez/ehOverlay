package com.ehmarquez.ehoverlay

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface

/** Shared colours and helpers for the overlay. */
object Style {
    val BG = Color.argb(214, 14, 17, 26)
    val BG_EDGE = Color.argb(90, 120, 220, 255)
    val TEXT = Color.rgb(236, 241, 250)
    val TEXT_DIM = Color.argb(150, 210, 220, 235)
    val GRID = Color.argb(40, 255, 255, 255)
    val BATTERY = Color.rgb(64, 214, 255)   // cyan
    val CPU = Color.rgb(255, 122, 89)       // coral
    val SKIN = Color.rgb(190, 140, 255)     // violet

    val COOL = Color.rgb(72, 230, 160)
    val WARM = Color.rgb(255, 196, 64)
    val HOT = Color.rgb(255, 82, 82)

    val BOLD: Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    val REGULAR: Typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)

    fun dp(ctx: Context, v: Float): Float = v * ctx.resources.displayMetrics.density

    /** Colour for a battery temperature. */
    fun batteryColor(t: Float): Int = when {
        t.isNaN() -> TEXT_DIM
        t < 38f -> COOL
        t < 43f -> WARM
        else -> HOT
    }

    /** Colour for a CPU temperature. */
    fun cpuColor(t: Float): Int = when {
        t.isNaN() -> TEXT_DIM
        t < 60f -> COOL
        t < 75f -> WARM
        else -> HOT
    }

    /** Colour for a device surface (skin) temperature. */
    fun skinColor(t: Float): Int = when {
        t.isNaN() -> TEXT_DIM
        t < 38f -> COOL
        t < 42f -> WARM
        else -> HOT
    }

    /** The app's own comfort level for a reading: 0 cool, 1 warm, 2 toasty, -1 unknown. */
    fun level(sensor: Sensor, t: Float): Int {
        if (t.isNaN()) return -1
        return when (sensor.color(t)) { COOL -> 0; WARM -> 1; else -> 2 }
    }

    fun levelColor(level: Int): Int = when (level) {
        0 -> COOL
        1 -> WARM
        2 -> HOT
        else -> TEXT_DIM
    }

    fun levelLabel(level: Int): String = when (level) {
        0 -> "Cool"
        1 -> "Warm"
        2 -> "Toasty"
        else -> ""
    }

    /** Worst level among the given sensors' readings. */
    fun overall(sensors: List<Sensor>, value: (Sensor) -> Float): Int =
        sensors.maxOfOrNull { level(it, value(it)) } ?: -1

    fun fmt(t: Float, decimals: Int = 1): String =
        if (t.isNaN()) "--" else if (decimals == 0) "${Math.round(t)}°" else String.format("%.1f°", t)
}

/** Small white thermometer used as the notification icon (drawn in code, no resources needed). */
fun Style.thermometerBitmap(ctx: Context): android.graphics.Bitmap {
    val size = dp(ctx, 24f).toInt()
    val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    val u = size / 24f
    c.drawRoundRect(9.5f * u, 2f * u, 14.5f * u, 15f * u, 2.5f * u, 2.5f * u, p)
    c.drawCircle(12f * u, 17f * u, 5f * u, p)
    return bmp
}
