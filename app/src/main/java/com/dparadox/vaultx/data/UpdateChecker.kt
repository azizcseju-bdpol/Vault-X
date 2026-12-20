package com.dparadox.vaultx.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray

/** One GitHub release of Vault X. [apkUrl] is the direct download link of its APK (null if the release has none). */
data class ReleaseInfo(
    val tag: String, val version: List<Int>, val title: String, val notes: String,
    val date: String, val pageUrl: String, val apkUrl: String?, val apkSize: Long
)

/** Looks at the GitHub releases of the Vault X repository and tells which ones are newer than the installed app. */
object UpdateChecker {
    const val REPO_URL = "https://github.com/azizcseju-bdpol/Vault-X" // fork: updates come from our own releases
    const val RELEASES_URL = "$REPO_URL/releases"
    private const val API = "https://api.github.com/repos/azizcseju-bdpol/Vault-X/releases?per_page=100"

    /** "V0.1.20" / "v0.1.20-beta" / "0.1.20" → [0, 1, 20]. */
    fun parseVersion(s: String): List<Int> = Regex("\\d+").findAll(s).mapNotNull { it.value.toIntOrNull() }.toList()

    /** > 0 when [a] is newer than [b]. Missing parts count as 0 (so 0.1 == 0.1.0). */
    fun compare(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    suspend fun fetch(http: OkHttpClient): Result<List<ReleaseInfo>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "VaultX-UpdateCheck").build()
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) error(if (r.code == 403) "GitHub rate limit reached, try again later" else "GitHub answered ${r.code}")
                val arr = JSONArray(r.body?.string().orEmpty())
                val out = ArrayList<ReleaseInfo>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    if (o.optBoolean("draft")) continue
                    val tag = o.optString("tag_name")
                    val v = parseVersion(tag)
                    if (v.isEmpty()) continue
                    var apk: String? = null
                    var size = 0L
                    val assets = o.optJSONArray("assets")
                    if (assets != null) {
                        val apks = (0 until assets.length()).map { assets.getJSONObject(it) }.filter { it.optString("name").endsWith(".apk", true) }
                        val pick = apks.firstOrNull { !it.optString("name").contains("debug", true) } ?: apks.firstOrNull()
                        if (pick != null) { apk = pick.optString("browser_download_url"); size = pick.optLong("size") }
                    }
                    out += ReleaseInfo(tag, v, o.optString("name").ifBlank { tag }, o.optString("body").trim(),
                        o.optString("published_at").take(10), o.optString("html_url").ifBlank { RELEASES_URL }, apk, size)
                }
                out
            }
        }
    }

    /** Every release newer than [current], newest first. */
    fun newer(all: List<ReleaseInfo>, current: String): List<ReleaseInfo> {
        val cur = parseVersion(current)
        return all.filter { compare(it.version, cur) > 0 }.sortedWith { a, b -> compare(b.version, a.version) }
    }
}
