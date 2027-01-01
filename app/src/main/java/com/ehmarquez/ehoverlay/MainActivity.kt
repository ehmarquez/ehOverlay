package com.ehmarquez.ehoverlay

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.Locale

/** Setup screen: overlay permission, start / hide / stop, and all settings. */
class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var permButton: Button
    private lateinit var toggleButton: Button
    private lateinit var hideButton: Button
    private lateinit var autoCheck: CheckBox
    private lateinit var exemptButton: Button
    private lateinit var settings: Settings
    private lateinit var skinSpinner: Spinner
    private var skinKeys: List<String> = listOf("auto")
    private var populating = false
    private var tab = 0
    private lateinit var selectTab: (Int) -> Unit
    private lateinit var batteryScreen: BatteryScreen

    private fun dp(v: Float) = Style.dp(this, v).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        window.setBackgroundDrawable(ColorDrawable(BG))
        window.statusBarColor = BG
        window.navigationBarColor = BG

        permButton = makeButton().apply {
            setOnClickListener {
                startActivity(
                    Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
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
        hideButton = makeButton().apply {
            setOnClickListener {
                val action = if (OverlayService.hidden) OverlayService.ACTION_SHOW else OverlayService.ACTION_HIDE
                startService(Intent(this@MainActivity, OverlayService::class.java).setAction(action))
                postDelayed({ refresh() }, 400)
            }
        }
        status = text("", 14f, Style.TEXT_DIM)
        autoCheck = CheckBox(this).apply {
            text = "Auto-start recording when charging"
            setTextColor(Style.TEXT)
            buttonTintList = ColorStateList.valueOf(Style.BATTERY)
            isChecked = settings.autoStartCharging
            setOnCheckedChangeListener { _, checked ->
                settings.autoStartCharging = checked
                AutoStart.sync(this@MainActivity)
                refresh()
            }
        }
        exemptButton = makeButton().apply {
            text = "Allow unrestricted battery use (for auto-start)"
            setOnClickListener {
                startActivity(
                    Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                )
            }
        }
        AutoStart.sync(this)

        val reader = TempReader(this)
        val skinOk = reader.skinAvailable()

        // ---- Overlay tab
        val overlayPage = page().apply {
            addView(TextView(this@MainActivity).apply {
                text = "ehOverlay"
                typeface = Style.BOLD
                setTextColor(Style.TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            })
            addView(
                text(
                    "Live phone temperatures in a floating pill. The chart keeps up to the last hour, " +
                        "even while the overlay is hidden.", 15f, Style.TEXT_DIM,
                ),
                lp(top = 8f),
            )
            addView(permButton, lp(top = 28f, height = 52f))
            addView(toggleButton, lp(top = 12f, height = 52f))
            addView(hideButton, lp(top = 12f, height = 52f))
            addView(status, lp(top = 16f))
            addView(autoCheck, lp(top = 20f))
            addView(
                hint("Recording starts hidden when you plug in and stops when you unplug, so charging " +
                    "sessions are captured even if you forget to start the overlay. Stopping recording " +
                    "manually while plugged in overrides this until the next unplug."),
                lp(),
            )
            addView(exemptButton, lp(top = 12f, height = 48f))
        }

        // ---- Display tab
        val displayPage = page().apply {
            addView(label("Pill shows"), lp())
            addView(sensorChecks(settings.pillItems, skinOk) { settings.pillItems = it }, lp())
            addView(label("Chart plots (up to ${Settings.MAX_ITEMS})"), lp(top = 16f))
            addView(sensorChecks(settings.chartItems, skinOk) { settings.chartItems = it }, lp())

            addView(label("Chart time window"), lp(top = 16f))
            addView(
                radioRow(Settings.WINDOWS, "m", settings.windowMin) { settings.windowMin = it },
                lp(),
            )
            addView(hint("The app always records the last 60 minutes; this only changes what the chart shows."), lp())

            val sizeLabel = label("Pill size: ${settings.sizePct}%")
            addView(sizeLabel, lp(top = 16f))
            addView(SeekBar(this@MainActivity).apply {
                max = Settings.SIZE_MAX - Settings.SIZE_MIN
                progress = settings.sizePct - Settings.SIZE_MIN
                progressTintList = ColorStateList.valueOf(Style.BATTERY)
                thumbTintList = ColorStateList.valueOf(Style.BATTERY)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                        val pct = p + Settings.SIZE_MIN
                        sizeLabel.text = "Pill size: $pct%"
                        if (fromUser) settings.sizePct = pct
                    }
                    override fun onStartTrackingTouch(sb: SeekBar) {}
                    override fun onStopTrackingTouch(sb: SeekBar) {}
                })
            }, lp(top = 4f))
            addView(hint("100% is the original size."), lp())
        }

        // ---- Sensors tab
        val sensorsPage = page().apply {
            addView(label("Surface sensor"), lp())
            skinSpinner = Spinner(this@MainActivity).apply {
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                        if (!populating && pos in skinKeys.indices) settings.skinSensor = skinKeys[pos]
                    }
                    override fun onNothingSelected(p: AdapterView<*>?) {}
                }
            }
            addView(skinSpinner, lp(top = 4f))
            addView(
                hint("Auto picks the sensor closest to the outside of the phone. Pick one to match another app's reading."),
                lp(),
            )

            addView(label("Recording interval while hidden"), lp(top = 16f))
            addView(
                radioRow(Settings.INTERVALS, "s", settings.hiddenSec) { settings.hiddenSec = it },
                lp(),
            )
            addView(hint("While the overlay is showing it records every 2s. A longer interval uses less battery."), lp())

            addView(makeButton().apply {
                text = "Clear history"
                setOnClickListener {
                    if (OverlayService.running) {
                        startService(Intent(this@MainActivity, OverlayService::class.java).setAction(OverlayService.ACTION_CLEAR))
                    } else {
                        File(filesDir, OverlayService.HISTORY_FILE).delete()
                    }
                    Toast.makeText(this@MainActivity, "History cleared", Toast.LENGTH_SHORT).show()
                }
            }, lp(top = 24f, height = 48f))

            addView(header("Sensors this phone exposes"), lp(top = 32f))
            val zones = TempReader.listZones()
            val lines = zones.map { "${it.first}: ${String.format("%.1f", it.second)}°" }
            if (lines.isEmpty()) {
                addView(
                    text("No thermal sensors are readable by apps on this phone. Only battery temperature is available.", 12f, Style.TEXT_DIM),
                    lp(top = 8f),
                )
            } else {
                val shown = 5
                val list = text("", 12f, Style.TEXT_DIM)
                val toggle = text("", 14f, Style.BATTERY).apply {
                    typeface = Style.BOLD
                    setPadding(0, dp(10f), 0, dp(10f))
                }
                var expanded = false
                fun update() {
                    list.text = (if (expanded) lines else lines.take(shown)).joinToString("\n")
                    toggle.text = if (expanded) "Show less ▴" else "Show all ${lines.size} ▾"
                    toggle.visibility = if (lines.size > shown) View.VISIBLE else View.GONE
                }
                toggle.setOnClickListener { expanded = !expanded; update() }
                update()
                addView(list, lp(top = 8f))
                addView(toggle, lp())
            }
            addView(
                hint(
                    "Surface temperature uses a skin-type sensor when one is listed above (e.g. skin-therm). " +
                        "If yours has a differently named one, tell the developer."
                ),
                lp(top = 8f),
            )
        }

        // ---- Battery tab
        batteryScreen = BatteryScreen(this)
        val batteryPage = batteryScreen.build()

        val pages = listOf(overlayPage.scrolled(), displayPage.scrolled(), sensorsPage.scrolled(), batteryPage)
        val names = listOf("Overlay", "Display", "Sensors", "Battery")
        val holder = FrameLayout(this)
        for (v in pages) holder.addView(v)
        val tabLabels = ArrayList<TextView>()
        val tabLines = ArrayList<View>()
        val bar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val barRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(barRow, LinearLayout.LayoutParams(-1, -2))
        // One thin divider under the whole strip; the active tab gets a thicker accent line over it.
        bar.addView(View(this).apply { setBackgroundColor(CARD) }, LinearLayout.LayoutParams(-1, dp(1f)))
        selectTab = { i ->
            tab = i
            for ((j, v) in pages.withIndex()) v.visibility = if (j == i) View.VISIBLE else View.GONE
            for (j in tabLabels.indices) {
                tabLabels[j].setTextColor(if (j == i) Style.BATTERY else Style.TEXT_DIM)
                tabLines[j].setBackgroundColor(if (j == i) Style.BATTERY else 0)
            }
            if (i == 3) batteryScreen.onResume() else batteryScreen.onPause()
        }
        for ((i, n) in names.withIndex()) {
            val label = TextView(this).apply {
                text = n
                gravity = Gravity.CENTER
                typeface = Style.BOLD
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            }
            val line = View(this)
            tabLabels.add(label)
            tabLines.add(line)
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setOnClickListener { selectTab(i) }
                addView(label, LinearLayout.LayoutParams(-1, dp(46f)))
                addView(line, LinearLayout.LayoutParams(-1, dp(3f)))
            }
            barRow.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        selectTab(savedInstanceState?.getInt("tab") ?: 0)

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(bar, LinearLayout.LayoutParams(-1, -2))
            addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
        })

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private var exportCallback: ((Uri) -> Unit)? = null

    /** Asks the user where to save an export file, then hands back the chosen URI. */
    fun requestExport(onPicked: (Uri) -> Unit) {
        exportCallback = onPicked
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/csv"
            putExtra(Intent.EXTRA_TITLE, "ehOverlay-sessions.csv")
        }
        startActivityForResult(intent, 42)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 42 && resultCode == RESULT_OK) {
            data?.data?.let { uri -> exportCallback?.invoke(uri) }
        }
        exportCallback = null
    }

    override fun onResume() {
        super.onResume()
        populateSkin()
        refresh()
        if (tab == 3) batteryScreen.onResume()
    }

    override fun onPause() {
        batteryScreen.onPause()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab)
    }

    /** Lists every readable thermal sensor with its live temperature. */
    private fun populateSkin() {
        val grouped = LinkedHashMap<String, MutableList<Float>>()
        for ((type, t) in TempReader.listZones()) grouped.getOrPut(type.lowercase()) { ArrayList() }.add(t)
        skinKeys = listOf("auto") + grouped.keys
        val labels = listOf("Auto") +
            grouped.map { (k, v) -> "$k  —  ${String.format(Locale.US, "%.1f", v.average())}°" }
        populating = true
        skinSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        skinSpinner.setSelection(skinKeys.indexOf(settings.skinSensor).coerceAtLeast(0))
        populating = false
    }

    private fun refresh() {
        val canDraw = AndroidSettings.canDrawOverlays(this)
        val running = OverlayService.running
        val hidden = OverlayService.hidden
        permButton.isEnabled = !canDraw
        permButton.text = if (canDraw) "✓ Display over other apps allowed" else "Allow display over other apps (for the pill)"
        // Recording works without overlay permission; only the pill needs it.
        toggleButton.text = if (running) "Stop recording" else "Start recording"
        hideButton.visibility = if (running && canDraw) View.VISIBLE else View.GONE
        hideButton.text = if (hidden) "Show overlay" else "Hide overlay (keeps recording)"
        val exempt = getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) == true
        exemptButton.visibility = if (settings.autoStartCharging && !exempt) View.VISIBLE else View.GONE
        status.text = when {
            running && hidden -> "Recording in the background (overlay hidden). Charging sessions are being captured."
            running -> "Recording. Drag the pill anywhere. Tap it to open the chart, tap the chart to shrink it " +
                "back. Long-press the pill, or tap — on the chart, to hide it. × stops everything."
            settings.autoStartCharging -> "Not recording. Auto-start is on: recording begins when you plug in" +
                (if (exempt) "." else " (allow unrestricted battery use below so Android lets it start).")
            else -> "Not recording — charging sessions will be missed until you start recording or enable auto-start."
        }
    }

    // ---- small UI helpers -------------------------------------------------------------------

    private fun sensorChecks(selected: List<Sensor>, skinOk: Boolean, onChange: (List<Sensor>) -> Unit): LinearLayout {
        val boxes = LinkedHashMap<Sensor, CheckBox>()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (sensor in Sensor.values()) {
            val usable = sensor != Sensor.SKIN || skinOk
            val box = CheckBox(this).apply {
                text = when (sensor) {
                    Sensor.BATTERY -> "Battery"
                    Sensor.CPU -> "CPU (if the phone exposes it)"
                    Sensor.SKIN -> if (usable) "Surface (skin) temperature" else "Surface (skin): not available on this phone"
                }
                setTextColor(if (usable) Style.TEXT else Style.TEXT_DIM)
                buttonTintList = ColorStateList.valueOf(sensor.accent)
                isEnabled = usable
                isChecked = usable && sensor in selected
            }
            boxes[sensor] = box
            col.addView(box)
        }
        var reverting = false
        for ((sensor, box) in boxes) {
            box.setOnCheckedChangeListener { _, _ ->
                if (reverting) return@setOnCheckedChangeListener
                val chosen = Sensor.values().filter { boxes[it]!!.isChecked }
                if (chosen.isEmpty() || chosen.size > Settings.MAX_ITEMS) {
                    // Keep at least one and at most MAX_ITEMS. Guard the flip-back instead of
                    // removing the listener, which would leave this checkbox dead afterwards.
                    reverting = true
                    box.isChecked = !box.isChecked
                    reverting = false
                    return@setOnCheckedChangeListener
                }
                onChange(chosen)
            }
        }
        return col
    }

    private fun radioRow(values: List<Int>, suffix: String, selected: Int, onPick: (Int) -> Unit): RadioGroup {
        val group = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val ids = HashMap<Int, Int>()
        for (v in values) {
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = "$v$suffix"
                setTextColor(Style.TEXT)
                buttonTintList = ColorStateList.valueOf(Style.BATTERY)
                setPadding(dp(4f), 0, dp(14f), 0)
            }
            ids[rb.id] = v
            group.addView(rb)
            if (v == selected) group.check(rb.id)
        }
        group.setOnCheckedChangeListener { _, id -> ids[id]?.let(onPick) }
        return group
    }

    private fun text(t: String, sp: Float, color: Int) = TextView(this).apply {
        text = t
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
    }

    private fun header(t: String) = text(t, 22f, Style.TEXT).apply { typeface = Style.BOLD }
    private fun label(t: String) = text(t, 15f, Style.TEXT).apply { typeface = Style.BOLD }
    private fun hint(t: String) = text(t, 12f, Style.TEXT_DIM)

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

    private fun page() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24f), dp(16f), dp(24f), dp(32f))
    }

    private fun LinearLayout.scrolled(): View = ScrollView(this@MainActivity).apply { addView(this@scrolled) }

    private fun rounded(color: Int, radiusDp: Float = 26f) = GradientDrawable().apply {
        cornerRadius = Style.dp(this@MainActivity, radiusDp)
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
