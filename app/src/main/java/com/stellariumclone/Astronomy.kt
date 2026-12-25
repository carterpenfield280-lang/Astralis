package com.stellariumclone

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Astronomy math: time, sidereal rotation, Sun/Moon and planets.
 *  Planet elements: JPL approximate Keplerian elements (Table 1, 1800-2050).
 *  Moon: Schlyter's simplified lunar theory with major perturbation terms. */
object Astro {
    const val D2R = PI / 180.0
    const val R2D = 180.0 / PI

    fun norm360(a: Double): Double {
        var x = a % 360.0
        if (x < 0) x += 360.0
        return x
    }

    fun julianDate(ms: Long): Double = ms / 86400000.0 + 2440587.5

    fun gmstDeg(jd: Double): Double {
        val t = (jd - 2451545.0) / 36525.0
        return norm360(280.46061837 + 360.98564736629 * (jd - 2451545.0) + 0.000387933 * t * t - t.pow(3) / 38710000.0)
    }

    fun lstDeg(jd: Double, lonDeg: Double): Double = norm360(gmstDeg(jd) + lonDeg)

    /** Equatorial unit vector (x: RA=0, y: RA=90, z: north pole) from RA/Dec degrees. */
    fun eqVector(raDeg: Double, decDeg: Double): DoubleArray {
        val ra = raDeg * D2R; val dec = decDeg * D2R
        val c = cos(dec)
        return doubleArrayOf(c * cos(ra), c * sin(ra), sin(dec))
    }

    fun raDecFromEq(v: DoubleArray): DoubleArray {
        val dec = asin(v[2].coerceIn(-1.0, 1.0)) * R2D
        val ra = norm360(atan2(v[1], v[0]) * R2D)
        return doubleArrayOf(ra, dec)
    }

    /** Rotation coefficients equatorial -> horizon (E,N,U). */
    class Rot(lstDeg: Double, latDeg: Double) {
        val cosL = cos(lstDeg * D2R); val sinL = sin(lstDeg * D2R)
        val sinP = sin(latDeg * D2R); val cosP = cos(latDeg * D2R)
        /** vEq -> vHorizon (E,N,U) */
        fun toHorizon(v: DoubleArray, out: DoubleArray) {
            val c1 = v[0] * cosL + v[1] * sinL
            val c2 = -v[0] * sinL + v[1] * cosL
            out[0] = c2
            out[1] = -c1 * sinP + v[2] * cosP
            out[2] = c1 * cosP + v[2] * sinP
        }
        /** vHorizon -> vEq */
        fun toEquatorial(v: DoubleArray, out: DoubleArray) {
            val c1 = -v[1] * sinP + v[2] * cosP
            val c2 = v[0]
            val c3 = v[1] * cosP + v[2] * sinP
            out[0] = c1 * cosL - c2 * sinL
            out[1] = c1 * sinL + c2 * cosL
            out[2] = c3
        }
    }

    fun altAzDeg(raDeg: Double, decDeg: Double, jd: Double, lat: Double, lon: Double): DoubleArray {
        val rot = Rot(lstDeg(jd, lon), lat)
        val h = DoubleArray(3)
        rot.toHorizon(eqVector(raDeg, decDeg), h)
        val alt = asin(h[2].coerceIn(-1.0, 1.0)) * R2D
        val az = norm360(atan2(h[0], h[1]) * R2D)
        return doubleArrayOf(alt, az)
    }

    /** Horizon unit vector (E,N,U) from alt/az degrees (az from north, clockwise). */
    fun horizonVector(altDeg: Double, azDeg: Double): DoubleArray {
        val a = altDeg * D2R; val z = azDeg * D2R
        return doubleArrayOf(cos(a) * sin(z), cos(a) * cos(z), sin(a))
    }

    fun altAzFromHorizon(v: DoubleArray): DoubleArray {
        val alt = asin(v[2].coerceIn(-1.0, 1.0)) * R2D
        val az = norm360(atan2(v[0], v[1]) * R2D)
        return doubleArrayOf(alt, az)
    }

