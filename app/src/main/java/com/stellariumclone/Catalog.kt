package com.stellariumclone

import android.content.Context
import android.graphics.Color
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.math.cos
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

class Catalog {
    val stars = ArrayList<Star>()
    val starByHip = HashMap<Int, Star>()
    val dsos = ArrayList<Dso>()
    val constellations = ArrayList<Constellation>()
    /** Milky Way band points as equatorial unit vectors (sampled in SkyView init helper). */
    val milkyWay: List<DoubleArray> = buildMilkyWay()

    fun load(ctx: Context) {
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
    }

    companion object {
        fun bvColor(bv: Double): Int {
            // crude blackbody-ish tint from B-V index
            var r = 255; var g = 255; var b = 255
            when {
                bv < 0.0 -> { r = 205; g = 220; b = 255 }
                bv < 0.3 -> { r = 230; g = 238; b = 255 }
                bv < 0.6 -> { r = 255; g = 246; b = 230 }
                bv < 0.9 -> { r = 255; g = 232; b = 190 }
                bv < 1.2 -> { r = 255; g = 205; b = 140 }
                else -> { r = 255; g = 170; b = 110 }
            }
            return Color.rgb(r, g, b)
        }

        /** Points along the galactic equator (Milky Way band), galactic -> equatorial. */
        private fun buildMilkyWay(): List<DoubleArray> {
            // Galactic north pole J2000: RA 192.8595, Dec +27.1284; l of north celestial pole 122.9320
            val raP = 192.8595 * Astro.D2R; val decP = 27.1284 * Astro.D2R
            val lOmega = 122.9320
            val out = ArrayList<DoubleArray>()
            var seed = 1234567L
            fun rnd(): Double { seed = seed * 6364136223846793005L + 1442695040888963407L; return ((seed ushr 33) % 10000) / 10000.0 }
            var l = 0.0
            while (l < 360.0) {
                for (k in -2..2) {
                    val b = (rnd() - 0.5) * 14.0 + k * 3.0
                    val lr = (l + (rnd() - 0.5) * 2.0) * Astro.D2R
                    val br = b * Astro.D2R
                    // galactic unit vector -> equatorial (standard rotation via pole & origin)
                    val sinB = sin(br)
                    val dec = Math.asin(sinB * sin(decP) + cos(br) * cos(decP) * cos(lr + lOmega * Astro.D2R)) // careful sign below
                    // Use rotation matrix built from pole vectors instead (robust):
                    val gp = doubleArrayOf(cos(decP) * cos(raP), cos(decP) * sin(raP), sin(decP)) // gal N pole in eq
                    // galactic centre direction: RA 266.405, Dec -28.936175
                    val gcRa = 266.405 * Astro.D2R; val gcDec = -28.936175 * Astro.D2R
                    val gc = doubleArrayOf(cos(gcDec) * cos(gcRa), cos(gcDec) * sin(gcRa), sin(gcDec))
                    // third axis = cross(pole, centre) gives l=90 direction
                    val t = doubleArrayOf(
                        gp[1]*gc[2]-gp[2]*gc[1], gp[2]*gc[0]-gp[0]*gc[2], gp[0]*gc[1]-gp[1]*gc[0])
                    val tn = Astro.normalize(t)
                    val v = DoubleArray(3) { i ->
                        gc[i] * cos(br) * cos(lr) + tn[i] * cos(br) * sin(lr) + gp[i] * sin(br)
                    }
                    out.add(Astro.normalize(v))
                    @Suppress("UNUSED_EXPRESSION") dec
                }
                l += 2.5
            }
            return out
        }
    }
}
