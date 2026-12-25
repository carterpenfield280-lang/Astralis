package com.stellariumclone

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

class SkyView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    var catalog: Catalog? = null
    var timeMs: Long = System.currentTimeMillis()
    var latDeg: Double = 51.477
    var lonDeg: Double = 0.0
    var fovDeg: Float = 65f
    var centerAltDeg: Double = 40.0
    var centerAzDeg: Double = 180.0
    var showConstellations = true
    var showLabels = true
    var showGrid = false
    var showMessier = true
    var nightMode = false
    var motionMode = false
    var sensorCenter: DoubleArray? = null
    var selected: SkyObj? = null
    var onSelect: ((SkyObj?) -> Unit)? = null
    var onUserPan: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val hits = ArrayList<Pair<SkyObj, FloatArray>>()
    private val labelPts = ArrayList<FloatArray>()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    fun centerVector(): DoubleArray {
        val s = sensorCenter
        if (motionMode && s != null) return Astro.normalize(s.copyOf())
        return Astro.horizonVector(centerAltDeg, centerAzDeg)
    }

    fun setCenterAltAz(alt: Double, az: Double) {
        centerAltDeg = alt.coerceIn(-2.0, 89.0)
        centerAzDeg = Astro.norm360(az)
    }

    fun centerOnRaDec(ra: Double, dec: Double) {
        val jd = Astro.julianDate(timeMs)
        val aa = Astro.altAzDeg(ra, dec, jd, latDeg, lonDeg)
        setCenterAltAz(aa[0], aa[1])
        invalidate()
    }

    private class Projector(val w: Float, val h: Float, val c: DoubleArray,
                            val r: DoubleArray, val u: DoubleArray, val focal: Double) {
        // returns screen x,y in out[0],out[1]; false if behind/too far off-axis
        fun project(vh: DoubleArray, out: FloatArray): Boolean {
            val denom = vh[0]*c[0] + vh[1]*c[1] + vh[2]*c[2]
            if (denom < 0.08) return false
            val x = (vh[0]*r[0] + vh[1]*r[1] + vh[2]*r[2]) / denom
            val y = (vh[0]*u[0] + vh[1]*u[1] + vh[2]*u[2]) / denom
            out[0] = (w/2f + x * focal).toFloat()
            out[1] = (h/2f - y * focal).toFloat()
            return true
        }
    }

    private fun cross(a: DoubleArray, b: DoubleArray): DoubleArray =
        doubleArrayOf(a[1]*b[2]-a[2]*b[1], a[2]*b[0]-a[0]*b[2], a[0]*b[1]-a[1]*b[0])

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cat = catalog ?: return
        val w = width.toFloat(); val h = height.toFloat()
        if (w == 0f || h == 0f) return
        hits.clear(); labelPts.clear()

        val jd = Astro.julianDate(timeMs)
        val rot = Astro.Rot(Astro.lstDeg(jd, lonDeg), latDeg)
        val sun = Astro.sunPos(jd)
        val sunV = Astro.eqVector(sun.raDeg, sun.decDeg)
        val sunH = DoubleArray(3); rot.toHorizon(sunV, sunH)
        val sunAlt = Math.asin(sunH[2].coerceIn(-1.0, 1.0)) * Astro.R2D
        val starAlpha = when {
            nightMode -> 1f
            sunAlt > 2.0 -> 0.0f
            sunAlt > -12.0 -> ((2.0 - sunAlt) / 14.0).toFloat().coerceIn(0f, 1f)
            else -> 1f
        }

        val bgTop: Int; val bgBot: Int
        if (nightMode) { bgTop = Color.rgb(12, 2, 2); bgBot = Color.rgb(30, 4, 2) }
        else if (sunAlt > 0) { bgTop = Color.rgb(95, 150, 210); bgBot = Color.rgb(175, 205, 235) }
        else if (sunAlt > -12) {
            val f = ((-sunAlt) / 12.0).coerceIn(0.0, 1.0)
            bgTop = lerpColor(Color.rgb(95,150,210), Color.rgb(4,6,22), f)
            bgBot = lerpColor(Color.rgb(190,190,200), Color.rgb(16,18,44), f)
        } else { bgTop = Color.rgb(2, 4, 16); bgBot = Color.rgb(10, 14, 38) }

        paint.shader = LinearGradient(0f, 0f, 0f, h, bgTop, bgBot, Shader.TileMode.CLAMP)
        paint.style = Paint.Style.FILL
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        val c = centerVector()
        val azC = if (hypot(c[0], c[1]) > 1e-4) atan2(c[0], c[1]) else centerAzDeg * Astro.D2R
        val rVec = doubleArrayOf(cos(azC), -sin(azC), 0.0)
        val uVec = cross(rVec, c)
        val focal = (h / 2.0) / tan(fovDeg * Astro.D2R / 2.0)
        val proj = Projector(w, h, c, rVec, uVec, focal)
        val vh = DoubleArray(3)
        val sp = FloatArray(2)

        val lineColor = if (nightMode) Color.rgb(150, 40, 30) else Color.rgb(90, 140, 255)
        val labelColor = if (nightMode) Color.rgb(255, 90, 70) else Color.rgb(210, 225, 255)
        val dimLabel = if (nightMode) Color.rgb(200, 90, 70) else Color.rgb(150, 170, 220)

        // Milky Way band (faint glow dots)
        if (starAlpha > 0.25f) {
            paint.style = Paint.Style.FILL
            paint.color = if (nightMode) Color.argb(14, 255, 80, 60) else Color.argb(13, 200, 215, 255)
            for (v in cat.milkyWay) {
                rot.toHorizon(v, vh)
                if (vh[2] < 0) continue
                if (proj.project(vh, sp) && sp[0] > -30 && sp[0] < w+30 && sp[1] > -30 && sp[1] < h+30) {
                    canvas.drawCircle(sp[0], sp[1], dp(9f), paint)
                }
            }
        }

        if (showGrid) drawGrid(canvas, proj, w, h, lineColor)

        // Constellations
        if (showConstellations) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1.2f)
            paint.color = Color.argb(if (nightMode) 110 else 130, Color.red(lineColor), Color.green(lineColor), Color.blue(lineColor))
            val a = FloatArray(2); val b = FloatArray(2)
            for (con in cat.constellations) {
                for (line in con.lines) {
                    for (i in 0 until line.size - 1) {
                        val s1 = cat.starByHip[line[i]] ?: continue
                        val s2 = cat.starByHip[line[i+1]] ?: continue
                        rot.toHorizon(doubleArrayOf(s1.x, s1.y, s1.z), vh)
                        if (!proj.project(vh, a)) continue
                        rot.toHorizon(doubleArrayOf(s2.x, s2.y, s2.z), vh)
                        if (!proj.project(vh, b)) continue
                        if (hypot((a[0]-b[0]).toDouble(), (a[1]-b[1]).toDouble()) > max(w, h) * 1.2) continue
                        canvas.drawLine(a[0], a[1], b[0], b[1], paint)
                    }
                }
            }
            if (showLabels && fovDeg > 22f) {
                textPaint.color = dimLabel
                textPaint.textSize = dp(13f)
                textPaint.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                for (con in cat.constellations) {
                    val v = Astro.eqVector(con.labelRa, con.labelDec)
                    rot.toHorizon(v, vh)
                    if (vh[2] < 0.01) continue
                    if (proj.project(vh, sp) && sp[0] > 0 && sp[0] < w && sp[1] > 0 && sp[1] < h) {
                        val label = con.name.uppercase()
                        canvas.drawText(label, sp[0] - textPaint.measureText(label) / 2f, sp[1] - dp(10f), textPaint)
                    }
                }
            }
        }

        // Stars
        val limitMag = if (fovDeg > 60f) 6.2 else 6.5
        val nowSec = timeMs / 1000.0
        paint.style = Paint.Style.FILL
        textPaint.typeface = android.graphics.Typeface.DEFAULT
        for (st in cat.stars) {
            if (st.mag > limitMag) continue
            // equatorial -> horizon
            val c1 = st.x * rot.cosL + st.y * rot.sinL
            vh[0] = -st.x * rot.sinL + st.y * rot.cosL
            vh[1] = -c1 * rot.sinP + st.z * rot.cosP
            vh[2] = c1 * rot.cosP + st.z * rot.sinP
            if (vh[2] < -0.005) continue
            if (!proj.project(vh, sp)) continue
            val sx = sp[0]; val sy = sp[1]
            if (sx < -8 || sx > w + 8 || sy < -8 || sy > h + 8) continue
            var alpha = starAlpha
            if (nightMode) alpha = 1f
            if (alpha <= 0.01f) continue
            if (st.mag < 2.0) alpha *= (0.88f + 0.12f * sin(nowSec * 2.5 + st.hip * 0.37)).toFloat()
            val radius = when {
                st.mag < 0 -> dp(3.4f)
                st.mag < 1.5 -> dp(2.6f)
                st.mag < 3.0 -> dp(1.9f)
                st.mag < 4.5 -> dp(1.35f)
                else -> dp(0.95f)
            } * (if (fovDeg < 30f) 1.3f else 1f)
            paint.color = if (nightMode) nightStar(st) else st.color
            paint.alpha = (255 * alpha).toInt().coerceIn(0, 255)
            canvas.drawCircle(sx, sy, radius, paint)
            if (st.mag < 0.5 && alpha > 0.5f) { // diffraction spikes for brightest
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(1f)
                val L = radius * 4f
                canvas.drawLine(sx - L, sy, sx + L, sy, paint)
                canvas.drawLine(sx, sy - L, sx, sy + L, paint)
                paint.style = Paint.Style.FILL
            }
            val displayName = st.name
            val labelMag = if (fovDeg < 35f) 3.4 else 2.1
            if (showLabels && displayName.isNotEmpty() && st.mag < labelMag && alpha > 0.4f) {
                if (!labelOverlaps(sx, sy)) {
                    textPaint.color = labelColor
                    textPaint.alpha = (255 * alpha).toInt()
                    textPaint.textSize = dp(12f)
                    canvas.drawText(displayName, sx + dp(7f), sy - dp(5f), textPaint)
                    labelPts.add(floatArrayOf(sx, sy))
                }
            }
            if (st.mag < 3.5) {
                val nm = displayName.ifEmpty { "HIP ${st.hip}" }
                hits.add(SkyObj(nm, "Star", st.raDeg, st.decDeg, st.mag,
                    "Constellation ${st.cst}\nHIP ${st.hip}  •  B−V ${"%.2f".format(st.bv)}", st.hip) to floatArrayOf(sx, sy))
            }
        }
        paint.alpha = 255

        // Messier objects
        if (showMessier) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1.1f)
            textPaint.textSize = dp(11f)
            for (d in cat.dsos) {
                rot.toHorizon(doubleArrayOf(d.x, d.y, d.z), vh)
                if (vh[2] < 0) continue
                if (!proj.project(vh, sp)) continue
                val sx = sp[0]; val sy = sp[1]
                if (sx < -10 || sx > w + 10 || sy < -10 || sy > h + 10) continue
                val col = if (nightMode) Color.rgb(255, 120, 90) else Color.rgb(120, 230, 255)
                paint.color = col
                val s = dp(7f)
                val path = Path()
                path.moveTo(sx, sy - s); path.lineTo(sx + s, sy); path.lineTo(sx, sy + s); path.lineTo(sx - s, sy); path.close()
                canvas.drawPath(path, paint)
                hits.add(SkyObj(d.name, "Deep-sky object", d.raDeg, d.decDeg, d.mag,
                    "${typeName(d.type)} in ${d.cst}") to floatArrayOf(sx, sy))
                if (showLabels && (fovDeg < 55f || d.mag < 5.0)) {
                    textPaint.color = col
                    val short = d.name.substringBefore(" ")
                    canvas.drawText(short, sx + dp(9f), sy + dp(4f), textPaint)
                }
            }
        }

        // Sun and Moon
        drawSunMoon(canvas, proj, jd, rot, sun, bgTop, nightMode)

        // Planets
        val planets = Astro.planetPositions(jd)
        textPaint.textSize = dp(12f)
        for (p in planets) {
            val v = Astro.eqVector(p.raDeg, p.decDeg)
            rot.toHorizon(v, vh)
            if (vh[2] < -0.02) continue
            if (!proj.project(vh, sp)) continue
            val sx = sp[0]; val sy = sp[1]
            if (sx < -20 || sx > w + 20 || sy < -20 || sy > h + 20) continue
            val scale = (45f / fovDeg).coerceIn(0.7f, 2.0f)
            val rad = when (p.name) {
                "Jupiter" -> dp(6f); "Venus" -> dp(5f); "Saturn" -> dp(5.5f)
                "Mars" -> dp(3.5f); else -> dp(3f)
            } * scale
            paint.style = Paint.Style.FILL
            paint.color = if (nightMode) Color.rgb(255, 110, 80) else p.color
            canvas.drawCircle(sx, sy, rad, paint)
            paint.color = Color.argb(70, 255, 255, 255)
            canvas.drawCircle(sx - rad * 0.3f, sy - rad * 0.3f, rad * 0.45f, paint)
            if (p.name == "Saturn") {
                canvas.save()
                canvas.rotate(-18f, sx, sy)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(1.6f)
                paint.color = if (nightMode) Color.rgb(255, 130, 90) else Color.rgb(240, 220, 170)
                canvas.drawOval(sx - rad * 2.4f, sy - rad * 0.8f, sx + rad * 2.4f, sy + rad * 0.8f, paint)
                canvas.restore()
            }
            if (showLabels) {
                textPaint.color = if (nightMode) Color.rgb(255, 120, 90) else Color.WHITE
                canvas.drawText(p.name, sx + rad + dp(6f), sy + dp(4f), textPaint)
            }
            hits.add(SkyObj(p.name, "Planet", p.raDeg, p.decDeg, p.mag,
                "Distance ${"%.2f".format(p.distAU)} AU from Earth") to floatArrayOf(sx, sy))
        }

        drawHorizon(canvas, proj, w, h, labelColor, nightMode)

        // Selected reticle
        val sel = selected
        if (sel != null) {
            val (ra, dec) = refreshBodyPos(sel, jd)
            val v = Astro.eqVector(ra, dec)
            rot.toHorizon(v, vh)
            if (proj.project(vh, sp)) {
                val sx = sp[0]; val sy = sp[1]
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(1.6f)
                paint.color = if (nightMode) Color.rgb(255, 140, 90) else Color.rgb(255, 210, 90)
                val rr = dp(20f)
                canvas.drawCircle(sx, sy, rr, paint)
                canvas.drawCircle(sx, sy, dp(4f), paint)
                val tick = dp(7f)
                canvas.drawLine(sx - rr - tick, sy, sx - rr + tick, sy, paint)
                canvas.drawLine(sx + rr - tick, sy, sx + rr + tick, sy, paint)
                canvas.drawLine(sx, sy - rr - tick, sx, sy - rr + tick, paint)
                canvas.drawLine(sx, sy + rr - tick, sx, sy + rr + tick, paint)
            }
        }
    }

    private fun refreshBodyPos(sel: SkyObj, jd: Double): DoubleArray {
        return when (sel.kind) {
            "Planet" -> Astro.planetPositions(jd).firstOrNull { it.name == sel.name }
                ?.let { doubleArrayOf(it.raDeg, it.decDeg) } ?: doubleArrayOf(sel.raDeg, sel.decDeg)
            "Sun" -> { val s = Astro.sunPos(jd); doubleArrayOf(s.raDeg, s.decDeg) }
            "Moon" -> { val m = Astro.moonPos(jd); doubleArrayOf(m.raDeg, m.decDeg) }
            else -> doubleArrayOf(sel.raDeg, sel.decDeg)
        }
    }

    private fun drawSunMoon(canvas: Canvas, proj: Projector, jd: Double, rot: Astro.Rot,
                            sun: Astro.BodyPos, bgTop: Int, night: Boolean) {
        val w = width.toFloat(); val h = height.toFloat()
        val sp = FloatArray(2); val vh = DoubleArray(3)
        // Sun
        rot.toHorizon(Astro.eqVector(sun.raDeg, sun.decDeg), vh)
        if (proj.project(vh, sp)) {
            val sx = sp[0]; val sy = sp[1]
            val rSun = max(dp(11f), (tan(0.265 * Astro.D2R) * proj.focal).toFloat()).coerceAtMost(dp(26f))
            paint.style = Paint.Style.FILL
            if (!night) {
                paint.color = Color.argb(45, 255, 220, 120); canvas.drawCircle(sx, sy, rSun * 2.6f, paint)
                paint.color = Color.argb(70, 255, 225, 140); canvas.drawCircle(sx, sy, rSun * 1.7f, paint)
            }
            paint.color = if (night) Color.rgb(255, 110, 80) else Color.rgb(255, 240, 180)
            canvas.drawCircle(sx, sy, rSun, paint)
            if (showLabels) {
                textPaint.color = if (night) Color.rgb(255, 120, 90) else Color.WHITE
                textPaint.textSize = dp(12f)
                canvas.drawText("Sun", sx + rSun + dp(6f), sy + dp(4f), textPaint)
            }
            hits.add(SkyObj("Sun", "Sun", sun.raDeg, sun.decDeg, sun.mag, "Our star • ${"%.3f".format(sun.distAU)} AU") to floatArrayOf(sx, sy))
        }
        // Moon
        val moon = Astro.moonPos(jd)
        rot.toHorizon(Astro.eqVector(moon.raDeg, moon.decDeg), vh)
        if (vh[2] > -0.02 && proj.project(vh, sp)) {
            val sx = sp[0]; val sy = sp[1]
            if (sx > -40 && sx < w + 40 && sy > -40 && sy < h + 40) {
                val rM = max(dp(10f), (tan(0.26 * Astro.D2R) * proj.focal).toFloat()).coerceAtMost(dp(24f))
                val illum = moon.illum.coerceIn(0.0, 1.0)
                paint.style = Paint.Style.FILL
                paint.color = if (night) Color.rgb(255, 130, 100) else Color.rgb(225, 228, 235)
                canvas.drawCircle(sx, sy, rM, paint)
                // shadow (terminator approximation)
                val cosE = 1.0 - 2.0 * illum
                val diffRa = Astro.norm360(moon.raDeg - sun.raDeg)
                val waxing = diffRa < 180.0
                val offset = (if (waxing) -1f else 1f) * rM * (1.0 - cosE).toFloat()
                paint.color = bgTop
                canvas.drawCircle(sx + offset, sy, rM * 0.98f, paint)
                // re-outline lit limb lightly
                paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(1f)
                paint.color = Color.argb(120, 255, 255, 255)
                canvas.drawCircle(sx, sy, rM, paint)
                paint.style = Paint.Style.FILL
                if (showLabels) {
                    textPaint.color = if (night) Color.rgb(255, 120, 90) else Color.WHITE
                    textPaint.textSize = dp(12f)
                    canvas.drawText("Moon", sx + rM + dp(6f), sy + dp(4f), textPaint)
                }
                hits.add(SkyObj("Moon", "Moon", moon.raDeg, moon.decDeg, moon.mag,
                    "Illuminated ${"%.0f".format(illum * 100)}%") to floatArrayOf(sx, sy))
            }
        }
    }

    private fun drawGrid(canvas: Canvas, proj: Projector, w: Float, h: Float, lineColor: Int) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(0.8f)
        paint.color = Color.argb(70, Color.red(lineColor), Color.green(lineColor), Color.blue(lineColor))
        val a = FloatArray(2); val b = FloatArray(2); val vh = DoubleArray(3)
        fun seg(alt1: Double, az1: Double, alt2: Double, az2: Double) {
            var va = Astro.horizonVector(alt1, az1); var vb = Astro.horizonVector(alt2, az2)
            if (proj.project(va, a) && proj.project(vb, b)) {
                if (hypot((a[0]-b[0]).toDouble(), (a[1]-b[1]).toDouble()) < max(w, h) * 1.2)
                    canvas.drawLine(a[0], a[1], b[0], b[1], paint)
            }
            @Suppress("UNUSED_EXPRESSION") vh
        }
        var alt = 10.0
        while (alt <= 80.0) {
            var az = 0.0
            while (az < 360.0) { seg(alt, az, alt, az + 3.0); az += 3.0 }
            alt += 10.0
        }
        var az = 0.0
        while (az < 360.0) {
            var al = 0.0
            while (al < 90.0) { seg(al, az, al + 3.0, az); al += 3.0 }
            az += 30.0
        }
    }

    private fun drawHorizon(canvas: Canvas, proj: Projector, w: Float, h: Float, labelColor: Int, night: Boolean) {
        val a = FloatArray(2); val b = FloatArray(2)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(3f)
        paint.color = if (night) Color.rgb(60, 18, 12) else Color.rgb(8, 24, 14)
        var az = 0.0
        var prev: FloatArray? = null
        while (az <= 360.0) {
            val v = Astro.horizonVector(0.0, az)
            if (proj.project(v, a)) {
                val cur = floatArrayOf(a[0], a[1])
                if (prev != null && hypot((cur[0]-prev[0]).toDouble(), (cur[1]-prev[1]).toDouble()) < max(w, h) * 1.1) {
                    canvas.drawLine(prev[0], prev[1], cur[0], cur[1], paint)
                }
                prev = cur
            } else prev = null
            az += 2.0
        }
        // cardinal labels
        textPaint.color = if (night) Color.rgb(255, 120, 90) else labelColor
        textPaint.textSize = dp(14f)
        textPaint.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        val cards = arrayOf("N" to 0.0, "E" to 90.0, "S" to 180.0, "W" to 270.0)
        for ((txt, azd) in cards) {
            val v = Astro.horizonVector(1.5, azd)
            if (proj.project(v, b) && b[0] in 0f..w && b[1] in 0f..h) {
                canvas.drawText(txt, b[0] - textPaint.measureText(txt) / 2f, b[1], textPaint)
            }
        }
        textPaint.typeface = android.graphics.Typeface.DEFAULT
        @Suppress("UNUSED_EXPRESSION") b
    }

    private fun labelOverlaps(x: Float, y: Float): Boolean {
        for (p in labelPts) if (hypot((x-p[0]).toDouble(), (y-p[1]).toDouble()) < dp(46f)) return true
        return false
    }

    private fun nightStar(st: Star): Int {
        val base = when {
            st.mag < 1 -> 255; st.mag < 3 -> 220; st.mag < 4.5 -> 180; else -> 130
        }
        return Color.rgb(base, (base * 0.32).toInt(), (base * 0.22).toInt())
    }

    private fun lerpColor(a: Int, b: Int, f: Double): Int {
        fun ch(x: Int, y: Int) = (x + (y - x) * f).toInt().coerceIn(0, 255)
        return Color.rgb(ch(Color.red(a), Color.red(b)), ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b)))
    }

    private fun typeName(t: String): String = when (t) {
        "GC" -> "Globular cluster"; "OC" -> "Open cluster"; "GN" -> "Nebula"; "PN" -> "Planetary nebula"
        "G" -> "Galaxy"; "SN" -> "Supernova remnant"; "GX" -> "Galaxy"; else -> "Deep-sky object ($t)"
    }

    // ---- touch: drag to pan, pinch to zoom, tap to select ----
    private var downX = 0f; private var downY = 0f; private var lastX = 0f; private var lastY = 0f
    private var downTime = 0L; private var moved = 0f; private var pinchPrev = 0f

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; lastX = ev.x; lastY = ev.y
                downTime = System.currentTimeMillis(); moved = 0f
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (ev.pointerCount == 2) pinchPrev = pointerDist(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                if (ev.pointerCount == 1) {
                    val dx = ev.x - lastX; val dy = ev.y - lastY
                    lastX = ev.x; lastY = ev.y
                    moved += hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    if (moved > dp(4f)) rotateCenter(dx, dy)
                } else if (ev.pointerCount == 2) {
                    val d = pointerDist(ev)
                    if (pinchPrev > 0f && d > 0f) {
                        fovDeg = (fovDeg * pinchPrev / d).coerceIn(5f, 120f)
                    }
                    pinchPrev = d; moved += 50f
                }
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP -> { if (ev.pointerCount <= 2) pinchPrev = 0f }
            MotionEvent.ACTION_UP -> {
                if (moved < dp(12f) && System.currentTimeMillis() - downTime < 600) selectAt(ev.x, ev.y)
            }
        }
        return true
    }

    private fun pointerDist(ev: MotionEvent): Float {
        val dx = ev.getX(0) - ev.getX(1); val dy = ev.getY(0) - ev.getY(1)
        return hypot(dx.toDouble(), dy.toDouble()).toFloat()
    }

    private fun rotateCenter(dxPx: Float, dyPx: Float) {
        if (height == 0) return
        if (motionMode) {
            sensorCenter?.let { val aa = Astro.altAzFromHorizon(it); setCenterAltAz(aa[0], aa[1]) }
            motionMode = false
            onUserPan?.invoke()
        }
        val focal = (height / 2.0) / tan(fovDeg * Astro.D2R / 2.0)
        var c = Astro.horizonVector(centerAltDeg, centerAzDeg)
        val azR = centerAzDeg * Astro.D2R
        val rVec = doubleArrayOf(cos(azR), -sin(azR), 0.0)
        var up = cross(rVec, c)
        c = rotateVec(c, up, dxPx / focal)
        c = Astro.normalize(c)
        up = cross(rVec, c)
        c = rotateVec(c, rVec, dyPx / focal)
        c = Astro.normalize(c)
        val aa = Astro.altAzFromHorizon(c)
        var alt = aa[0]
        if (alt > 89.0) alt = 89.0
        if (alt < -2.0) alt = -2.0
        setCenterAltAz(alt, aa[1])
    }

    private fun rotateVec(v: DoubleArray, axis: DoubleArray, ang: Double): DoubleArray {
        val cs = cos(ang); val sn = sin(ang)
        val axv = cross(axis, v)
        val dot = axis[0]*v[0] + axis[1]*v[1] + axis[2]*v[2]
        return doubleArrayOf(
            v[0]*cs + axv[0]*sn + axis[0]*dot*(1-cs),
            v[1]*cs + axv[1]*sn + axis[1]*dot*(1-cs),
            v[2]*cs + axv[2]*sn + axis[2]*dot*(1-cs))
    }

    private fun selectAt(x: Float, y: Float) {
        val tol = dp(52f)
        var best: Pair<SkyObj, FloatArray>? = null
        var bestD = Double.MAX_VALUE
        for (h in hits) {
            val d = hypot((x - h.second[0]).toDouble(), (y - h.second[1]).toDouble())
            if (d < bestD) { bestD = d; best = h }
        }
        if (best != null && bestD <= tol) {
            selected = best.first
            onSelect?.invoke(best.first)
        } else {
            selected = null
            onSelect?.invoke(null)
        }
        invalidate()
    }
}
