package com.stellariumclone

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity(), SensorEventListener {

    private lateinit var sky: SkyView
    private lateinit var timeLabel: TextView
    private lateinit var locLabel: TextView
    private lateinit var infoPanel: LinearLayout
    private lateinit var infoText: TextView
    private lateinit var searchBox: EditText
    private lateinit var resultsBox: LinearLayout
    private lateinit var speedBtn: Button
    private lateinit var playBtn: Button
    private val toggleBtns = HashMap<String, Button>()

    private var simMs: Long = System.currentTimeMillis()
    private var playing = false
    private var speed = 60.0 // simulated seconds per real second
    private var selected: SkyObj? = null
    private var lastTick = System.currentTimeMillis()

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var tick: Runnable

    private var sensorManager: SensorManager? = null
    private var rotSensor: Sensor? = null
    private var accelSensor: Sensor? = null
    private var magSensor: Sensor? = null
    private val accelVec = FloatArray(3); private var hasAccel = false
    private val magVec = FloatArray(3); private var hasMag = false
    private var lastSensorMs = 0L
    @Volatile private var downloadCancelled = false
    private val lastR = FloatArray(9)
    @Volatile private var hasR = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.statusBarColor = Color.rgb(6, 8, 20)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(6, 8, 20))
        }

        // --- top bar ---
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(4))
        }
        val title = TextView(this).apply {
            text = "✦ Stellarium"
            textSize = 19f; setTextColor(Color.rgb(255, 210, 110))
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        timeLabel = TextView(this).apply {
            textSize = 13f; setTextColor(Color.rgb(205, 220, 255))
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        top.addView(title); top.addView(timeLabel)
        root.addView(top)

        val sub = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), 0, dp(10), dp(4))
            gravity = Gravity.CENTER_VERTICAL
        }
        locLabel = TextView(this).apply {
            text = "Greenwich  51.48°N 0.00°"; textSize = 12f; setTextColor(Color.rgb(150, 170, 210))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val gpsBtn = makeBtn("📍 GPS")
        gpsBtn.setOnClickListener { requestLocation() }
        val updateBtn = makeBtn("⬆ Update")
        updateBtn.setOnClickListener { checkForUpdate(auto = false) }
        val infoBtn = makeBtn("ⓘ")
        infoBtn.setOnClickListener { showCredits() }
        sub.addView(locLabel); sub.addView(gpsBtn); sub.addView(space(dp(6))); sub.addView(updateBtn)
        sub.addView(space(dp(6))); sub.addView(infoBtn)
        root.addView(sub)

        // --- search ---
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(2), dp(10), dp(6))
        }
        searchBox = EditText(this).apply {
            hint = "Search star, planet, constellation, Messier…"
            setHintTextColor(Color.rgb(120, 135, 170))
            setTextColor(Color.WHITE); textSize = 14f
            background = roundedBg(Color.rgb(18, 24, 46))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            isSingleLine = true
        }
        searchBox.setOnEditorActionListener { _, _, _ -> doSearch(); true }
        val goBtn = makeBtn("Go")
        goBtn.setOnClickListener { doSearch() }
        searchRow.addView(searchBox); searchRow.addView(space(dp(6))); searchRow.addView(goBtn)
        root.addView(searchRow)

        resultsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(10), dp(4))
            visibility = View.GONE
        }
        root.addView(resultsBox)

        // --- sky ---
        sky = SkyView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        sky.onSelect = { obj ->
            selected = obj
            if (obj == null) infoPanel.visibility = View.GONE else updateInfo()
        }
        sky.onUserPan = {
            setToggle("Motion", false); sky.motionMode = false
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        loadCalibration()
        sky.onCalibrateRequest = { calibratePointing() }
        val skyFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        skyFrame.addView(sky)
        val zoomCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun zbtn(txt: String, act: () -> Unit): Button {
            val b = makeBtn(txt)
            b.textSize = 16f
            b.setPadding(dp(4), dp(4), dp(4), dp(4))
            b.setOnClickListener { act() }
            return b
        }
        zoomCol.addView(zbtn("+") { sky.fovDeg = (sky.fovDeg / 1.7f).coerceIn(0.03f, 120f); sky.invalidate() })
        zoomCol.addView(space(dp(6)))
        zoomCol.addView(zbtn("−") { sky.fovDeg = (sky.fovDeg * 1.7f).coerceIn(0.03f, 120f); sky.invalidate() })
        zoomCol.addView(space(dp(6)))
        zoomCol.addView(zbtn("⌂") { sky.fovDeg = 65f; sky.invalidate() })
        val zlp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        zlp.gravity = Gravity.BOTTOM or Gravity.END
        zlp.setMargins(0, 0, dp(8), dp(8))
        zoomCol.layoutParams = zlp
        skyFrame.addView(zoomCol)
        root.addView(skyFrame)

        // --- info panel ---
        infoPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedBg(Color.rgb(14, 18, 38))
            setPadding(dp(12), dp(8), dp(8), dp(8))
            visibility = View.GONE
        }
        infoText = TextView(this).apply {
            textSize = 14f; setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = makeBtn("✕")
        closeBtn.setOnClickListener { selected = null; sky.selected = null; infoPanel.visibility = View.GONE; sky.invalidate() }
        infoPanel.addView(infoText); infoPanel.addView(closeBtn)
        root.addView(infoPanel)

        // --- time controls ---
        val trow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(6), dp(8), dp(2))
            gravity = Gravity.CENTER
        }
        fun tbtn(txt: String, act: () -> Unit): Button {
            val b = makeBtn(txt); b.setOnClickListener { act() }; return b
        }
        trow.addView(tbtn("◀ 1h") { jumpHours(-1.0) })
        playBtn = tbtn("▶") { playing = !playing; playBtn.text = if (playing) "⏸" else "▶"; lastTick = System.currentTimeMillis() }
        trow.addView(space(dp(6))); trow.addView(playBtn)
        trow.addView(space(dp(6)))
        trow.addView(tbtn("1h ▶") { jumpHours(1.0) })
        trow.addView(space(dp(6)))
        trow.addView(tbtn("Now") { simMs = System.currentTimeMillis(); playing = false; playBtn.text = "▶"; speed = 60.0; speedBtn.text = "60×" })
        trow.addView(space(dp(6)))
        speedBtn = makeBtn("60×")
        speedBtn.setOnClickListener {
            speed = when (speed) { 60.0 -> 3600.0; 3600.0 -> 86400.0; else -> 60.0 }
            speedBtn.text = when (speed) { 3600.0 -> "3600×"; 86400.0 -> "1day/s"; else -> "60×" }
            if (!playing) { playing = true; playBtn.text = "⏸" }
            lastTick = System.currentTimeMillis()
        }
        trow.addView(speedBtn)
        root.addView(trow)

        // --- toggles ---
        val toggles = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(4), dp(8), dp(10))
            gravity = Gravity.CENTER
        }
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val tNames = listOf("Constellations", "Labels", "Grid", "Messier", "Motion", "Night")
        for ((i, n) in tNames.withIndex()) {
            if (i > 0) toggles.addView(space(dp(6)))
            val b = makeBtn(n); b.textSize = 12f
            b.setOnClickListener { onToggle(n, b) }
            toggleBtns[n] = b
            toggles.addView(b)
        }
        toggles.addView(space(dp(6)))
        val calibrateBtn = makeBtn("⊹ Calibrate")
        calibrateBtn.textSize = 12f
        calibrateBtn.setOnClickListener { calibratePointing() }
        calibrateBtn.setOnLongClickListener { resetCalibration(); true }
        toggles.addView(calibrateBtn)
        scroller.addView(toggles)
        root.addView(scroller)
        setToggle("Constellations", true); setToggle("Labels", true); setToggle("Messier", true)

        setContentView(root)

        // 118k-star catalog + texture decode off the UI thread.
        Thread {
            val cat = Catalog(); cat.load(applicationContext)
            runOnUiThread { sky.catalog = cat; sky.invalidate() }
        }.start()

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        rotSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        magSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

        tick = object : Runnable {
            override fun run() {
                val now = System.currentTimeMillis()
                val dt = (now - lastTick) / 1000.0; lastTick = now
                if (playing) simMs += (speed * dt * 1000).toLong()
                sky.timeMs = simMs
                val df = SimpleDateFormat("d MMM yyyy  HH:mm:ss", Locale.getDefault())
                timeLabel.text = df.format(Date(simMs)) + if (playing) "  •  ${speedLabel()}" else ""
                if (selected != null) updateInfo()
                sky.invalidate()
                handler.postDelayed(this, 250)
            }
        }
        handler.post(tick)
        // Quietly check once on launch; only interrupts if an update exists.
        handler.postDelayed({ checkForUpdate(auto = true) }, 1500)
    }

    private fun speedLabel(): String = when (speed) { 3600.0 -> "3600×"; 86400.0 -> "1 day/s"; else -> "60×" }

    private fun jumpHours(h: Double) {
        simMs += (h * 3600_000).toLong()
        playing = false; playBtn.text = "▶"; lastTick = System.currentTimeMillis()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun space(w: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(w, 1) }

    private fun roundedBg(color: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color); cornerRadius = dp(10).toFloat()
            setStroke(dp(1), Color.rgb(45, 60, 105))
        }
    }

    private fun makeBtn(txt: String): Button {
        return Button(this).apply {
            text = txt; textSize = 12f; setTextColor(Color.WHITE)
            background = roundedBg(Color.rgb(24, 32, 62))
            isAllCaps = false
            setPadding(dp(10), dp(4), dp(10), dp(4))
            minHeight = 0; minimumHeight = 0
        }
    }

    private fun setToggle(name: String, on: Boolean) {
        val b = toggleBtns[name] ?: return
        b.background = roundedBg(if (on) Color.rgb(122, 88, 18) else Color.rgb(24, 32, 62))
        b.setTextColor(if (on) Color.rgb(255, 220, 150) else Color.WHITE)
    }

    private fun isOn(name: String): Boolean {
        val b = toggleBtns[name] ?: return false
        return b.currentTextColor == Color.rgb(255, 220, 150)
    }

    private fun onToggle(name: String, btn: Button) {
        val nowOn = !isOn(name)
        setToggle(name, nowOn)
        when (name) {
            "Constellations" -> sky.showConstellations = nowOn
            "Labels" -> sky.showLabels = nowOn
            "Grid" -> sky.showGrid = nowOn
            "Messier" -> sky.showMessier = nowOn
            "Night" -> sky.nightMode = nowOn
            "Motion" -> {
                sky.motionMode = nowOn
                if (nowOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (nowOn && rotSensor == null && accelSensor == null)
                    Toast.makeText(this, "No motion sensor on this device", Toast.LENGTH_SHORT).show()
                if (nowOn) Toast.makeText(this,
                    "Motion on: select a target, point the scope at it, then double-tap the sky (or tap Calibrate)",
                    Toast.LENGTH_LONG).show()
            }
        }
        sky.invalidate()
    }

    private fun updateInfo() {
        val obj = selected ?: return
        // live position for moving bodies
        val jd = Astro.julianDate(simMs)
        var ra = obj.raDeg; var dec = obj.decDeg; var mag = obj.mag; var extra = obj.detail
        when (obj.kind) {
            "Planet" -> Astro.planetPositions(jd).firstOrNull { it.name == obj.name }?.let {
                ra = it.raDeg; dec = it.decDeg; mag = it.mag; extra = "Distance ${"%.2f".format(it.distAU)} AU from Earth"
            }
            "Sun" -> Astro.sunPos(jd).let { ra = it.raDeg; dec = it.decDeg; mag = it.mag }
            "Moon" -> Astro.moonPos(jd).let { ra = it.raDeg; dec = it.decDeg; mag = it.mag; extra = "Illuminated ${"%.0f".format(it.illum.coerceIn(0.0,1.0)*100)}%" }
        }
        // keep sky reticle in sync for bodies
        if (obj.kind == "Planet" || obj.kind == "Sun" || obj.kind == "Moon") {
            selected = obj.copy(raDeg = ra, decDeg = dec, mag = mag)
            sky.selected = selected
        }
        val aa = Astro.altAzDeg(ra, dec, jd, sky.latDeg, sky.lonDeg)
        val altTxt = if (aa[0] >= 0) "${Astro.fmtAngle(aa[0])} ↑" else "${Astro.fmtAngle(-aa[0])} ↓ (below horizon)"
        val sb = StringBuilder()
        sb.append("${obj.name}"); if (obj.kind.isNotEmpty()) sb.append("  •  ${obj.kind}")
        sb.append("\nMag ${"%.1f".format(mag)}   RA ${Astro.fmtRA(ra)}   Dec ${Astro.fmtDec(dec)}")
        sb.append("\nAlt ${altTxt}   Az ${Astro.fmtAngle(aa[1])} ${Astro.compass(aa[1])}")
        if (extra.isNotEmpty()) sb.append("\n$extra")
        infoText.text = sb.toString()
        infoPanel.visibility = View.VISIBLE
    }

    private fun doSearch() {
        val q = searchBox.text.toString().trim().lowercase()
        resultsBox.removeAllViews()
        if (q.isEmpty()) { resultsBox.visibility = View.GONE; return }
        val cat = sky.catalog ?: return
        val jd = Astro.julianDate(simMs)
        val results = ArrayList<Pair<String, () -> SkyObj>>()

        for (p in Astro.planetPositions(jd)) if (p.name.lowercase().startsWith(q) || p.name.lowercase().contains(q))
            results.add(p.name to { SkyObj(p.name, "Planet", p.raDeg, p.decDeg, p.mag, "Distance ${"%.2f".format(p.distAU)} AU") })
        if ("sun".startsWith(q) || q == "sun") { val s = Astro.sunPos(jd); results.add("Sun" to { SkyObj("Sun", "Sun", s.raDeg, s.decDeg, s.mag, "") }) }
        if ("moon".startsWith(q) || q == "moon") { val m = Astro.moonPos(jd); results.add("Moon" to { SkyObj("Moon", "Moon", m.raDeg, m.decDeg, m.mag, "Illuminated ${"%.0f".format(m.illum*100)}%") }) }
        for (c in cat.constellations) if (c.name.lowercase().contains(q) || c.abbr.lowercase() == q)
            results.add("${c.name} constellation" to { SkyObj(c.name, "Constellation", c.labelRa, c.labelDec, 0.0, "IAU constellation ${c.abbr}") })
        for (d in cat.dsos) if (d.name.lowercase().contains(q))
            results.add(d.name to { SkyObj(d.name, "Deep-sky object", d.raDeg, d.decDeg, d.mag, "${d.type} in ${d.cst}") })
        for (s in cat.stars) {
            if (results.size >= 40) break
            if (s.name.isNotEmpty() && s.name.lowercase().startsWith(q))
                results.add(s.name to { SkyObj(s.name, "Star", s.raDeg, s.decDeg, s.mag, "Constellation ${s.cst} • HIP ${s.hip}", s.hip) })
        }
        val shown = results.sortedBy { it.first.length }.take(8)
        if (shown.isEmpty()) {
            val tv = TextView(this).apply { text = "No matches for “${searchBox.text}”"; setTextColor(Color.rgb(170,180,210)); textSize = 13f }
            resultsBox.addView(tv)
        } else {
            for ((label, make) in shown) {
                val tv = TextView(this).apply {
                    text = "  $label"; setTextColor(Color.rgb(200,225,255)); textSize = 15f
                    setPadding(dp(6), dp(8), dp(6), dp(8))
                    background = roundedBg(Color.rgb(18, 24, 46))
                    val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    lp.bottomMargin = dp(4); layoutParams = lp
                    setOnClickListener {
                        val obj = make()
                        sky.timeMs = simMs
                        sky.centerOnRaDec(obj.raDeg, obj.decDeg)
                        selected = obj; sky.selected = obj
                        updateInfo()
                        resultsBox.visibility = View.GONE
                        searchBox.clearFocus()
                    }
                }
                resultsBox.addView(tv)
            }
        }
        resultsBox.visibility = View.VISIBLE
    }

    private fun requestLocation() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            applyLocation()
        } else {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 42)
        }
    }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(req, perms, grants)
        if (req == 42) {
            if (grants.isNotEmpty() && grants[0] == PackageManager.PERMISSION_GRANTED) applyLocation()
            else Toast.makeText(this, "Location permission denied — using Greenwich", Toast.LENGTH_SHORT).show()
        }
    }

    private fun applyLocation() {
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            var loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            if (loc == null) loc = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            if (loc != null) {
                sky.latDeg = loc.latitude; sky.lonDeg = loc.longitude
                val ns = if (loc.latitude >= 0) "N" else "S"; val ew = if (loc.longitude >= 0) "E" else "W"
                locLabel.text = "%.2f°%s  %.2f°%s".format(kotlin.math.abs(loc.latitude), ns, kotlin.math.abs(loc.longitude), ew)
                Toast.makeText(this, "Location updated", Toast.LENGTH_SHORT).show()
            } else Toast.makeText(this, "No last-known location yet — enable GPS once", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Location unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        val sm = sensorManager ?: return
        rotSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        if (rotSensor == null) {
            accelSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            magSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        }
    }

    override fun onPause() {
        super.onPause()
        sensorManager?.unregisterListener(this)
    }

    override fun onSensorChanged(ev: SensorEvent) {
        // Always track the latest device orientation matrix: calibration needs
        // it even while Motion mode is off.
        val r = FloatArray(9)
        var ok = false
        when (ev.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> { SensorManager.getRotationMatrixFromVector(r, ev.values); ok = true }
            Sensor.TYPE_ACCELEROMETER -> { System.arraycopy(ev.values, 0, accelVec, 0, 3); hasAccel = true }
            Sensor.TYPE_MAGNETIC_FIELD -> { System.arraycopy(ev.values, 0, magVec, 0, 3); hasMag = true }
        }
        if (!ok && hasAccel && hasMag) {
            ok = SensorManager.getRotationMatrix(r, null, accelVec, magVec)
        }
        if (!ok) return
        System.arraycopy(r, 0, lastR, 0, 9); hasR = true

        if (!sky.motionMode) return
        val now = System.currentTimeMillis()
        if (now - lastSensorMs < 50) return
        lastSensorMs = now
        // Pointing in world (E,N,U): R * T, where T is the device-frame pointing
        // vector (default: out of the phone's back; Calibrate sets it for mounts).
        val t = sky.motionDeviceVector
        val wx = r[0] * t[0] + r[1] * t[1] + r[2] * t[2]
        val wy = r[3] * t[0] + r[4] * t[1] + r[5] * t[2]
        val wz = r[6] * t[0] + r[7] * t[1] + r[8] * t[2]
        val n = kotlin.math.sqrt(wx * wx + wy * wy + wz * wz)
        if (n < 1e-6) return
        val target = doubleArrayOf(wx / n, wy / n, wz / n)
        val cur = sky.sensorCenter
        if (cur == null) {
            sky.sensorCenter = target
        } else {
            val a = 0.45
            sky.sensorCenter = Astro.normalize(doubleArrayOf(
                cur[0] + a * (target[0] - cur[0]),
                cur[1] + a * (target[1] - cur[1]),
                cur[2] + a * (target[2] - cur[2])))
        }
        sky.invalidate()
    }

    // ---------- motion calibration (phone mounted on a telescope) ----------

    private fun currentRaDec(obj: SkyObj, jd: Double): DoubleArray {
        return when (obj.kind) {
            "Planet" -> Astro.planetPositions(jd).firstOrNull { it.name == obj.name }
                ?.let { doubleArrayOf(it.raDeg, it.decDeg) } ?: doubleArrayOf(obj.raDeg, obj.decDeg)
            "Sun" -> { val s = Astro.sunPos(jd); doubleArrayOf(s.raDeg, s.decDeg) }
            "Moon" -> { val m = Astro.moonPos(jd); doubleArrayOf(m.raDeg, m.decDeg) }
            else -> doubleArrayOf(obj.raDeg, obj.decDeg)
        }
    }

    /** Measure the fixed device-frame pointing vector T = R^T * W, where W is
     *  the selected target's direction in the world. Works for any rigid mount
     *  orientation (phone flat on the tube, screen sideways, upside down...).
     *  Stored across launches. Long-press Calibrate resets it. */
    private fun calibratePointing() {
        val sel = selected
        if (sel == null) {
            Toast.makeText(this,
                "Tap a bright star or planet first, point the scope at it, then tap Calibrate",
                Toast.LENGTH_LONG).show()
            return
        }
        if (!hasR) {
            Toast.makeText(this, "Waiting for motion sensors… move the phone a little", Toast.LENGTH_SHORT).show()
            return
        }
        val jd = Astro.julianDate(simMs)
        val rd = currentRaDec(sel, jd)
        val aa = Astro.altAzDeg(rd[0], rd[1], jd, sky.latDeg, sky.lonDeg)
        if (aa[0] < 1.0) {
            Toast.makeText(this, "${sel.name} is below the horizon", Toast.LENGTH_SHORT).show()
            return
        }
        val w = Astro.horizonVector(aa[0], aa[1])
        val tx = lastR[0] * w[0] + lastR[3] * w[1] + lastR[6] * w[2]
        val ty = lastR[1] * w[0] + lastR[4] * w[1] + lastR[7] * w[2]
        val tz = lastR[2] * w[0] + lastR[5] * w[1] + lastR[8] * w[2]
        sky.motionDeviceVector = Astro.normalize(doubleArrayOf(tx, ty, tz))
        getSharedPreferences("sensor", Context.MODE_PRIVATE).edit()
            .putFloat("tx", sky.motionDeviceVector[0].toFloat())
            .putFloat("ty", sky.motionDeviceVector[1].toFloat())
            .putFloat("tz", sky.motionDeviceVector[2].toFloat())
            .apply()
        Toast.makeText(this,
            "Calibrated to ${sel.name} ✓ — the sky now follows where the scope points",
            Toast.LENGTH_LONG).show()
    }

    private fun resetCalibration() {
        sky.motionDeviceVector = doubleArrayOf(0.0, 0.0, -1.0)
        getSharedPreferences("sensor", Context.MODE_PRIVATE).edit()
            .remove("tx").remove("ty").remove("tz").apply()
        Toast.makeText(this, "Calibration reset (pointing = out of phone's back)", Toast.LENGTH_SHORT).show()
    }

    private fun loadCalibration() {
        val p = getSharedPreferences("sensor", Context.MODE_PRIVATE)
        if (p.contains("tx")) {
            sky.motionDeviceVector = Astro.normalize(doubleArrayOf(
                p.getFloat("tx", 0f).toDouble(),
                p.getFloat("ty", 0f).toDouble(),
                p.getFloat("tz", -1f).toDouble()))
        }
    }

    private fun showCredits() {
        AlertDialog.Builder(this)
            .setTitle("Astralis — data & textures")
            .setMessage("Sky background: Axel Mellinger all-sky panorama via NOAA Science on a Sphere (real survey imagery, galactic coordinates).\n\n" +
                "Planet, Sun and Moon maps: Solar System Scope surface textures, rendered as rotating textured spheres with IAU poles.\n\n" +
                "Stars: HYG database (CC BY-SA 4.0, Hipparcos-based, to mag 12.5) merged with the Yale Bright Star Catalog.\n\n" +
                "Constellation lines: Stellarium modern IAU definitions. Positions: NASA JPL planetary elements; lunar theory after Schlyter.")
            .setPositiveButton("OK", null)
            .show()
    }

    // ---------- in-app updater (GitHub Releases) ----------

    private fun checkForUpdate(auto: Boolean) {
        if (BuildConfig.GITHUB_OWNER.contains("YOUR_") || BuildConfig.GITHUB_REPO.isBlank()) {
            if (!auto) Toast.makeText(this, "Updates not linked to a GitHub repo yet", Toast.LENGTH_SHORT).show()
            return
        }
        val progress: AlertDialog? = if (auto) null else AlertDialog.Builder(this)
            .setTitle("Checking for updates")
            .setMessage("Contacting GitHub Releases…")
            .setCancelable(false)
            .create().also { it.show() }
        Thread {
            try {
                val info = Updater.fetchLatest(BuildConfig.GITHUB_OWNER, BuildConfig.GITHUB_REPO)
                runOnUiThread {
                    progress?.dismiss()
                    when {
                        info == null -> if (!auto)
                            Toast.makeText(this, "No releases published yet", Toast.LENGTH_SHORT).show()
                        !Updater.isNewer(info.version, BuildConfig.VERSION_NAME) -> if (!auto)
                            Toast.makeText(this, "You're up to date (v${BuildConfig.VERSION_NAME})", Toast.LENGTH_SHORT).show()
                        else -> showUpdateDialog(info)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    progress?.dismiss()
                    if (!auto) Toast.makeText(this, "Update check failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun showUpdateDialog(info: Updater.ReleaseInfo) {
        val notes = info.notes.trim()
        val sizeTxt = if (info.sizeBytes > 0) "\n\nDownload size: ${"%.1f".format(info.sizeBytes / 1_000_000.0)} MB" else ""
        val msg = "Version ${info.version} is available (you have v${BuildConfig.VERSION_NAME})." +
            (if (notes.isNotEmpty()) "\n\n" + notes.take(600) else "") + sizeTxt
        val builder = AlertDialog.Builder(this)
            .setTitle("Update available")
            .setMessage(msg)
            .setNegativeButton("Later", null)
        if (info.apkUrl != null) {
            builder.setPositiveButton("Update now") { _, _ -> startDownload(info) }
        } else {
            builder.setPositiveButton("Open releases page") { _, _ -> openReleasesPage(info) }
        }
        builder.show()
    }

    private fun startDownload(info: Updater.ReleaseInfo) {
        val url = info.apkUrl ?: run { openReleasesPage(info); return }
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this)
                .setTitle("Allow installs to update")
                .setMessage("Android requires permission for this app to install updates. Allow “Install unknown apps” for Stellarium Clone, then tap Update again.")
                .setPositiveButton("Open settings") { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:$packageName")))
                    } catch (e: Exception) {
                        Toast.makeText(this, "Couldn't open settings: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("Later", null)
                .show()
            return
        }
        downloadCancelled = false
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = 0
        }
        val pct = TextView(this).apply { text = "Downloading v${info.version}…"; setTextColor(Color.WHITE); textSize = 13f }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(bar); addView(pct)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Downloading update")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> downloadCancelled = true }
            .create()
        dialog.show()
        val destFile = File(cacheDir, "updates/update.apk")
        Thread {
            var ok = false
            var error: Exception? = null
            try {
                ok = Updater.download(url, destFile, { downloadCancelled }) { p ->
                    runOnUiThread {
                        if (p >= 0) { bar.progress = p; pct.text = "Downloading v${info.version}…  $p%" }
                    }
                }
            } catch (e: Exception) {
                error = e
            }
            runOnUiThread {
                dialog.dismiss()
                when {
                    error != null -> Toast.makeText(this, "Download failed: ${error!!.message}", Toast.LENGTH_LONG).show()
                    ok -> installApk(destFile)
                    else -> {
                        destFile.delete()
                        Toast.makeText(this, "Download cancelled", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }.start()
    }

    private fun installApk(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
            }
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't open installer: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun openReleasesPage(info: Updater.ReleaseInfo) {
        val page = info.pageUrl.ifBlank {
            "https://github.com/${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO}/releases"
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page)))
        } catch (e: Exception) {
            Toast.makeText(this, "Couldn't open browser: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
