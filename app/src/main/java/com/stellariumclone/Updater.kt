package com.stellariumclone

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** GitHub Releases based self-update: find the latest release, compare its
 *  version (tag, e.g. "v1.2.0") with the running app, download its APK asset. */
object Updater {

    data class ReleaseInfo(
        val tag: String,
        val version: String,
        val apkUrl: String?,
        val assetName: String?,
        val sizeBytes: Long,
        val pageUrl: String,
        val notes: String
    )

    /** "v1.2.3-beta" -> [1, 2, 3]; non-numeric segment tails are ignored. */
    fun parseVersion(raw: String?): List<Int> {
        if (raw.isNullOrBlank()) return emptyList()
        var s = raw.trim()
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1)
        return s.split('.').map { seg ->
            seg.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
    }

    fun isNewer(remote: String, current: String): Boolean {
        val a = parseVersion(remote); val b = parseVersion(current)
        val n = maxOf(a.size, b.size)
        for (i in 0 until n) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun parseLatestRelease(json: String): ReleaseInfo? {
        val obj = JSONObject(json)
        val tag = obj.optString("tag_name", "")
        if (tag.isBlank()) return null
        var apkUrl: String? = null
        var assetName: String? = null
        var size = 0L
        val assets = obj.optJSONArray("assets")
        if (assets != null) {
            val apks = ArrayList<JSONObject>()
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                if (a.optString("name").lowercase().endsWith(".apk")) apks.add(a)
            }
            val chosen = apks.firstOrNull { it.optString("name").contains("stellarium", ignoreCase = true) }
                ?: apks.firstOrNull()
            if (chosen != null) {
                apkUrl = chosen.optString("browser_download_url").ifBlank { null }
                assetName = chosen.optString("name")
                size = chosen.optLong("size", 0L)
            }
        }
        return ReleaseInfo(
            tag = tag,
            version = tag.trim().removePrefix("v").removePrefix("V"),
            apkUrl = apkUrl,
            assetName = assetName,
            sizeBytes = size,
            pageUrl = obj.optString("html_url", ""),
            notes = obj.optString("body", "")
        )
    }

    /** Blocking IO — call from a background thread. Returns null when the
     *  repo has no releases yet (HTTP 404). Throws IOException on errors. */
    fun fetchLatest(owner: String, repo: String): ReleaseInfo? {
        val conn = (URL("https://api.github.com/repos/$owner/$repo/releases/latest")
            .openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "StellariumClone-Android")
        }
        try {
            val code = conn.responseCode
            if (code == 404) return null
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.readText() ?: ""
            if (code !in 200..299) throw IOException("HTTP $code")
            return parseLatestRelease(text)
        } finally {
            conn.disconnect()
        }
    }

    /** Blocking IO download with progress (0..100, or -1 when size unknown).
     *  Returns false if [isCancelled] became true (partial file is deleted). */
    fun download(url: String, dest: File, isCancelled: () -> Boolean,
                 onProgress: (Int) -> Unit): Boolean {
        dest.parentFile?.mkdirs()
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "StellariumClone-Android")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            val total = conn.contentLength.toLong()
            var written = 0L
            conn.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(8192)
                    while (true) {
                        if (isCancelled()) {
                            out.flush()
                            return false
                        }
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        written += n
                        onProgress(if (total > 0) (written * 100 / total).toInt() else -1)
                    }
                }
            }
            onProgress(100)
            return true
        } catch (e: Exception) {
            if (isCancelled()) return false
            throw e
        } finally {
            conn.disconnect()
            // caller deletes the partial file when download() returns false
        }
    }
}