    // ---- Keplerian elements (JPL Table 1): a,e,I,L,longPeri,longNode + rates/cy ----
    private data class Elem(val name: String, val a: Double, val e: Double, val i: Double,
                            val l: Double, val peri: Double, val node: Double,
                            val da: Double, val de: Double, val di: Double,
                            val dl: Double, val dperi: Double, val dnode: Double,
                            val hMag: Double, val color: Int)

    private val PLANets = listOf(
        Elem("Mercury", 0.38709927, 0.20563593, 7.00497902, 252.25032350, 77.45779628, 48.33076593,
             0.00000037, 0.00001906, -0.00594749, 149472.67411175, 0.16047689, -0.12534081, -0.42, 0xFFC8B8A0.toInt()),
        Elem("Venus", 0.72333566, 0.00677672, 3.39467605, 181.97909950, 131.60246718, 76.67984255,
             0.00000390, -0.00004107, -0.00078890, 58517.81538729, 0.00268329, -0.27769418, -4.40, 0xFFFFE3B0.toInt()),
        Elem("Mars", 1.52371034, 0.09339410, 1.84969142, -4.55343205, -23.94362959, 49.55953891,
             0.00001847, 0.00007882, -0.00813131, 19140.30268499, 0.44441088, -0.29257343, -1.52, 0xFFFF9A5C.toInt()),
        Elem("Jupiter", 5.20288700, 0.04838624, 1.30439695, 34.39644051, 14.72847983, 100.47390909,
             -0.00011607, -0.00013253, -0.00183714, 3034.74612775, 0.21252668, 0.20469106, -9.40, 0xFFF2D5A0.toInt()),
        Elem("Saturn", 9.53667594, 0.05386179, 2.48599187, 49.95424423, 92.59887831, 113.66242448,
             -0.00125060, -0.00050991, 0.00193609, 1222.49362201, -0.41897216, -0.28867794, -8.88, 0xFFF5E7C0.toInt()),
        Elem("Uranus", 19.18916464, 0.04725744, 0.77263783, 313.23810451, 170.95427630, 74.01692503,
             -0.00196176, -0.00004397, -0.00242939, 428.48202785, 0.40805281, 0.04240589, -7.19, 0xFFA8E6E0.toInt()),
        Elem("Neptune", 30.06992276, 0.00859048, 1.77004347, -55.12002969, 44.96476227, 131.78422574,
             0.00026291, 0.00005105, 0.00035372, 218.45945325, -0.32241464, -0.00508664, -6.87, 0xFF7FA8FF.toInt())
    )
    private val EARTH = Elem("Earth", 1.00000261, 0.01671123, -0.00001531, 100.46457166, 102.93768193, 0.0,
             0.00000562, -0.00004392, -0.01294668, 35999.37244981, 0.32327364, 0.0, 0.0, 0)

    private fun heliocentricEcliptic(el: Elem, jd: Double): DoubleArray {
        val t = (jd - 2451545.0) / 36525.0
        val a = el.a + el.da * t
        val e = el.e + el.de * t
        val incl = (el.i + el.di * t) * D2R
        val l = norm360(el.l + el.dl * t) * D2R
        val peri = (el.peri + el.dperi * t) * D2R
        val node = (el.node + el.dnode * t) * D2R
        var m = l - peri
        m = atan2(sin(m), cos(m))
        // solve Kepler
        var eAnom = m + e * sin(m) * (1 + e * cos(m))
        repeat(8) {
            eAnom = eAnom - (eAnom - e * sin(eAnom) - m) / (1 - e * cos(eAnom))
        }
        val xv = a * (cos(eAnom) - e)
        val yv = a * (sqrt(1 - e * e) * sin(eAnom))
        val v = atan2(yv, xv)
        val r = sqrt(xv * xv + yv * yv)
        val argPeri = peri - node // argument of perihelion; u = v + argPeri
        val cw = cos(v + argPeri); val sw = sin(v + argPeri)
        val cn = cos(node); val sn = sin(node)
        val ci = cos(incl); val si = sin(incl)
        val xh = r * (cn * cw - sn * sw * ci)
        val yh = r * (sn * cw + cn * sw * ci)
        val zh = r * (sw * si)
        return doubleArrayOf(xh, yh, zh)
    }

