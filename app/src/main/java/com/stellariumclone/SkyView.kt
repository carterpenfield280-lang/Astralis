package com.stellariumclone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log10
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
    /** Device-frame pointing vector used in motion mode ((0,0,-1) = out of the
     *  phone's back). Calibrate replaces it with the rigid offset measured
     *  while pointing at a known target, so any side-of-telescope mount works. */
    var motionDeviceVector: DoubleArray = doubleArrayOf(0.0, 0.0, -1.0)
    var selected: SkyObj? = null
    var onSelect: ((SkyObj?) -> Unit)? = null
    var onUserPan: (() -> Unit)? = null
    /** Double-tap in motion mode: calibrate pointing to the selected target. */
    var onCalibrateRequest: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val hits = ArrayList<Pair<SkyObj, FloatArray>>()
    private val labelPts = ArrayList<FloatArray>()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val spritePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val spriteRect = RectF()
    // Pre-rendered soft glow sprites (radial-gradient textures), tinted by B-V bucket.
    private val spriteBlue = makeGlowSprite(165, 195, 255)
    private val spriteWhite = makeGlowSprite(255, 255, 255)
    private val spriteYellow = makeGlowSprite(255, 232, 175)
    private val spriteOrange = makeGlowSprite(255, 190, 120)
    private val spriteRed = makeGlowSprite(255, 135, 90)
    private val spriteBlack = makeGlowSprite(0, 0, 0, dark = true)
    // Procedural terrain skyline (altitude in degrees per 0.1° of azimuth).
    private val terrainHeights: FloatArray = buildTerrain()
    // Procedural Moon surface: (xFrac, yFrac, rFrac) crater/maria spots in disc units.
    private val moonSpots: List<Triple<Float, Float, Float>> = buildMoonSpots()

    // --- real texture data (see Catalog.loadTextures) ---
    private val texPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val skyMatrix = Matrix()
    private val skyQuad = Path()
    private val nightTexFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        0.75f, 0f, 0f, 0f, 0f,
        0f, 0.10f, 0f, 0f, 0f,
        0f, 0f, 0.06f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f)))
    /** Gentle contrast lift for the photographic sky texture. */
    private val enhanceTexFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        1.12f, 0f, 0f, 0f, -7f,
        0f, 1.12f, 0f, 0f, -7f,
        0f, 0f, 1.12f, 0f, -7f,
        0f, 0f, 0f, 1f, 0f)))
    private val skyCols = 180
    private val skyRows = 90
    private val skyGrid: Pair<DoubleArray, FloatArray> = buildSkyGrid()

    /** IAU pole (RA/Dec deg), prime-meridian W0 + rate (deg/day, epoch J2000),
     *  equatorial radius (km) for true angular sizes. */
    private data class BodyInfo(val poleRa: Double, val poleDec: Double,
                                val w0: Double, val rate: Double, val radiusKm: Double)
    private val bodyInfo = mapOf(
        "Sun" to BodyInfo(286.13, 63.87, 84.176, 14.1844, 695700.0),
        "Mercury" to BodyInfo(281.0097, 61.4143, 329.5469, 6.1385025, 2439.7),
        "Venus" to BodyInfo(272.76, 67.16, 160.20, -1.4813688, 6051.8),
        "Mars" to BodyInfo(317.68143, 52.8865, 176.630, 350.89198226, 3389.5),
        "Jupiter" to BodyInfo(268.0566, 64.4953, 284.95, 870.536, 69911.0),
        "Saturn" to BodyInfo(40.589, 83.537, 38.90, 810.7939024, 60268.0),
        "Uranus" to BodyInfo(257.311, -15.175, 203.81, -501.1600928, 25559.0),
        "Neptune" to BodyInfo(299.36, 43.46, 253.18, 536.3128492, 24764.0),
        "Moon" to BodyInfo(269.995, 66.539, 38.3213, 13.17635815, 1737.4)
    )

    private class DiscCache(val bmp: Bitmap, val renderRad: Float, val key: String)
    private val discCache = HashMap<String, DiscCache>()

    // Deferred labels: collected during drawing, then placed collision-free by priority.
    private data class LabelReq(val text: String, val x: Float, val y: Float,
                                val color: Int, val sizeDp: Float, val priority: Int)
    private val labelQueue = ArrayList<LabelReq>()
    private val labelRects = ArrayList<RectF>()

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
        val w = width.toFloat(); val h = height.toFloat()
        if (w == 0f || h == 0f) return
        val cat = catalog
        if (cat == null) {
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(4, 6, 22)
            canvas.drawRect(0f, 0f, w, h, paint)
            textPaint.color = Color.rgb(190, 205, 240)
            textPaint.textSize = dp(15f)
            val msg = "Loading star catalog…"
            canvas.drawText(msg, w / 2f - textPaint.measureText(msg) / 2f, h / 2f, textPaint)
            return
        }
        hits.clear(); labelPts.clear(); labelQueue.clear()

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

        // Twilight glow centred on the Sun's azimuth (even just below horizon)
        if (!nightMode && sunAlt > -18.0 && sunAlt < 4.0 && proj.project(sunH, sp)) {
            val peak = (((4.0 - sunAlt) / 22.0) * 115.0).toInt().coerceIn(0, 115)
            if (peak > 4) {
                paint.style = Paint.Style.FILL
                paint.shader = RadialGradient(sp[0], sp[1], max(w, h) * 0.95f,
                    intArrayOf(Color.argb(peak, 255, 150, 70), Color.argb(peak / 2, 255, 115, 65), Color.argb(0, 255, 110, 60)),
                    null, Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = null
            }
        }

        // Photographic sky texture (real Mellinger/DSS imagery) where available;
        // the procedural Milky Way sprites below are only a fallback.
        val texAlpha = when {
            nightMode -> 0.9f
            sunAlt > 0.0 -> 0f
            sunAlt > -6.0 -> ((-sunAlt) / 6.0 * 0.35).toFloat()
            sunAlt > -12.0 -> (0.35 + (-6.0 - sunAlt) / 6.0 * 0.65).toFloat()
            else -> 1f
        }
        // Fade the photographic texture out when zoomed in: at small fields
        // its texels would be huge blurry blobs; the sharp catalog takes over.
        val fovFade = when {
            fovDeg >= 20f -> 1f
            fovDeg <= 1f -> 0.12f
            else -> (0.12 + 0.88 * (log10(fovDeg.toDouble()) / log10(20.0))).toFloat().coerceIn(0.12f, 1f)
        }
        if (cat.skyTexture != null && texAlpha * fovFade > 0.01f) {
            drawSkyTexture(canvas, proj, rot, w, h, texAlpha * fovFade)
        } else if (starAlpha > 0.25f) {
            // Fallback: soft glow sprites along the band + dark dust-lane sprites.
            val glowSize = dp(34f)
            spritePaint.alpha = ((if (nightMode) 13 else 17) * starAlpha).toInt().coerceIn(0, 40)
            val glowSprite = if (nightMode) spriteRed else spriteWhite
            for (v in cat.milkyWay) {
                rot.toHorizon(v, vh)
                if (vh[2] < 0) continue
                if (proj.project(vh, sp) && sp[0] > -40 && sp[0] < w+40 && sp[1] > -40 && sp[1] < h+40) {
                    spriteRect.set(sp[0]-glowSize/2f, sp[1]-glowSize/2f, sp[0]+glowSize/2f, sp[1]+glowSize/2f)
                    canvas.drawBitmap(glowSprite, null, spriteRect, spritePaint)
                }
            }
            spritePaint.alpha = ((if (nightMode) 42 else 34) * starAlpha).toInt().coerceIn(0, 60)
            val dustSize = dp(26f)
            for (v in cat.milkyWayDust) {
                rot.toHorizon(v, vh)
                if (vh[2] < 0) continue
                if (proj.project(vh, sp) && sp[0] > -40 && sp[0] < w+40 && sp[1] > -40 && sp[1] < h+40) {
                    spriteRect.set(sp[0]-dustSize/2f, sp[1]-dustSize/2f, sp[0]+dustSize/2f, sp[1]+dustSize/2f)
                    canvas.drawBitmap(spriteBlack, null, spriteRect, spritePaint)
                }
            }
            spritePaint.alpha = 255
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
                        // Soft glow underlay, then the crisp line.
                        paint.strokeWidth = dp(2.2f)
                        paint.alpha = if (nightMode) 20 else 24
                        canvas.drawLine(a[0], a[1], b[0], b[1], paint)
                        paint.strokeWidth = dp(0.9f)
                        paint.alpha = if (nightMode) 95 else 105
                        canvas.drawLine(a[0], a[1], b[0], b[1], paint)
                    }
                }
            }
            if (showLabels && fovDeg > 18f) {
                textPaint.color = dimLabel
                textPaint.textSize = dp(13f)
                textPaint.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                for (con in cat.constellations) {
                    val v = Astro.eqVector(con.labelRa, con.labelDec)
                    rot.toHorizon(v, vh)
                    if (vh[2] < 0.01) continue
                    if (proj.project(vh, sp) && sp[0] > 0 && sp[0] < w && sp[1] > 0 && sp[1] < h) {
                        val label = con.name.uppercase()
                        queueLabel(label, sp[0] - textPaint.measureText(label) / 2f, sp[1] - dp(10f), dimLabel, 13f, 50)
                    }
                }
            }
        }

        // Stars (catalog sorted by magnitude: break at the limit for this zoom)
        val limitMag = when {
            fovDeg > 45f -> 6.3
            fovDeg > 20f -> 7.5
            fovDeg > 8f -> 9.0
            fovDeg > 2.5f -> 10.5
            fovDeg > 0.6f -> 11.5
            else -> 12.5
        }
        val nowSec = timeMs / 1000.0
        paint.style = Paint.Style.FILL
        textPaint.typeface = android.graphics.Typeface.DEFAULT
        for (st in cat.stars) {
            if (st.mag > limitMag) break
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
            // Point size: a seeing disc (~4 arcsec) clamped to a screen-size
            // point at wide zoom, growing correctly as you zoom in.
            val pxPerDeg = focal * Astro.D2R
            val baseRad = (pxPerDeg * 0.0011).toFloat().coerceIn(dp(0.85f), dp(3.6f))
            val magF = when {
                st.mag < 0 -> 2.0f; st.mag < 1.5 -> 1.55f; st.mag < 3.0 -> 1.25f
                st.mag < 4.5 -> 1.05f; else -> 0.9f
            }
            val radius = baseRad * magF
            // Atmospheric extinction: stars fade and redden toward the horizon.
            val altDeg = asin(vh[2].coerceIn(-1.0, 1.0)) * Astro.R2D
            var starColor = if (nightMode) nightStar(st) else st.color
            if (!nightMode) {
                // Faint stars are near-white points; full tint only for bright ones.
                val tintF = (1.65 - st.mag * 0.16).coerceIn(0.25, 1.0)
                if (tintF < 1.0) starColor = lerpColor(Color.WHITE, starColor, tintF)
            }
            if (altDeg < 18.0) {
                val f = (((altDeg + 3.0) / 21.0).coerceIn(0.12, 1.0)).toFloat()
                alpha *= f
                if (!nightMode) starColor = lerpColor(starColor, Color.rgb(255, 140, 70), (1.0 - f) * 0.55)
            }
            if (alpha <= 0.01f) continue
            // Soft glow sprite (pre-rendered radial texture) under the core disc.
            if (st.mag < 3.2) {
                val spr = if (nightMode) spriteRed else spriteForBv(st.bv)
                val gs = radius * when {
                    st.mag < 0 -> 7f; st.mag < 1.5 -> 5.5f; else -> 4.5f
                }
                spriteRect.set(sx - gs / 2f, sy - gs / 2f, sx + gs / 2f, sy + gs / 2f)
                spritePaint.alpha = (150 * alpha).toInt().coerceIn(0, 255)
                canvas.drawBitmap(spr, null, spriteRect, spritePaint)
                spritePaint.alpha = 255
            }
            paint.color = starColor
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
            val labelMag = when {
                fovDeg > 35f -> 2.2
                fovDeg > 10f -> 3.6
                fovDeg > 1.5f -> 6.2
                fovDeg > 0.25f -> 8.2
                else -> 9.6
            }
            if (showLabels && st.mag < labelMag && alpha > 0.35f) {
                val txt = displayName.ifEmpty { if (fovDeg < 2.5f) "HIP ${st.hip}" else "" }
                if (txt.isNotEmpty()) {
                    val lc = Color.argb((255 * alpha).toInt().coerceIn(0, 255),
                        Color.red(labelColor), Color.green(labelColor), Color.blue(labelColor))
                    queueLabel(txt, sx + dp(6f), sy - dp(4f), lc, 12f, (82 - st.mag * 6).toInt())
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
                if (fovDeg > 45f && d.mag > 6.0) continue
                rot.toHorizon(doubleArrayOf(d.x, d.y, d.z), vh)
                if (vh[2] < 0) continue
                if (!proj.project(vh, sp)) continue
                val sx = sp[0]; val sy = sp[1]
                if (sx < -10 || sx > w + 10 || sy < -10 || sy > h + 10) continue
                val col = if (nightMode) Color.rgb(255, 120, 90) else Color.rgb(120, 230, 255)
                paint.color = col
                val s = dp(7f) * (fovDeg / 45f).coerceIn(0.35f, 1f)
                val path = Path()
                path.moveTo(sx, sy - s); path.lineTo(sx + s, sy); path.lineTo(sx, sy + s); path.lineTo(sx - s, sy); path.close()
                canvas.drawPath(path, paint)
                hits.add(SkyObj(d.name, "Deep-sky object", d.raDeg, d.decDeg, d.mag,
                    "${typeName(d.type)} in ${d.cst}") to floatArrayOf(sx, sy))
                if (showLabels && (fovDeg < 25f || d.mag < 5.5)) {
                    val short = d.name.substringBefore(" ")
                    queueLabel(short, sx + s + dp(3f), sy + dp(4f), col, 11f, 55)
                }
            }
        }

        // Sun and Moon
        drawSunMoon(canvas, proj, jd, rot, sun, bgTop, nightMode)

        // Planets
        val planets = Astro.planetPositions(jd)
        val sunScreen = FloatArray(2)
        val sunOnScreen = proj.project(sunH, sunScreen)
        textPaint.textSize = dp(12f)
        for (p in planets) {
            val v = Astro.eqVector(p.raDeg, p.decDeg)
            rot.toHorizon(v, vh)
            if (vh[2] < -0.02) continue
            if (!proj.project(vh, sp)) continue
            val sx = sp[0]; val sy = sp[1]
            if (sx < -20 || sx > w + 20 || sy < -20 || sy > h + 20) continue
            // True angular size (radius / distance), with a minimum screen size
            // so planets stay visible at wide zoom; angular size wins when zoomed in.
            val info = bodyInfo[p.name]
            val angRadPx = if (info != null) {
                val distKm = p.distAU * 149597870.7
                (tan(asin((info.radiusKm / distKm).coerceIn(0.0, 1.0))) * proj.focal).toFloat()
            } else dp(3f)
            val scale = (45f / fovDeg).coerceIn(0.7f, 2.0f)
            val minRad = when (p.name) {
                "Jupiter" -> dp(6f); "Venus" -> dp(5f); "Saturn" -> dp(5.5f)
                "Mars" -> dp(3.5f); else -> dp(3f)
            } * scale
            val rad = max(angRadPx, minRad)
            val drawnTex = !nightMode && rad > dp(16f) &&
                drawTexturedBody(canvas, p.name, rad, sx, sy, v, p.distAU, sun, rot, 0.04)
            if (!drawnTex) {
                // Small-disc fallback: gradient ball (+ bands, ellipse rings for Saturn).
                if (p.name == "Saturn") drawSaturnRings(canvas, sx, sy, rad, front = false)
                paint.style = Paint.Style.FILL
                if (nightMode) {
                    paint.color = Color.rgb(255, 110, 80)
                    canvas.drawCircle(sx, sy, rad, paint)
                } else {
                    paint.color = p.color
                    canvas.drawCircle(sx, sy, rad, paint)
                    drawPlanetSurface(canvas, p.name, sx, sy, rad)
                    var ux = -0.4f; var uy = -0.4f
                    if (sunOnScreen) {
                        val dx = sunScreen[0] - sx; val dy = sunScreen[1] - sy
                        val n = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                        if (n > 1f) { ux = dx / n; uy = dy / n }
                    }
                    paint.shader = RadialGradient(sx + ux * rad * 0.55f, sy + uy * rad * 0.55f, rad * 1.9f,
                        intArrayOf(Color.argb(80, 255, 255, 244), Color.argb(0, 255, 255, 255), Color.argb(185, 8, 6, 18)),
                        floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
                    canvas.drawCircle(sx, sy, rad, paint)
                    paint.shader = null
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = dp(0.8f)
                    paint.color = Color.argb(60, 255, 255, 255)
                    canvas.drawCircle(sx, sy, rad, paint)
                    paint.style = Paint.Style.FILL
                }
                if (p.name == "Saturn") drawSaturnRings(canvas, sx, sy, rad, front = true)
            }
            if (showLabels) {
                val lc = if (nightMode) Color.rgb(255, 120, 90) else Color.WHITE
                queueLabel(p.name, sx + rad + dp(6f), sy + dp(4f), lc, 12f, 88)
            }
            hits.add(SkyObj(p.name, "Planet", p.raDeg, p.decDeg, p.mag,
                "Distance ${"%.2f".format(p.distAU)} AU from Earth") to floatArrayOf(sx, sy))
        }

        drawLabels(canvas, proj, rot, jd)
        drawHorizon(canvas, proj, w, h, labelColor, nightMode)
        drawTerrain(canvas, proj, w, h, sunAlt)

        // Motion/telescope mode: centre reticle + live pointing readout.
        if (motionMode) {
            val cx = w / 2f; val cy = h / 2f
            val rc = if (nightMode) Color.rgb(255, 140, 90) else Color.rgb(255, 200, 90)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1.6f)
            paint.color = rc
            val rr = dp(18f)
            canvas.drawCircle(cx, cy, rr, paint)
            canvas.drawCircle(cx, cy, dp(2.5f), paint)
            val tick = dp(8f)
            canvas.drawLine(cx - rr - tick, cy, cx - rr + tick, cy, paint)
            canvas.drawLine(cx + rr - tick, cy, cx + rr + tick, cy, paint)
            canvas.drawLine(cx, cy - rr - tick, cx, cy - rr + tick, paint)
            canvas.drawLine(cx, cy + rr - tick, cx, cy + rr + tick, paint)
            paint.style = Paint.Style.FILL
            val aa = Astro.altAzFromHorizon(c)
            val txt = "◉ Alt ${Astro.fmtAngle(aa[0])}   Az ${Astro.fmtAngle(aa[1])} ${Astro.compass(aa[1])}"
            textPaint.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            textPaint.textSize = dp(13f)
            val tw = textPaint.measureText(txt)
            drawLabelShadow(canvas, txt, w / 2f - tw / 2f, dp(28f), rc, 13f)
            textPaint.typeface = android.graphics.Typeface.DEFAULT
        }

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
        val sunEq = Astro.eqVector(sun.raDeg, sun.decDeg)
        rot.toHorizon(sunEq, vh)
        if (proj.project(vh, sp)) {
            val sx = sp[0]; val sy = sp[1]
            val rSun = max(dp(11f), (tan(0.265 * Astro.D2R) * proj.focal).toFloat())
            paint.style = Paint.Style.FILL
            if (!night) {
                // Layered glow sprites, then a radial-gradient disc (white-hot core).
                var gs = rSun * 7f
                spriteRect.set(sx - gs / 2f, sy - gs / 2f, sx + gs / 2f, sy + gs / 2f)
                spritePaint.alpha = 75
                canvas.drawBitmap(spriteYellow, null, spriteRect, spritePaint)
                gs = rSun * 4f
                spriteRect.set(sx - gs / 2f, sy - gs / 2f, sx + gs / 2f, sy + gs / 2f)
                spritePaint.alpha = 110
                canvas.drawBitmap(spriteWhite, null, spriteRect, spritePaint)
                spritePaint.alpha = 255
                val sunTexDrawn = rSun > dp(16f) &&
                    drawTexturedBody(canvas, "Sun", rSun, sx, sy, sunEq, sun.distAU, sun, rot, 0.55)
                if (!sunTexDrawn) {
                    paint.shader = RadialGradient(sx, sy, rSun,
                        intArrayOf(Color.rgb(255, 255, 246), Color.rgb(255, 240, 180), Color.rgb(255, 186, 84)),
                        null, Shader.TileMode.CLAMP)
                    canvas.drawCircle(sx, sy, rSun, paint)
                    paint.shader = null
                }
            } else {
                paint.color = Color.rgb(255, 110, 80)
                canvas.drawCircle(sx, sy, rSun, paint)
            }
            if (showLabels) {
                queueLabel("Sun", sx + rSun + dp(6f), sy + dp(4f),
                    if (night) Color.rgb(255, 120, 90) else Color.WHITE, 12f, 85)
            }
            hits.add(SkyObj("Sun", "Sun", sun.raDeg, sun.decDeg, sun.mag, "Our star • ${"%.3f".format(sun.distAU)} AU") to floatArrayOf(sx, sy))
        }
        // Moon
        val moon = Astro.moonPos(jd)
        val moonEq = Astro.eqVector(moon.raDeg, moon.decDeg)
        rot.toHorizon(moonEq, vh)
        if (vh[2] > -0.02 && proj.project(vh, sp)) {
            val sx = sp[0]; val sy = sp[1]
            if (sx > -40 && sx < w + 40 && sy > -40 && sy < h + 40) {
                val rM = max(dp(10f), (tan(0.26 * Astro.D2R) * proj.focal).toFloat())
                val illum = moon.illum.coerceIn(0.0, 1.0)
                val moonTexDrawn = !night && rM > dp(12f) &&
                    drawTexturedBody(canvas, "Moon", rM, sx, sy, moonEq, moon.distAU, sun, rot, 0.02)
                if (!moonTexDrawn) {
                    paint.style = Paint.Style.FILL
                    paint.color = if (night) Color.rgb(255, 130, 100) else Color.rgb(225, 228, 235)
                    canvas.drawCircle(sx, sy, rM, paint)
                    if (!night) drawMoonSurface(canvas, sx, sy, rM)
                    // shadow (terminator approximation)
                    val cosE = 1.0 - 2.0 * illum
                    val diffRa = Astro.norm360(moon.raDeg - sun.raDeg)
                    val waxing = diffRa < 180.0
                    val offset = (if (waxing) -1f else 1f) * rM * (1.0 - cosE).toFloat()
                    paint.color = bgTop
                    canvas.drawCircle(sx + offset, sy, rM * 0.98f, paint)
                }
                // limb outline
                paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(1f)
                paint.color = Color.argb(120, 255, 255, 255)
                canvas.drawCircle(sx, sy, rM, paint)
                paint.style = Paint.Style.FILL
                if (showLabels) {
                    queueLabel("Moon", sx + rM + dp(6f), sy + dp(4f),
                        if (night) Color.rgb(255, 120, 90) else Color.WHITE, 12f, 85)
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
        val a = FloatArray(2)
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
        @Suppress("UNUSED_EXPRESSION") labelColor
    }

    // ---------- real texture rendering (sky mesh + textured spheres) ----------

    private fun queueLabel(text: String, x: Float, y: Float, color: Int, sizeDp: Float, priority: Int) {
        if (text.isNotEmpty()) labelQueue.add(LabelReq(text, x, y, color, sizeDp, priority))
    }

    private fun drawLabels(canvas: Canvas, proj: Projector, rot: Astro.Rot, jd: Double) {
        val sel = selected
        if (sel != null && showLabels) {
            val (ra, dec) = refreshBodyPos(sel, jd)
            val vh2 = DoubleArray(3)
            rot.toHorizon(Astro.eqVector(ra, dec), vh2)
            val pt = FloatArray(2)
            if (proj.project(vh2, pt)) {
                queueLabel(sel.name, pt[0] + dp(10f), pt[1] - dp(14f),
                    if (nightMode) Color.rgb(255, 150, 110) else Color.rgb(255, 214, 110), 13f, 100)
            }
        }
        if (labelQueue.isEmpty()) return
        labelRects.clear()
        val sorted = labelQueue.sortedByDescending { it.priority }
        var drawn = 0
        for (req in sorted) {
            if (drawn >= 130) break
            // The selected-object label (priority 100) replaces the body's own label.
            if (sel != null && req.text == sel.name && req.priority < 100) continue
            textPaint.textSize = dp(req.sizeDp)
            textPaint.alpha = 255
            val tw = textPaint.measureText(req.text)
            val pad = dp(2f)
            val rect = RectF(req.x - pad, req.y - dp(req.sizeDp), req.x + tw + pad, req.y + dp(3f))
            var clash = false
            for (r in labelRects) {
                if (RectF.intersects(rect, r)) { clash = true; break }
            }
            if (clash) continue
            drawLabelShadow(canvas, req.text, req.x, req.y, req.color, req.sizeDp)
            labelRects.add(rect)
            drawn++
        }
        labelQueue.clear()
    }

    private fun sampleTex(tex: TexData, uIn: Float, vIn: Float): Int {
        val tw = tex.w; val th = tex.h
        var u = uIn % 1f
        if (u < 0f) u += 1f
        val x = u * tw - 0.5f
        val y = vIn.coerceIn(0f, 1f) * (th - 1)
        val x0 = floor(x.toDouble()).toInt()
        val y0 = floor(y.toDouble()).toInt()
        val fx = (x - x0).coerceIn(0f, 1f)
        val fy = (y - y0).coerceIn(0f, 1f)
        val xa = ((x0 % tw) + tw) % tw
        val xb = (xa + 1) % tw
        val ya = y0.coerceIn(0, th - 1)
        val yb = (y0 + 1).coerceIn(0, th - 1)
        val p00 = tex.pix[ya * tw + xa]; val p10 = tex.pix[ya * tw + xb]
        val p01 = tex.pix[yb * tw + xa]; val p11 = tex.pix[yb * tw + xb]
        fun ch(shift: Int): Int {
            val c00 = (p00 ushr shift) and 0xFF; val c10 = (p10 ushr shift) and 0xFF
            val c01 = (p01 ushr shift) and 0xFF; val c11 = (p11 ushr shift) and 0xFF
            val v = (c00 * (1f - fx) + c10 * fx) * (1f - fy) + (c01 * (1f - fx) + c11 * fx) * fy
            return (v + 0.5f).toInt().coerceIn(0, 255)
        }
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Bilinear sample of an RGB_565 texture (channels expanded to 8-bit). */
    private fun sampleTex565(tex: TexData565, uIn: Float, vIn: Float): Int {
        val tw = tex.w; val th = tex.h
        var u = uIn % 1f
        if (u < 0f) u += 1f
        val x = u * tw - 0.5f
        val y = vIn.coerceIn(0f, 1f) * (th - 1)
        val x0 = floor(x.toDouble()).toInt()
        val y0 = floor(y.toDouble()).toInt()
        val fx = (x - x0).coerceIn(0f, 1f)
        val fy = (y - y0).coerceIn(0f, 1f)
        val xa = ((x0 % tw) + tw) % tw
        val xb = (xa + 1) % tw
        val ya = y0.coerceIn(0, th - 1)
        val yb = (y0 + 1).coerceIn(0, th - 1)
        fun unpack(pixIdx: Int, channel: Int): Int {
            val o = pixIdx * 2
            val v = (tex.pix[o].toInt() and 0xFF) or ((tex.pix[o + 1].toInt() and 0xFF) shl 8)
            return when (channel) {
                0 -> { val r5 = (v ushr 11) and 31; (r5 shl 3) or (r5 ushr 2) }
                1 -> { val g6 = (v ushr 5) and 63; (g6 shl 2) or (g6 ushr 4) }
                else -> { val b5 = v and 31; (b5 shl 3) or (b5 ushr 2) }
            }
        }
        fun ch(channel: Int): Int {
            val c00 = unpack(ya * tw + xa, channel); val c10 = unpack(ya * tw + xb, channel)
            val c01 = unpack(yb * tw + xa, channel); val c11 = unpack(yb * tw + xb, channel)
            val v = (c00 * (1f - fx) + c10 * fx) * (1f - fy) + (c01 * (1f - fx) + c11 * fx) * fy
            return (v + 0.5f).toInt().coerceIn(0, 255)
        }
        return (255 shl 24) or (ch(0) shl 16) or (ch(1) shl 8) or ch(2)
    }

    private fun scaleRgb(c: Int, shade: Double): Int {
        fun s(shift: Int): Int = (((c ushr shift) and 0xFF) * shade).toInt().coerceIn(0, 255)
        return (Color.alpha(c) shl 24) or (s(16) shl 16) or (s(8) shl 8) or s(0)
    }

    /** Premultiplied output pixel for a straight-alpha colour over transparency. */
    private fun premult(c: Int): Int {
        val a = Color.alpha(c)
        if (a == 255) return c
        return (a shl 24) or (((Color.red(c) * a / 255)) shl 16) or
            (((Color.green(c) * a / 255)) shl 8) or (Color.blue(c) * a / 255)
    }

    /** Front colour (straight alpha) composited over an opaque back colour. */
    private fun blendOver(fg: Int, bg: Int): Int {
        val a = Color.alpha(fg)
        if (a == 0) return bg
        if (a == 255) return fg
        fun ch(shift: Int): Int {
            val f = (fg ushr shift) and 0xFF; val b = (bg ushr shift) and 0xFF
            return (f * a + b * (255 - a)) / 255
        }
        return (255 shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /**
     * Per-pixel orthographic rendering of an equirectangular surface map:
     * exact latitude/longitude per pixel (with IAU pole tilt, sub-Earth point
     * and rotation), Sun-direction lighting (real terminator), bilinear
     * sampling. Saturn's rings are intersected with the view ray and win
     * wherever they pass in front of the disc. Rendered at a capped size and
     * cached by the caller, so this runs only when zoom/rotation changes.
     */
    private fun renderSphere(tex: TexData565, ringTex: TexData?, renderRad: Float, extent: Float,
                             axisAng: Double, lonCenter: Double, latSubDeg: Double,
                             sunDir: DoubleArray, towardObs: DoubleArray, ambient: Double,
                             poleEq: DoubleArray): Bitmap {
        val size = (renderRad * 2f * extent).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val out = IntArray(size * size)
        val o = Astro.normalize(towardObs.copyOf())
        val po = poleEq[0] * o[0] + poleEq[1] * o[1] + poleEq[2] * o[2]
        val eY = Astro.normalize(doubleArrayOf(poleEq[0] - o[0] * po, poleEq[1] - o[1] * po, poleEq[2] - o[2] * po))
        val eX = cross(eY, o)
        val sinLat0 = po
        val cosLat0 = sqrt(max(0.0, 1.0 - po * po))
        val cosA = cos(axisAng); val sinA = sin(axisAng)
        val c = size / 2.0
        for (py in 0 until size) {
            val nyS = (c - (py + 0.5)) / renderRad
            for (px in 0 until size) {
                val nxS = ((px + 0.5) - c) / renderRad
                val nx = nxS * cosA - nyS * sinA
                val ny = nxS * sinA + nyS * cosA
                var col = 0
                var bestZ = -1e9
                val r2 = nx * nx + ny * ny
                if (r2 <= 1.0) {
                    val nz = sqrt(1.0 - r2)
                    val sinLat = (ny * cosLat0 + nz * sinLat0).coerceIn(-1.0, 1.0)
                    val lat = asin(sinLat) * Astro.R2D
                    val dLon = atan2(nx, nz * cosLat0 - ny * sinLat0) * Astro.R2D
                    val lon = lonCenter + dLon
                    var u = (lon + 180.0) / 360.0
                    u -= floor(u)
                    val v = (90.0 - lat) / 180.0
                    var tc = sampleTex565(tex, u.toFloat(), v.toFloat())
                    val nnx = nx * eX[0] + ny * eY[0] + nz * o[0]
                    val nny = nx * eX[1] + ny * eY[1] + nz * o[1]
                    val nnz = nx * eX[2] + ny * eY[2] + nz * o[2]
                    val light = (nnx * sunDir[0] + nny * sunDir[1] + nnz * sunDir[2]).coerceIn(0.0, 1.0)
                    tc = scaleRgb(tc, ambient + (1.0 - ambient) * light)
                    col = tc
                    bestZ = nz
                }
                if (ringTex != null && abs(sinLat0) > 0.02) {
                    val t = -ny * cosLat0 / sinLat0
                    val r3 = sqrt(nx * nx + ny * ny + t * t)
                    if (r3 >= 1.527 && r3 <= 2.267 && t > bestZ) {
                        val ru = ((r3 - 1.527) / 0.74).toFloat()
                        var rc = sampleTex(ringTex, ru, 0.5f)
                        if (Color.alpha(rc) > 0) {
                            val rl = poleEq[0] * sunDir[0] + poleEq[1] * sunDir[1] + poleEq[2] * sunDir[2]
                            rc = scaleRgb(rc, 0.35 + 0.65 * abs(rl))
                            col = if (bestZ > -1e8) blendOver(rc, col) else premult(rc)
                        }
                    }
                }
                out[py * size + px] = col
            }
        }
        bmp.setPixels(out, 0, size, 0, 0, size, size)
        return bmp
    }

    /** Geometric (x1.41) size buckets: a disc is re-rendered only when the
     *  zoom crosses a bucket, then drawn scaled by at most that factor.
     *  This keeps pinch zoom smooth at deep zoom (no per-frame re-renders). */
    private fun snappedRadius(radPx: Float, cap: Float): Float {
        val r = minOf(radPx, cap)
        if (r <= 16f) return r
        val level = floor(log10(r / 16.0) / 0.150515).toInt()
        return minOf((16.0 * 10.0.pow(level * 0.150515)).toFloat(), cap)
    }

    private fun texturedBodyDisc(name: String, radPx: Float, geocentricEq: DoubleArray,
                                 distAU: Double, sunPos: Astro.BodyPos, rot: Astro.Rot,
                                 ambient: Double): DiscCache? {
        val cat = catalog ?: return null
        val info = bodyInfo[name] ?: return null
        val tex = cat.planetTex565(name) ?: return null
        val towardObs = Astro.normalize(doubleArrayOf(-geocentricEq[0], -geocentricEq[1], -geocentricEq[2]))
        val sunEq = Astro.eqVector(sunPos.raDeg, sunPos.decDeg)
        val jd = Astro.julianDate(timeMs)
        val d = jd - 2451545.0
        val sunDir: DoubleArray
        val lonCenter: Double
        if (name == "Sun") {
            sunDir = towardObs.copyOf()
            lonCenter = Astro.norm360(360.0 - (info.w0 + info.rate * d))
        } else {
            val relSun = doubleArrayOf(
                geocentricEq[0] * distAU - sunEq[0] * sunPos.distAU,
                geocentricEq[1] * distAU - sunEq[1] * sunPos.distAU,
                geocentricEq[2] * distAU - sunEq[2] * sunPos.distAU)
            sunDir = Astro.normalize(doubleArrayOf(-relSun[0], -relSun[1], -relSun[2]))
            lonCenter = if (name == "Moon") 0.0
                else Astro.norm360(360.0 - (info.w0 + info.rate * d))
        }
        val poleEq = Astro.eqVector(info.poleRa, info.poleDec)
        val poleH = DoubleArray(3); rot.toHorizon(poleEq, poleH)
        val geoH = DoubleArray(3); rot.toHorizon(geocentricEq, geoH)
        val azP = atan2(geoH[0], geoH[1])
        val rVec = doubleArrayOf(cos(azP), -sin(azP), 0.0)
        val uVec = cross(rVec, geoH)
        val axisAng = atan2(
            poleH[0] * rVec[0] + poleH[1] * rVec[1] + poleH[2] * rVec[2],
            poleH[0] * uVec[0] + poleH[1] * uVec[1] + poleH[2] * uVec[2])
        val latSubDeg = asin((poleEq[0] * towardObs[0] + poleEq[1] * towardObs[1] +
            poleEq[2] * towardObs[2]).coerceIn(-1.0, 1.0)) * Astro.R2D
        val cap = if (name == "Saturn") 240f else 512f
        val renderRad = snappedRadius(radPx, cap)
        val key = "${(renderRad / 4).toInt()}:${(lonCenter / 0.25).toInt()}:" +
            "${(axisAng / 0.02).toInt()}:${(latSubDeg / 0.25).toInt()}:${timeMs / 1800000L}"
        discCache[name]?.let { if (it.key == key) return it }
        val extent = if (name == "Saturn") 2.35f else 1f
        val bmp = renderSphere(tex, if (name == "Saturn") cat.planetTex["SaturnRing"] else null, renderRad, extent,
            axisAng, lonCenter, latSubDeg, sunDir, towardObs, ambient, poleEq)
        val cache = DiscCache(bmp, renderRad, key)
        val old = discCache.put(name, cache)
        if (old != null && old.bmp !== bmp) old.bmp.recycle()
        return cache
    }

    private fun drawTexturedBody(canvas: Canvas, name: String, radPx: Float, cx: Float, cy: Float,
                                 geocentricEq: DoubleArray, distAU: Double,
                                 sunPos: Astro.BodyPos, rot: Astro.Rot, ambient: Double): Boolean {
        val cache = texturedBodyDisc(name, radPx, geocentricEq, distAU, sunPos, rot, ambient) ?: return false
        val drawSize = cache.bmp.width * (radPx / cache.renderRad)
        spriteRect.set(cx - drawSize / 2f, cy - drawSize / 2f, cx + drawSize / 2f, cy + drawSize / 2f)
        spritePaint.alpha = 255
        canvas.drawBitmap(cache.bmp, null, spriteRect, spritePaint)
        spritePaint.alpha = 255
        return true
    }

    private fun buildSkyGrid(): Pair<DoubleArray, FloatArray> {
        val basis = Catalog.galacticBasis()
        val verts = (skyRows + 1) * (skyCols + 1)
        val eq = DoubleArray(verts * 3)
        val uv = FloatArray(verts * 2)
        for (r in 0..skyRows) {
            val b = 90.0 - r * 180.0 / skyRows
            for (c in 0..skyCols) {
                val l = -180.0 + c * 360.0 / skyCols
                val v = Catalog.galToEq(basis, l, b)
                val idx = r * (skyCols + 1) + c
                eq[idx * 3] = v[0]; eq[idx * 3 + 1] = v[1]; eq[idx * 3 + 2] = v[2]
                uv[idx * 2] = ((180.0 - l) / 360.0).toFloat()
                uv[idx * 2 + 1] = ((90.0 - b) / 180.0).toFloat()
            }
        }
        return Pair(eq, uv)
    }

    private fun drawSkyTexture(canvas: Canvas, proj: Projector, rot: Astro.Rot,
                               w: Float, h: Float, texAlpha: Float) {
        val tex = catalog?.skyTexture ?: return
        val eq = skyGrid.first; val uv = skyGrid.second
        val cols = skyCols; val rows = skyRows
        val verts = (cols + 1) * (rows + 1)
        val pts = FloatArray(verts * 2)
        val valid = BooleanArray(verts)
        val vin = DoubleArray(3); val vh = DoubleArray(3); val tmp = FloatArray(2)
        for (i in 0 until verts) {
            vin[0] = eq[i * 3]; vin[1] = eq[i * 3 + 1]; vin[2] = eq[i * 3 + 2]
            rot.toHorizon(vin, vh)
            if (proj.project(vh, tmp)) {
                pts[i * 2] = tmp[0]; pts[i * 2 + 1] = tmp[1]; valid[i] = true
            }
        }
        texPaint.alpha = (texAlpha * 255).toInt().coerceIn(0, 255)
        texPaint.colorFilter = if (nightMode) nightTexFilter else enhanceTexFilter
        val src = FloatArray(6); val dst = FloatArray(6)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val i00 = r * (cols + 1) + c
                val i10 = i00 + 1; val i01 = i00 + cols + 1; val i11 = i01 + 1
                if (!(valid[i00] && valid[i10] && valid[i01] && valid[i11])) continue
                val minX = minOf(pts[i00 * 2], pts[i10 * 2], pts[i01 * 2], pts[i11 * 2])
                val maxX = maxOf(pts[i00 * 2], pts[i10 * 2], pts[i01 * 2], pts[i11 * 2])
                val minY = minOf(pts[i00 * 2 + 1], pts[i10 * 2 + 1], pts[i01 * 2 + 1], pts[i11 * 2 + 1])
                val maxY = maxOf(pts[i00 * 2 + 1], pts[i10 * 2 + 1], pts[i01 * 2 + 1], pts[i11 * 2 + 1])
                if (maxX < -40f || minX > w + 40f || maxY < -40f || minY > h + 40f) continue
                src[0] = uv[i00 * 2] * tex.width; src[1] = uv[i00 * 2 + 1] * tex.height
                src[2] = uv[i10 * 2] * tex.width; src[3] = uv[i10 * 2 + 1] * tex.height
                src[4] = uv[i01 * 2] * tex.width; src[5] = uv[i01 * 2 + 1] * tex.height
                dst[0] = pts[i00 * 2]; dst[1] = pts[i00 * 2 + 1]
                dst[2] = pts[i10 * 2]; dst[3] = pts[i10 * 2 + 1]
                dst[4] = pts[i01 * 2]; dst[5] = pts[i01 * 2 + 1]
                if (!skyMatrix.setPolyToPoly(src, 0, dst, 0, 3)) continue
                skyQuad.reset()
                skyQuad.moveTo(pts[i00 * 2], pts[i00 * 2 + 1])
                skyQuad.lineTo(pts[i10 * 2], pts[i10 * 2 + 1])
                skyQuad.lineTo(pts[i11 * 2], pts[i11 * 2 + 1])
                skyQuad.lineTo(pts[i01 * 2], pts[i01 * 2 + 1])
                skyQuad.close()
                canvas.save()
                canvas.clipPath(skyQuad)
                canvas.concat(skyMatrix)
                canvas.drawBitmap(tex, 0f, 0f, texPaint)
                canvas.restore()
            }
        }
        texPaint.colorFilter = null
        texPaint.alpha = 255
    }

    // ---------- procedural textures / terrain ----------

    private fun makeGlowSprite(r: Int, g: Int, b: Int, dark: Boolean = false): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val cnv = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val c = size / 2f
        if (dark) {
            p.shader = RadialGradient(c, c, size / 2f,
                intArrayOf(Color.argb(255, r, g, b), Color.argb(150, r, g, b), Color.argb(0, r, g, b)),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        } else {
            p.shader = RadialGradient(c, c, size / 2f,
                intArrayOf(Color.argb(255, 255, 255, 255),
                    Color.argb(200, (255 + r) / 2, (255 + g) / 2, (255 + b) / 2),
                    Color.argb(70, r, g, b), Color.argb(0, r, g, b)),
                floatArrayOf(0f, 0.18f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }
        cnv.drawRect(0f, 0f, size.toFloat(), size.toFloat(), p)
        return bmp
    }

    private fun spriteForBv(bv: Double): Bitmap = when {
        bv < 0.1 -> spriteBlue
        bv < 0.5 -> spriteWhite
        bv < 0.85 -> spriteYellow
        bv < 1.15 -> spriteOrange
        else -> spriteRed
    }

    private fun drawLabelShadow(canvas: Canvas, text: String, x: Float, y: Float, color: Int, sizeDp: Float) {
        textPaint.alpha = 255
        textPaint.textSize = dp(sizeDp)
        textPaint.color = Color.argb(Color.alpha(color), 10, 10, 18)
        canvas.drawText(text, x + dp(1.2f), y + dp(1.2f), textPaint)
        textPaint.color = color
        canvas.drawText(text, x, y, textPaint)
        textPaint.alpha = 255
    }

    private fun buildTerrain(): FloatArray {
        val rnd = kotlin.random.Random(20261225)
        var cur = DoubleArray(360) { rnd.nextDouble(-1.0, 1.0) }
        repeat(3) {
            val nxt = DoubleArray(360)
            for (i in 0 until 360) {
                var s = 0.0
                for (k in -3..3) s += cur[(i + k + 360) % 360]
                nxt[i] = s / 7.0
            }
            cur = nxt
        }
        val trees = List(200) { Triple(rnd.nextDouble(360.0), rnd.nextDouble(0.6, 1.6), rnd.nextDouble(0.6, 2.1)) }
        val out = FloatArray(3600)
        for (i in 0 until 3600) {
            val az = i / 10.0
            val lo = az.toInt() % 360
            val frac = az - az.toInt()
            val hillRaw = cur[lo] * (1.0 - frac) + cur[(lo + 1) % 360] * frac
            var alt = (1.4 + hillRaw * 1.35).coerceIn(0.25, 4.2)
            for ((tc, tw, ta) in trees) {
                var d = az - tc
                if (d > 180.0) d -= 360.0
                if (d < -180.0) d += 360.0
                if (abs(d) < tw * 3.5) alt += ta * exp(-(d * d) / (2 * tw * tw))
            }
            out[i] = alt.coerceIn(0.15, 6.0).toFloat()
        }
        return out
    }

    private fun terrainAltAt(azDeg: Double): Float {
        var a = azDeg % 360.0
        if (a < 0) a += 360.0
        return terrainHeights[(a * 10).toInt() % 3600]
    }

    private fun drawTerrain(canvas: Canvas, proj: Projector, w: Float, h: Float, sunAlt: Double) {
        val fillColor = when {
            nightMode -> Color.rgb(26, 9, 7)
            sunAlt > 0 -> Color.rgb(34, 50, 38)
            sunAlt > -12 -> Color.rgb(14, 20, 28)
            else -> Color.rgb(6, 9, 16)
        }
        val rimColor = if (nightMode) Color.argb(110, 255, 120, 90) else Color.argb(100, 190, 205, 230)
        val sp = FloatArray(2)
        val run = ArrayList<FloatArray>()
        fun flush() {
            if (run.size >= 2) {
                val path = Path()
                path.moveTo(run[0][0], run[0][1])
                for (i in 1 until run.size) path.lineTo(run[i][0], run[i][1])
                path.lineTo(run[run.size - 1][0], h + dp(60f))
                path.lineTo(run[0][0], h + dp(60f))
                path.close()
                paint.style = Paint.Style.FILL
                paint.color = fillColor
                paint.alpha = 255
                paint.shader = null
                canvas.drawPath(path, paint)
                val rim = Path()
                rim.moveTo(run[0][0], run[0][1])
                for (i in 1 until run.size) rim.lineTo(run[i][0], run[i][1])
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(1.2f)
                paint.color = rimColor
                canvas.drawPath(rim, paint)
                paint.style = Paint.Style.FILL
            }
            run.clear()
        }
        var az = 0.0
        while (az < 360.0) {
            val v = Astro.horizonVector(terrainAltAt(az).toDouble(), az)
            if (proj.project(v, sp) && sp[0] > -dp(120f) && sp[0] < w + dp(120f) && sp[1] < h + dp(300f)) {
                val pt = floatArrayOf(sp[0], sp[1])
                val prev = run.lastOrNull()
                if (prev != null && hypot((pt[0] - prev[0]).toDouble(), (pt[1] - prev[1]).toDouble()) > max(w, h) * 0.9f) flush()
                run.add(pt)
            } else flush()
            az += 0.5
        }
        flush()
        // Cardinal labels sitting just above the skyline.
        val lc = if (nightMode) Color.rgb(255, 120, 90) else Color.rgb(210, 225, 255)
        textPaint.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        val cards = arrayOf("N" to 0.0, "E" to 90.0, "S" to 180.0, "W" to 270.0)
        val pt2 = FloatArray(2)
        for ((txt, azd) in cards) {
            val v = Astro.horizonVector((terrainAltAt(azd) + 1.3).toDouble(), azd)
            if (proj.project(v, pt2) && pt2[0] in 0f..w && pt2[1] in 0f..h) {
                textPaint.textSize = dp(14f)
                val tw = textPaint.measureText(txt)
                drawLabelShadow(canvas, txt, pt2[0] - tw / 2f, pt2[1], lc, 14f)
            }
        }
        textPaint.typeface = android.graphics.Typeface.DEFAULT
    }

    private fun drawSaturnRings(canvas: Canvas, sx: Float, sy: Float, rad: Float, front: Boolean) {
        canvas.save()
        canvas.rotate(-18f, sx, sy)
        paint.style = Paint.Style.STROKE
        val bands = listOf(
            Triple(1.35f, 1.8f, 100), Triple(1.75f, 2.6f, 170),
            Triple(2.15f, 1.8f, 120), Triple(2.5f, 1.1f, 75))
        for ((f, wdt, a) in bands) {
            paint.strokeWidth = dp(wdt)
            paint.color = if (nightMode) Color.argb(a, 255, 130, 90) else Color.argb(a, 240, 220, 170)
            val left = sx - rad * f; val top = sy - rad * f * 0.32f
            val right = sx + rad * f; val bottom = sy + rad * f * 0.32f
            if (front) canvas.drawArc(RectF(left, top, right, bottom), 0f, 180f, false, paint)
            else canvas.drawOval(RectF(left, top, right, bottom), paint)
        }
        canvas.restore()
        paint.style = Paint.Style.FILL
        paint.alpha = 255
    }

    private fun drawPlanetSurface(canvas: Canvas, name: String, sx: Float, sy: Float, rad: Float) {
        val clip = Path()
        clip.addCircle(sx, sy, rad, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        paint.style = Paint.Style.FILL
        when (name) {
            "Jupiter" -> {
                canvas.save()
                canvas.rotate(-8f, sx, sy)
                val bands = listOf(
                    Triple(-0.50f, -0.34f, Color.rgb(214, 192, 160)),
                    Triple(-0.34f, -0.20f, Color.rgb(176, 132, 96)),
                    Triple(-0.20f, -0.06f, Color.rgb(226, 204, 168)),
                    Triple(-0.06f, 0.07f, Color.rgb(196, 138, 96)),
                    Triple(0.07f, 0.20f, Color.rgb(232, 214, 178)),
                    Triple(0.20f, 0.33f, Color.rgb(188, 144, 104)),
                    Triple(0.33f, 0.50f, Color.rgb(218, 196, 166)))
                paint.alpha = 235
                for ((y0, y1, col) in bands) {
                    paint.color = col
                    canvas.drawRect(sx - rad * 1.3f, sy + y0 * rad, sx + rad * 1.3f, sy + y1 * rad + 1f, paint)
                }
                paint.color = Color.rgb(198, 96, 64)
                paint.alpha = 200
                canvas.drawOval(RectF(sx + rad * 0.12f, sy + rad * 0.10f, sx + rad * 0.62f, sy + rad * 0.34f), paint)
                canvas.restore()
            }
            "Saturn" -> {
                canvas.save()
                canvas.rotate(-8f, sx, sy)
                val bands = listOf(
                    Triple(-0.50f, -0.25f, Color.rgb(232, 214, 168)),
                    Triple(-0.25f, 0.0f, Color.rgb(214, 192, 140)),
                    Triple(0.0f, 0.25f, Color.rgb(226, 206, 158)),
                    Triple(0.25f, 0.50f, Color.rgb(208, 186, 134)))
                paint.alpha = 210
                for ((y0, y1, col) in bands) {
                    paint.color = col
                    canvas.drawRect(sx - rad * 1.3f, sy + y0 * rad, sx + rad * 1.3f, sy + y1 * rad + 1f, paint)
                }
                canvas.restore()
            }
            "Mars" -> {
                paint.alpha = 255
                paint.color = Color.argb(70, 110, 60, 40)
                canvas.drawOval(RectF(sx - rad * 0.7f, sy + rad * 0.05f, sx + rad * 0.45f, sy + rad * 0.55f), paint)
                paint.color = Color.argb(110, 255, 200, 160)
                canvas.drawOval(RectF(sx - rad * 0.5f, sy - rad * 0.75f, sx + rad * 0.3f, sy - rad * 0.25f), paint)
            }
            "Venus" -> {
                paint.alpha = 255
                paint.color = Color.argb(46, 255, 244, 214)
                canvas.drawOval(RectF(sx - rad * 0.95f, sy - rad * 0.35f, sx + rad * 0.95f, sy - rad * 0.02f), paint)
                canvas.drawOval(RectF(sx - rad * 0.95f, sy + rad * 0.18f, sx + rad * 0.95f, sy + rad * 0.42f), paint)
            }
            else -> {}
        }
        canvas.restore()
        paint.alpha = 255
    }

    private fun buildMoonSpots(): List<Triple<Float, Float, Float>> {
        val rnd = kotlin.random.Random(42)
        val out = ArrayList<Triple<Float, Float, Float>>()
        while (out.size < 30) {
            val x = (rnd.nextFloat() * 2f - 1f)
            val y = (rnd.nextFloat() * 2f - 1f)
            if (hypot(x.toDouble(), y.toDouble()) > 0.9) continue
            out.add(Triple(x, y, rnd.nextFloat() * 0.07f + 0.03f))
        }
        return out
    }

    private fun drawMoonSurface(canvas: Canvas, sx: Float, sy: Float, rM: Float) {
        val clip = Path()
        clip.addCircle(sx, sy, rM, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        paint.style = Paint.Style.FILL
        // Maria (dark plains)
        paint.color = Color.argb(52, 105, 115, 135)
        val maria = listOf(
            Triple(-0.25f, -0.35f, 0.42f), Triple(0.30f, -0.15f, 0.34f),
            Triple(-0.05f, 0.05f, 0.28f), Triple(0.15f, 0.35f, 0.22f))
        for ((mx, my, mr) in maria) {
            canvas.drawOval(RectF(sx + (mx - mr) * rM, sy + (my - mr) * rM,
                sx + (mx + mr) * rM, sy + (my + mr) * rM), paint)
        }
        // Craters
        paint.color = Color.argb(90, 138, 144, 158)
        for ((cx, cy, cr) in moonSpots) {
            canvas.drawCircle(sx + cx * rM, sy + cy * rM, max(cr * rM, dp(0.8f)), paint)
        }
        canvas.restore()
        paint.alpha = 255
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
    private var lastTapMs = 0L

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; lastX = ev.x; lastY = ev.y
                downTime = System.currentTimeMillis(); moved = 0f
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (ev.pointerCount == 2) {
                    pinchPrev = pointerDist(ev)
                    lastX = ev.getX(0); lastY = ev.getY(0)
                }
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
                        // Zoom toward the pinch midpoint: the sky direction under
                        // the fingers stays under the fingers.
                        val mx = (ev.getX(0) + ev.getX(1)) / 2f
                        val my = (ev.getY(0) + ev.getY(1)) / 2f
                        if (!motionMode) {
                            val dirMid = directionAtPixel(mx, my)
                            fovDeg = (fovDeg * pinchPrev / d).coerceIn(0.03f, 120f)
                            applyCenterForPixelDir(dirMid, mx, my)
                        } else {
                            fovDeg = (fovDeg * pinchPrev / d).coerceIn(0.03f, 120f)
                        }
                    }
                    pinchPrev = d; moved += 50f
                }
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (ev.pointerCount <= 2) {
                    pinchPrev = 0f
                    // Re-anchor pan to the finger that stays down (no jump).
                    val rem = if (ev.actionIndex == 0) 1 else 0
                    if (ev.pointerCount > rem) { lastX = ev.getX(rem); lastY = ev.getY(rem) }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (moved < dp(12f) && System.currentTimeMillis() - downTime < 600) {
                    val nowTap = System.currentTimeMillis()
                    if (motionMode && selected != null && nowTap - lastTapMs < 400) {
                        lastTapMs = 0
                        onCalibrateRequest?.invoke()
                    } else {
                        lastTapMs = nowTap
                        selectAt(ev.x, ev.y)
                    }
                }
            }
        }
        return true
    }

    /** World (horizon ENU) direction under a screen pixel at the current centre/fov. */
    private fun directionAtPixel(mx: Float, my: Float): DoubleArray {
        val c = centerVector()
        val azC = if (hypot(c[0], c[1]) > 1e-4) atan2(c[0], c[1]) else centerAzDeg * Astro.D2R
        val r = doubleArrayOf(cos(azC), -sin(azC), 0.0)
        val u = cross(r, c)
        val focal = (height / 2.0) / tan(fovDeg * Astro.D2R / 2.0)
        val tx = (mx - width / 2f) / focal
        val ty = (height / 2f - my) / focal
        return Astro.normalize(doubleArrayOf(
            c[0] + tx * r[0] + ty * u[0],
            c[1] + tx * r[1] + ty * u[1],
            c[2] + tx * r[2] + ty * u[2]))
    }

    /** Move the centre so [dirMid] projects back to pixel (mx, my) at the new fov. */
    private fun applyCenterForPixelDir(dirMid: DoubleArray, mx: Float, my: Float) {
        if (motionMode || height == 0) return
        var cen = centerVector()
        val focal = (height / 2.0) / tan(fovDeg * Astro.D2R / 2.0)
        val tx = (mx - width / 2f) / focal
        val ty = (height / 2f - my) / focal
        repeat(6) {
            val azC = if (hypot(cen[0], cen[1]) > 1e-4) atan2(cen[0], cen[1]) else centerAzDeg * Astro.D2R
            val r = doubleArrayOf(cos(azC), -sin(azC), 0.0)
            val u = cross(r, cen)
            cen = Astro.normalize(doubleArrayOf(
                dirMid[0] - tx * r[0] - ty * u[0],
                dirMid[1] - tx * r[1] - ty * u[1],
                dirMid[2] - tx * r[2] - ty * u[2]))
        }
        val aa = Astro.altAzFromHorizon(cen)
        setCenterAltAz(aa[0].coerceIn(-2.0, 89.0), aa[1])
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
