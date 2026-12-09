package com.ehmarquez.ehoverlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Foreground service that owns the floating overlay window, samples temperatures every
 * [SAMPLE_MS] and keeps up to an hour of history.
 */
class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private lateinit var reader: TempReader
    private val history = TempHistory()
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var root: FrameLayout
    private lateinit var pill: PillView
    private lateinit var expanded: ExpandedView
    private lateinit var params: WindowManager.LayoutParams
    private var isExpanded = false

    private val tick = object : Runnable {
        override fun run() {
            val s = reader.read()
            history.add(s)
            pill.update(s)
            if (isExpanded) { expanded.cpuSource = reader.cpuSource; expanded.update(history.snapshot()) }
            handler.postDelayed(this, SAMPLE_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)!!
        reader = TempReader(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startInForeground()
        if (!::root.isInitialized) {
            if (!Settings.canDrawOverlays(this)) {
                stopSelf()
                return START_NOT_STICKY
            }
            addOverlay()
            running = true
            handler.post(tick)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        if (::root.isInitialized && root.isAttachedToWindow) wm.removeView(root)
        running = false
        super.onDestroy()
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)!!
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Temperature overlay", NotificationManager.IMPORTANCE_MIN)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(Icon.createWithBitmap(Style.thermometerBitmap(this)))
            .setContentTitle("Temperature overlay is on")
            .setContentText("Tap the floating pill to see the last hour of temps.")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addOverlay() {
        pill = PillView(this)
        expanded = ExpandedView(this).apply { visibility = View.GONE }
        root = FrameLayout(this).apply {
            addView(pill, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
            addView(expanded, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }

        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt(KEY_X, Style.dp(this@OverlayService, 12f).toInt())
            y = prefs.getInt(KEY_Y, Style.dp(this@OverlayService, 120f).toInt())
        }

        root.setOnTouchListener(DragListener())
        wm.addView(root, params)
    }

    private fun toggle(x: Float, y: Float) {
        if (isExpanded && expanded.hitClose(x, y)) {
            stopSelf()
            return
        }
        isExpanded = !isExpanded
        if (isExpanded) { expanded.cpuSource = reader.cpuSource; expanded.update(history.snapshot()) }
        pill.visibility = if (isExpanded) View.GONE else View.VISIBLE
        expanded.visibility = if (isExpanded) View.VISIBLE else View.GONE
        root.post { clampToScreen() }
    }

    private fun clampToScreen() {
        val dm = resources.displayMetrics
        params.x = params.x.coerceIn(0, maxOf(0, dm.widthPixels - root.width))
        params.y = params.y.coerceIn(0, maxOf(0, dm.heightPixels - root.height))
        if (root.isAttachedToWindow) wm.updateViewLayout(root, params)
    }

    /** Drags the window; a touch that doesn't move past the touch slop counts as a tap. */
    private inner class DragListener : View.OnTouchListener {
        private val slop = ViewConfiguration.get(this@OverlayService).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = params.x; startY = params.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        wm.updateViewLayout(root, params)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        clampToScreen()
                        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                            .putInt(KEY_X, params.x).putInt(KEY_Y, params.y).apply()
                    } else {
                        toggle(e.x, e.y)
                    }
                }
            }
            return true
        }
    }

    companion object {
        const val ACTION_STOP = "com.ehmarquez.ehoverlay.STOP"
        private const val CHANNEL = "overlay"
        private const val NOTIF_ID = 1
        private const val PREFS = "overlay"
        private const val KEY_X = "x"
        private const val KEY_Y = "y"
        const val SAMPLE_MS = 2000L

        @Volatile
        var running = false
            private set
    }
}
