package com.stellariumclone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

data class Star(val hip: Int, val raDeg: Double, val decDeg: Double, val mag: Double,
                val bv: Double, val cst: String, val name: String,
                val x: Double, val y: Double, val z: Double, val color: Int)

data class Dso(val name: String, val raDeg: Double, val decDeg: Double, val mag: Double,
               val type: String, val cst: String, val x: Double, val y: Double, val z: Double)

data class Constellation(val abbr: String, val name: String,
                         val lines: List<IntArray>, val labelRa: Double, val labelDec: Double)

data class SkyObj(val name: String, val kind: String, val raDeg: Double, val decDeg: Double,
                  val mag: Double, val detail: String = "", val hip: Int = 0)

/** Decoded texture pixels (row-major ARGB), kept instead of the Bitmap to save memory. */
class TexData(val pix: IntArray, val w: Int, val h: Int)

/** RGB_565 texture pixels (little-endian 16-bit per pixel): half the memory
 *  of ARGB arrays, plenty for photographic surface maps. */
class TexData565(val pix: ByteArray, val w: Int, val h: Int)

class Catalog {
    val stars = ArrayList<Star>()
    val starByHip = HashMap<Int, Star>()
    val dsos = ArrayList<Dso>()
    val constellations = ArrayList<Constellation>()
    /** Photographic all-sky texture (Mellinger panorama via NOAA SOS, galactic equirectangular). */
    var skyTexture: Bitmap? = null
    /** Small textures kept as ARGB arrays (currently only "SaturnRing"). */
    val planetTex = HashMap<String, TexData>()
    private var appCtx: Context? = null
    // Surface maps as RGB_565, loaded lazily on first zoomed view and
    // LRU-evicted above ~48 MB retained (access-order LinkedHashMap).
    private val tex565Cache = LinkedHashMap<String, TexData565>(16, 0.75f, true)
    /** Milky Way band points as equatorial unit vectors (sampled in SkyView init helper). */
    val milkyWay: List<DoubleArray> = buildMilkyWay()
    /** Dark dust-lane points along the band (drawn as soft dark sprites over the glow). */
    val milkyWayDust: List<DoubleArray> = buildMilkyWayDust()

    fun load(ctx: Context) {
        appCtx = ctx.applicationContext
        ctx.assets.open("stars.txt").use { input ->
            BufferedReader(InputStreamReader(input, "UTF-8")).forEachLine { line ->
                val p = line.split('\t')
                if (p.size < 7) return@forEachLine
                val ra = p[1].toDoubleOrNull() ?: return@forEachLine
                val dec = p[2].toDoubleOrNull() ?: return@forEachLine
                val v = Astro.eqVector(ra, dec)
                val bv = p[4].toDoubleOrNull() ?: 0.65
                val st = Star(p[0].toIntOrNull() ?: 0, ra, dec, p[3].toDoubleOrNull() ?: 6.0,
                              bv, p[5], p[6], v[0], v[1], v[2], bvColor(bv))
                stars.add(st)
                if (st.hip != 0) starByHip[st.hip] = st
            }
        }
        ctx.assets.open("constellations.txt").use { input ->
            BufferedReader(InputStreamReader(input, "UTF-8")).forEachLine { line ->
                val p = line.split('\t')
                if (p.size < 3) return@forEachLine
                val lines = p[2].split(';').mapNotNull { seg ->
                    val ids = seg.split(',').mapNotNull { it.toIntOrNull() }.filter { starByHip.containsKey(it) }
                    if (ids.size >= 2) ids.toIntArray() else null
                }
                if (lines.isEmpty()) return@forEachLine
                // label point = mean equatorial vector of all line stars
                var sx = 0.0; var sy = 0.0; var sz = 0.0; var n = 0
                for (l in lines) for (id in l) {
                    val s = starByHip[id] ?: continue
                    sx += s.x; sy += s.y; sz += s.z; n++
                }
                val rd = if (n > 0) Astro.raDecFromEq(Astro.normalize(doubleArrayOf(sx, sy, sz))) else doubleArrayOf(0.0, 0.0)
                constellations.add(Constellation(p[0], p[1], lines, rd[0], rd[1]))
            }
        }
        ctx.assets.open("messier.txt").use { input ->
            BufferedReader(InputStreamReader(input, "UTF-8")).forEachLine { line ->
                val p = line.split('\t')
                if (p.size < 6) return@forEachLine
                val ra = p[1].toDoubleOrNull() ?: return@forEachLine
                val dec = p[2].toDoubleOrNull() ?: return@forEachLine
                val v = Astro.eqVector(ra, dec)
                dsos.add(Dso(p[0], ra, dec, p[3].toDoubleOrNull() ?: 9.0, p[4], p[5], v[0], v[1], v[2]))
            }
        }
        loadTextures(ctx)
    }

