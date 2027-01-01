package com.ehmarquez.ehoverlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import java.io.File
import kotlin.math.abs

/**
 * Foreground service that owns the floating overlay window and keeps recording temperatures,
 * even while the overlay is hidden, so up to an hour of history is always available.
 */
class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private lateinit var reader: TempReader
    private lateinit var settings: Settings
    private lateinit var batteryReader: BatteryReader
    private val history = TempHistory()
    private val handler = Handler(Looper.getMainLooper())
    private val historyFile by lazy { File(filesDir, HISTORY_FILE) }
    private var lastSave = 0L

    private lateinit var root: FrameLayout
    private lateinit var pill: PillView
    private lateinit var expanded: ExpandedView
    private lateinit var params: WindowManager.LayoutParams
    private var isExpanded = false

    /** True when this run was auto-started by charging: stops itself on unplug. */
    private var autoStarted = false

    /** False when recording without overlay permission (no window, recording only). */
    private var overlayAdded = false

    // Must stay a field: SharedPreferences only holds a weak reference to its listeners.
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> applySettings() }

    private val tick = object : Runnable {
        override fun run() {
            val s = reader.read()
            history.add(s)
            val batt = batteryReader.read().copy(
                cpuC = s.cpuRaw.toDouble(),
                skinC = s.skin.toDouble(),
                thermalStatus = s.thermalStatus,
            )
            BatteryStore.record(batt)
            if (!batt.plugged) {
                AutoStart.setSuppressed(this@OverlayService, false)
                if (autoStarted) {
                    // Unplugged: the session is captured; stop and re-arm for the next plug-in.
                    stopSelf()
                    return
                }
            }
            if (!hidden && overlayAdded) {
                pill.update(s)
                if (isExpanded) refreshExpanded()
            }
            val now = System.currentTimeMillis()
            if (now - lastSave > SAVE_MS) {
                history.save(historyFile)
                BatteryStore.save()
                batteryReader.saveVotes()
                lastSave = now
            }
            handler.postDelayed(this, if (hidden) settings.hiddenSec * 1000L else Settings.VISIBLE_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)!!
        reader = TempReader(this)
        settings = Settings(this)
        batteryReader = BatteryReader(this, settings)
        BatteryStore.init(filesDir)
        hidden = false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                // A manual stop while plugged in wins over auto-start until the next unplug.
                if (AutoStart.isPlugged(this)) AutoStart.setSuppressed(this, true)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_HIDE, ACTION_SHOW, ACTION_CLEAR -> {
                if (!running) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                when (intent.action) {
                    ACTION_HIDE -> setHidden(true)
                    ACTION_SHOW -> { autoStarted = false; setHidden(false) }
                    else -> clearHistory()
                }
                return START_NOT_STICKY
            }
        }
        val auto = intent?.action == ACTION_START_AUTO
        startInForeground()
        if (!running) {
            autoStarted = auto
            history.load(historyFile, System.currentTimeMillis())
            // Recording does not need the overlay window; only the pill does.
            if (AndroidSettings.canDrawOverlays(this)) addOverlay()
            hidden = auto || !overlayAdded
            if (overlayAdded && hidden) root.visibility = View.GONE
            settings.prefs.registerOnSharedPreferenceChangeListener(prefListener)
            running = true
            handler.post(tick)
            startInForeground() // refresh the notification now that hidden is known
        } else if (!auto) {
            // Manual start while already recording (e.g. auto-started): show the pill.
            autoStarted = false
            setHidden(false)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::settings.isInitialized) settings.prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        if (::settings.isInitialized) {
            history.save(historyFile)
            BatteryStore.stop()
            batteryReader.saveVotes()
        }
        if (overlayAdded && root.isAttachedToWindow) wm.removeView(root)
        overlayAdded = false
        running = false
        hidden = false
        autoStarted = false
        // Re-arm the charging job for the next plug-in.
        runCatching { AutoStart.sync(this) }
        super.onDestroy()
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)!!
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Temperature overlay", NotificationManager.IMPORTANCE_MIN)
        )
        val icon = Icon.createWithBitmap(Style.thermometerBitmap(this))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        fun action(requestCode: Int, name: String, label: String) = Notification.Action.Builder(
            icon, label,
            PendingIntent.getService(
                this, requestCode, Intent(this, OverlayService::class.java).setAction(name),
                PendingIntent.FLAG_IMMUTABLE,
            ),
        ).build()
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(icon)
            .setContentTitle(
                when {
                    autoStarted -> "Recording charging session"
                    hidden -> "Temperature overlay is hidden"
                    else -> "Temperature overlay is on"
                }
            )
            .setContentText(
                when {
                    autoStarted -> "Auto-started on plug-in. Stops when you unplug."
                    hidden -> "Still recording every ${settings.hiddenSec}s. Tap Show to bring it back."
                    else -> "Tap the pill for the chart. Long-press the pill to hide it."
                }
            )
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(if (hidden) action(2, ACTION_SHOW, "Show") else action(2, ACTION_HIDE, "Hide"))
            .addAction(action(1, ACTION_STOP, "Stop"))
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
        pill.configure(settings.pillItems, settings.sizePct)
        expanded.configure(settings.chartItems, settings.windowMin)
        history.snapshot().lastOrNull()?.let { pill.update(it) }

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
        overlayAdded = true
    }

    /** Settings changed (from the app's settings screen): re-apply to the live overlay. */
    private fun applySettings() {
        if (!overlayAdded) return
        pill.configure(settings.pillItems, settings.sizePct)
        expanded.configure(settings.chartItems, settings.windowMin)
        if (isExpanded && !hidden) refreshExpanded()
        if (hidden) startInForeground() // the notification mentions the hidden interval
        handler.postDelayed({ clampToScreen() }, 150)
    }

    private fun refreshExpanded() {
        expanded.sources = sourcesText()
        expanded.update(history.snapshot())
    }

    private fun sourcesText(): String {
        val parts = ArrayList<String>()
        val chart = settings.chartItems
        if (Sensor.CPU in chart && reader.cpuSource.isNotEmpty()) parts.add("CPU: ${reader.cpuSource}")
        if (Sensor.SKIN in chart && reader.skinSource.isNotEmpty()) parts.add("Surface: ${reader.skinSource}")
        return parts.joinToString("  ·  ")
    }

    private fun setHidden(h: Boolean) {
        if (!h && !overlayAdded && AndroidSettings.canDrawOverlays(this)) addOverlay()
        if (hidden == h && (h || overlayAdded)) return
        hidden = h || !overlayAdded
        if (!overlayAdded) {
            startInForeground()
            return
        }
        if (h) {
            isExpanded = false
            pill.visibility = View.VISIBLE
            expanded.visibility = View.GONE
            root.visibility = View.GONE
        } else {
            root.visibility = View.VISIBLE
            history.snapshot().lastOrNull()?.let { pill.update(it) }
            handler.postDelayed({ clampToScreen() }, 150)
        }
        startInForeground()
        // Switch to the other polling rate right away.
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    private fun clearHistory() {
        history.clear()
        history.save(historyFile)
        if (isExpanded) refreshExpanded()
    }

    private fun toggle(x: Float, y: Float) {
        if (isExpanded) {
            when (expanded.hit(x, y)) {
                ExpandedView.HIT_CLOSE -> { stopSelf(); return }
                ExpandedView.HIT_HIDE -> { setHidden(true); return }
            }
        }
        isExpanded = !isExpanded
        if (isExpanded) refreshExpanded()
        pill.visibility = if (isExpanded) View.GONE else View.VISIBLE
        expanded.visibility = if (isExpanded) View.VISIBLE else View.GONE
        root.post { clampToScreen() }
    }

    private fun clampToScreen() {
        if (!::root.isInitialized || !root.isAttachedToWindow) return
        val dm = resources.displayMetrics
        params.x = params.x.coerceIn(0, maxOf(0, dm.widthPixels - root.width))
        params.y = params.y.coerceIn(0, maxOf(0, dm.heightPixels - root.height))
        wm.updateViewLayout(root, params)
    }

    /**
     * Drags the window. A touch that doesn't move past the touch slop is a tap; holding the pill
     * for [LONG_PRESS_MS] without moving hides the overlay.
     */
    private inner class DragListener : View.OnTouchListener {
        private val slop = ViewConfiguration.get(this@OverlayService).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false
        private var longPressed = false
        private val longPress = Runnable {
            if (!dragging && !isExpanded) {
                longPressed = true
                setHidden(true)
            }
        }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = params.x; startY = params.y
                    dragging = false
                    longPressed = false
                    handler.postDelayed(longPress, LONG_PRESS_MS)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        handler.removeCallbacks(longPress)
                    }
                    if (dragging) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        wm.updateViewLayout(root, params)
                    }
                }
                MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longPress)
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    if (longPressed) return true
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
        const val ACTION_HIDE = "com.ehmarquez.ehoverlay.HIDE"
        const val ACTION_SHOW = "com.ehmarquez.ehoverlay.SHOW"
        const val ACTION_CLEAR = "com.ehmarquez.ehoverlay.CLEAR"
        const val ACTION_START_AUTO = "com.ehmarquez.ehoverlay.START_AUTO"
        const val HISTORY_FILE = "history.csv"
        private const val CHANNEL = "overlay"
        private const val NOTIF_ID = 1
        private const val PREFS = "overlay"
        private const val KEY_X = "x"
        private const val KEY_Y = "y"
        private const val SAVE_MS = 60_000L
        private const val LONG_PRESS_MS = 700L

        @Volatile
        var running = false
            private set

        /** True while the overlay is hidden but the service keeps recording. */
        @Volatile
        var hidden = false
            private set
    }
}
