package com.ehmarquez.ehoverlay

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Setup screen: grant the overlay permission, then start/stop the floating overlay. */
class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var permButton: Button
    private lateinit var toggleButton: Button

    private fun dp(v: Float) = Style.dp(this, v).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG
        window.navigationBarColor = BG

        val title = TextView(this).apply {
            text = "ehOverlay"
            typeface = Style.BOLD
            setTextColor(Style.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
        }
        val intro = TextView(this).apply {
            text = "Live phone temperatures in a floating pill. Battery temperature works on every " +
                "phone; CPU temperature shows when your phone exposes it to apps. The chart keeps the last hour."
            setTextColor(Style.TEXT_DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        permButton = makeButton().apply {
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }
        toggleButton = makeButton().apply {
            setOnClickListener {
                if (OverlayService.running) {
                    startService(Intent(this@MainActivity, OverlayService::class.java).setAction(OverlayService.ACTION_STOP))
                } else {
                    startForegroundService(Intent(this@MainActivity, OverlayService::class.java))
                }
                postDelayed({ refresh() }, 400)
            }
        }
        status = TextView(this).apply {
            setTextColor(Style.TEXT_DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            fitsSystemWindows = true
            setPadding(dp(24f), dp(56f), dp(24f), dp(24f))
            addView(title)
            addView(intro, lp(top = 8f))
            addView(permButton, lp(top = 32f, height = 52f))
            addView(toggleButton, lp(top = 12f, height = 52f))
            addView(status, lp(top = 20f))
        }
        setContentView(root)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val canDraw = Settings.canDrawOverlays(this)
        permButton.isEnabled = !canDraw
        permButton.text = if (canDraw) "✓ Display over other apps allowed" else "1. Allow display over other apps"
        toggleButton.isEnabled = canDraw
        toggleButton.text = if (OverlayService.running) "Stop overlay" else "2. Start overlay"
        status.text = when {
            !canDraw -> "ehOverlay needs permission to draw over other apps."
            OverlayService.running -> "Overlay running. Drag the pill anywhere. Tap it to open the chart, tap the chart to " +
                "shrink it back, or tap × to close the overlay."
            else -> "Ready. Start the overlay, then drag the pill anywhere."
        }
    }

    private fun makeButton() = Button(this).apply {
        isAllCaps = false
        setTextColor(BG)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        stateListAnimator = null
        background = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), rounded(CARD))
            addState(intArrayOf(), rounded(Style.BATTERY))
        }
        gravity = Gravity.CENTER
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        cornerRadius = Style.dp(this@MainActivity, 26f)
        setColor(color)
    }

    private fun lp(top: Float = 0f, height: Float = -1f) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        if (height < 0) LinearLayout.LayoutParams.WRAP_CONTENT else dp(height),
    ).apply { topMargin = dp(top) }

    private companion object {
        const val BG = 0xFF0E111A.toInt()
        const val CARD = 0xFF232838.toInt()
    }
}