    private fun loadTextures(ctx: Context) {
        try {
            ctx.assets.open("textures/sky_milkyway.jpg").use {
                skyTexture = BitmapFactory.decodeStream(it)
            }
        } catch (e: Exception) { }
        // Pre-decode the bodies most often viewed zoomed-in (background thread
        // here); the rest load lazily via planetTex565() under the memory cap.
        planetTex565("Moon"); planetTex565("Jupiter"); planetTex565("Sun")
        try {
            ctx.assets.open("textures/saturn_ring.png").use { inp ->
                val bmp = BitmapFactory.decodeStream(inp)
                if (bmp != null) {
                    val arr = IntArray(bmp.width * bmp.height)
                    bmp.getPixels(arr, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                    planetTex["SaturnRing"] = TexData(arr, bmp.width, bmp.height)
                    bmp.recycle()
                }
            }
        } catch (e: Exception) { }
    }

    /** Lazy, memory-capped access to a body's surface map (RGB_565 bytes). */
    @Synchronized
    fun planetTex565(name: String): TexData565? {
        tex565Cache[name]?.let { return it }
        val ctx = appCtx ?: return null
        return try {
            val tex = ctx.assets.open("textures/${name.lowercase()}.jpg").use { inp ->
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                val bmp = BitmapFactory.decodeStream(inp, null, opts) ?: return null
                try {
                    val bytes = ByteArray(bmp.width * bmp.height * 2)
                    bmp.copyPixelsToBuffer(java.nio.ByteBuffer.wrap(bytes))
                    TexData565(bytes, bmp.width, bmp.height)
                } finally {
                    bmp.recycle()
                }
            } ?: return null
            tex565Cache[name] = tex
            var total = tex565Cache.values.sumOf { it.pix.size }
            val it = tex565Cache.entries.iterator()
            while (total > 48_000_000 && it.hasNext()) {
                val e = it.next()
                if (e.key != name) { total -= e.value.pix.size; it.remove() }
            }
            tex
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        fun bvColor(bv: Double): Int {
            // Subtle blackbody tint from B-V: most stars are near-white.
            var r = 255; var g = 255; var b = 255
            when {
                bv < 0.0 -> { r = 188; g = 209; b = 255 }
                bv < 0.3 -> { r = 214; g = 227; b = 255 }
                bv < 0.6 -> { r = 255; g = 250; b = 240 }
                bv < 0.9 -> { r = 255; g = 238; b = 201 }
                bv < 1.2 -> { r = 255; g = 215; b = 162 }
                else -> { r = 255; g = 182; b = 132 }
            }
            return Color.rgb(r, g, b)
        }

        /** Galactic basis in equatorial coords: (centre dir, l=90 dir, north gal pole). */
        fun galacticBasis(): Triple<DoubleArray, DoubleArray, DoubleArray> {
            val raP = 192.8595 * Astro.D2R; val decP = 27.1284 * Astro.D2R
            val gp = doubleArrayOf(cos(decP) * cos(raP), cos(decP) * sin(raP), sin(decP))
            val gcRa = 266.405 * Astro.D2R; val gcDec = -28.936175 * Astro.D2R
            val gc = doubleArrayOf(cos(gcDec) * cos(gcRa), cos(gcDec) * sin(gcRa), sin(gcDec))
            val tn = Astro.normalize(doubleArrayOf(
                gp[1]*gc[2]-gp[2]*gc[1], gp[2]*gc[0]-gp[0]*gc[2], gp[0]*gc[1]-gp[1]*gc[0]))
            return Triple(gc, tn, gp)
        }

        fun galToEq(basis: Triple<DoubleArray, DoubleArray, DoubleArray>,
                            lDeg: Double, bDeg: Double): DoubleArray {
            val lr = lDeg * Astro.D2R; val br = bDeg * Astro.D2R
            val v = DoubleArray(3) { i ->
                basis.first[i] * cos(br) * cos(lr) + basis.second[i] * cos(br) * sin(lr) + basis.third[i] * sin(br)
            }
            return Astro.normalize(v)
        }

        private fun angDiff(a: Double, b: Double): Double {
            var d = (a - b) % 360.0
            if (d > 180.0) d -= 360.0
            if (d < -180.0) d += 360.0
            return d
        }

        private fun gauss(l: Double, centre: Double, sigma: Double): Double {
            val d = angDiff(l, centre)
            return exp(-(d * d) / (2 * sigma * sigma))
        }

        /** Milky Way glow points: density-weighted toward the galactic centre
         *  (l~0, Sagittarius) and the Cygnus/Local-arm brightenings, with a
         *  concentrated latitude profile. */
        private fun buildMilkyWay(): List<DoubleArray> {
            val basis = galacticBasis()
            val out = ArrayList<DoubleArray>(800)
            var seed = 987654321L
            fun rnd(): Double { seed = seed * 6364136223846793005L + 1442695040888963407L; return ((seed ushr 33) % 10000) / 10000.0 }
            var guard = 0
            while (out.size < 760 && guard++ < 30000) {
                val l = rnd() * 360.0
                val w = 0.30 + 1.15 * gauss(l, 0.0, 28.0) + 0.55 * gauss(l, 80.0, 16.0) + 0.45 * gauss(l, 245.0, 20.0)
                if (rnd() * 1.9 > w) continue
                val b = ((rnd() + rnd() + rnd()) / 3.0 - 0.5) * 2.0 * 8.0
                out.add(galToEq(basis, l, b))
            }
            return out
        }

        /** Dark rift points: a wavy lane along the plane, strongest near the
         *  galactic centre and the Cygnus rift (l~70). */
        private fun buildMilkyWayDust(): List<DoubleArray> {
            val basis = galacticBasis()
            val out = ArrayList<DoubleArray>(360)
            var seed = 192837465L
            fun rnd(): Double { seed = seed * 6364136223846793005L + 1442695040888963407L; return ((seed ushr 33) % 10000) / 10000.0 }
            var guard = 0
            while (out.size < 340 && guard++ < 20000) {
                val l = rnd() * 360.0
                val w = 0.35 + 0.85 * gauss(l, 70.0, 35.0) + 0.95 * gauss(l, 0.0, 25.0)
                if (rnd() * 1.65 > w) continue
                val lane = 2.2 * sin(l * 3.0 * Astro.D2R)
                val b = lane + (rnd() - 0.5) * 3.2
                out.add(galToEq(basis, l, b))
            }
            return out
        }
    }
}