    private fun eclipticToEquatorialVec(x: Double, y: Double, z: Double, jd: Double): DoubleArray {
        val t = (jd - 2451545.0) / 36525.0
        val eps = (23.43929111 - 0.013004167 * t) * D2R // mean obliquity approx (deg)
        val c = cos(eps); val s = sin(eps)
        return doubleArrayOf(x, y * c - z * s, y * s + z * c)
    }

    data class BodyPos(val name: String, val raDeg: Double, val decDeg: Double, val mag: Double,
                       val kind: String, val color: Int = 0, val distAU: Double = 0.0,
                       val illum: Double = -1.0)

    fun sunPos(jd: Double): BodyPos {
        val e = heliocentricEcliptic(EARTH, jd)
        val g = eclipticToEquatorialVec(-e[0], -e[1], -e[2], jd)
        val rd = raDecFromEq(normalize(g))
        return BodyPos("Sun", rd[0], rd[1], -26.74, "Star", 0xFFFFF2B0.toInt(), sqrt(e[0]*e[0]+e[1]*e[1]+e[2]*e[2]))
    }

    fun normalize(v: DoubleArray): DoubleArray {
        val n = sqrt(v[0]*v[0] + v[1]*v[1] + v[2]*v[2])
        if (n == 0.0) return v
        return doubleArrayOf(v[0]/n, v[1]/n, v[2]/n)
    }

    fun planetPositions(jd: Double): List<BodyPos> {
        val earth = heliocentricEcliptic(EARTH, jd)
        val out = ArrayList<BodyPos>()
        for (p in PLANets) {
            val h = heliocentricEcliptic(p, jd)
            val gx = h[0] - earth[0]; val gy = h[1] - earth[1]; val gz = h[2] - earth[2]
            val eq = eclipticToEquatorialVec(gx, gy, gz, jd)
            val rd = raDecFromEq(normalize(eq))
            val r = sqrt(h[0]*h[0] + h[1]*h[1] + h[2]*h[2])
            val delta = sqrt(gx*gx + gy*gy + gz*gz)
            // phase angle (Sun-planet-Earth) and Astronomical Almanac magnitude terms
            val toSun = doubleArrayOf(-h[0], -h[1], -h[2])
            val toEarth = doubleArrayOf(earth[0]-h[0], earth[1]-h[1], earth[2]-h[2])
            val cosI = ((toSun[0]*toEarth[0] + toSun[1]*toEarth[1] + toSun[2]*toEarth[2]) / (r * delta)).coerceIn(-1.0, 1.0)
            val iDeg = acos(cosI) * R2D
            var mag = p.hMag + 5.0 * (kotlin.math.log10(r * delta))
            mag += when (p.name) {
                "Mercury" -> 0.0380*iDeg - 0.000273*iDeg*iDeg + 0.000002*iDeg*iDeg*iDeg
                "Venus" -> 0.0009*iDeg + 0.000239*iDeg*iDeg - 0.00000065*iDeg*iDeg*iDeg
                "Mars" -> 0.016*iDeg
                "Jupiter" -> 0.005*iDeg
                "Saturn" -> 0.044*iDeg
                else -> 0.0
            }
            out.add(BodyPos(p.name, rd[0], rd[1], mag, "Planet", p.color, delta))
        }
        return out
    }

    fun moonPos(jd: Double): BodyPos {
        val d = jd - 2451545.0
        val n = norm360(125.1228 - 0.0522039 * d)
        val incl = 5.1454
        val w = norm360(318.0634 + 0.1643573 * d)
        val a = 60.2666 // Earth radii
        val e = 0.054900
        var m = norm360(115.3654 + 13.0649929506 * d) * D2R
        repeat(6) { m = m - (m - e * sin(m) - (norm360(115.3654 + 13.0649929506 * d) * D2R)) / (1 - e * cos(m)) }
        val mDeg = norm360(115.3654 + 13.0649929506 * d)
        val xv = a * (cos(m) - e); val yv = a * (sqrt(1 - e*e) * sin(m))
        val v = atan2(yv, xv); val r = sqrt(xv*xv + yv*yv)
        val u = v + w * D2R
        val nR = n * D2R; val iR = incl * D2R; val uR = u
        var xh = r * (cos(nR) * cos(uR) - sin(nR) * sin(uR) * cos(iR))
        var yh = r * (sin(nR) * cos(uR) + cos(nR) * sin(uR) * cos(iR))
        var zh = r * (sin(uR) * sin(iR))
        // ecliptic lon/lat, then perturbations (Schlyter)
        var lon = norm360(atan2(yh, xh) * R2D)
        var lat = asin((zh / r).coerceIn(-1.0,1.0)) * R2D
        val ms = norm360(356.0470 + 0.9856003 * d)
        val ws = norm360(282.9404 + 4.70935E-5 * d)
        val ls = norm360(ms + ws)
        val lm = norm360(n + w + mDeg)
        val dd = norm360(lm - ls)
        val f = norm360(lm - n)
        fun s(x: Double) = sin(x * D2R)
        lon += -1.274 * s(mDeg - 2*dd) + 0.658 * s(2*dd) - 0.186 * s(ms)
        lon += -0.059 * s(2*mDeg - 2*dd) - 0.057 * s(mDeg - 2*dd + ms) + 0.053 * s(mDeg + 2*dd)
        lon += 0.046 * s(2*dd - ms) + 0.041 * s(mDeg - ms) - 0.035 * s(dd)
        lon += -0.031 * s(mDeg + ms) - 0.015 * s(2*f - 2*dd) + 0.011 * s(mDeg - 4*dd)
        lat += -0.173 * s(f - 2*dd) - 0.055 * s(mDeg - f - 2*dd) - 0.046 * s(mDeg + f - 2*dd)
        lat += 0.033 * s(f + 2*dd) + 0.017 * s(2*mDeg + f)
        lon *= D2R; lat *= D2R
        xh = r * cos(lat) * cos(lon); yh = r * cos(lat) * sin(lon); zh = r * sin(lat)
        val eq = eclipticToEquatorialVec(xh, yh, zh, jd)
        val rd = raDecFromEq(normalize(eq))
        // illumination from Sun-Moon elongation (geocentric approx)
        val sun = sunPos(jd)
        val sv = eqVector(sun.raDeg, sun.decDeg)
        val mv = normalize(eq)
        val cosElong = (sv[0]*mv[0] + sv[1]*mv[1] + sv[2]*mv[2]).coerceIn(-1.0, 1.0)
        val illum = (1.0 - cosElong) / 2.0
        val distKm = r * 6378.14
        val mag = -12.73 + 0.026 * abs(norm360(atan2(cosElong, sqrt(1-cosElong*cosElong)) * R2D - 180.0)) // rough
        val shownMag = if (illum > 0.02) mag.coerceIn(-12.9, -8.0) else -9.0
        return BodyPos("Moon", rd[0], rd[1], shownMag, "Moon", 0xFFE8E8E8.toInt(), distKm / 149597870.7, illum)
    }

    /** Format RA deg as hh:mm:ss, Dec deg as +/-dd:mm:ss */
    fun fmtRA(raDeg: Double): String {
        val h = raDeg / 15.0
        val hh = h.toInt(); val mmF = (h - hh) * 60; val mm = mmF.toInt(); val ss = (mmF - mm) * 60
        return "%02dh %02dm %04.1fs".format(hh, mm, ss)
    }
    fun fmtDec(decDeg: Double): String {
        val sign = if (decDeg < 0) "-" else "+"
        val a = abs(decDeg)
        val dd = a.toInt(); val mmF = (a - dd) * 60; val mm = mmF.toInt(); val ss = (mmF - mm) * 60
        return "%s%02d° %02d′ %04.1f″".format(sign, dd, mm, ss)
    }
    fun fmtAngle(deg: Double): String {
        val a = abs(deg)
        val dd = a.toInt(); val mm = ((a - dd) * 60).toInt()
        return "%d°%02d′".format(dd, mm)
    }
    fun compass(azDeg: Double): String {
        val dirs = arrayOf("N","NNE","NE","ENE","E","ESE","SE","SSE","S","SSW","SW","WSW","W","WNW","NW","NNW")
        val idx = ((azDeg % 360.0 + 11.25) / 22.5).toInt() % 16
        return dirs[idx]
    }
}
