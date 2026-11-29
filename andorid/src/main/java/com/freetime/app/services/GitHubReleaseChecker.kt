package com.freetime.app.services

import android.content.Context
import android.content.SharedPreferences
import com.freetime.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Checks the public GitHub Releases feed for a newer Android build.
 *
 * The master-server used to be the only source of update information, which
 * meant an admin had to launch an APK update for every client. This checker
 * talks to the GitHub Releases API instead, so publishing a new GitHub release
 * is enough to notify every installed client.
 *
 * The latest release is cached on-device for [CACHE_TTL_MS] so the app can
 * check often without hitting GitHub's unauthenticated rate limit, and so the
 * "outdated" badge still appears when the device is briefly offline.
 */
object GitHubReleaseChecker {
    private const val TAG = "FREETIME_GITHUB_UPDATE"
    private const val OWNER = "coderguy787"
    private const val REPO = "FreeTime"
    private const val API_URL = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"

    private const val PREFS_NAME = "github_release_cache"
    private const val KEY_RAW_RELEASE = "latest_release_json"
    private const val KEY_CHECKED_AT = "checked_at"

    /** How long a successful GitHub check is reused before asking again. */
    const val CACHE_TTL_MS = 6 * 60 * 60 * 1000L

    data class Release(
        /** Normalised version without the leading "v", e.g. "1.3". */
        val version: String,
        /** Original tag, e.g. "v1.3". */
        val tag: String,
        /** Direct download URL of the APK asset, or null when none is attached. */
        val apkUrl: String?,
        /** Human-readable release page. */
        val releasePageUrl: String,
        /** Release notes in markdown. */
        val releaseNotes: String,
        val publishedAt: String
    )

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Returns the newest published release, or null when it cannot be read.
     *
     * A cached copy is returned when it is still fresh. When the network check
     * fails the stale cache is returned instead, so the badge does not flicker
     * off while the device is offline.
     */
    suspend fun latest(context: Context, force: Boolean = false): Release? =
        withContext(Dispatchers.IO) {
            val prefs = context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

            val cached = readCached(prefs)
            val age = System.currentTimeMillis() - prefs.getLong(KEY_CHECKED_AT, 0L)
            if (!force && cached != null && age in 0 until CACHE_TTL_MS) {
                return@withContext cached
            }

            val raw = fetchLatestRaw()
            if (raw != null) {
                prefs.edit()
                    .putString(KEY_RAW_RELEASE, raw)
                    .putLong(KEY_CHECKED_AT, System.currentTimeMillis())
                    .apply()
                parseRelease(JSONObject(raw))
            } else {
                cached
            }
        }

    /** True when [latestVersion] (e.g. "1.3") is newer than the running app. */
    fun isOutdated(latestVersion: String): Boolean =
        compareVersions(latestVersion, BuildConfig.VERSION_NAME) > 0

    /** Compares dotted version strings, returning -1, 0 or 1. */
    fun compareVersions(a: String, b: String): Int {
        val partsA = numericParts(a)
        val partsB = numericParts(b)
        val size = maxOf(partsA.size, partsB.size)
        for (i in 0 until size) {
            val x = partsA.getOrElse(i) { 0 }
            val y = partsB.getOrElse(i) { 0 }
            if (x != y) return if (x > y) 1 else -1
        }
        return 0
    }

    private fun numericParts(version: String): List<Int> {
        val core = version.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
        return core.split('.')
            .mapNotNull { it.trim().toIntOrNull() }
    }

    private fun fetchLatestRaw(): String? {
        return try {
            val request = Request.Builder()
                .url(API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "FreeTime-Android/${BuildConfig.VERSION_NAME}")
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    android.util.Log.w(TAG, "GitHub release check failed: HTTP ${response.code}")
                    return null
                }
                response.body?.string()
            }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "GitHub release check error: ${e.message}")
            null
        }
    }

    private fun parseRelease(json: JSONObject): Release? {
        val tag = json.optString("tag_name").ifBlank { return null }
        val version = tag.trim().removePrefix("v").removePrefix("V")
        if (version.isBlank()) return null

        val expectedApkName = "FreeTimeApp-v$version.apk"
        var exactApk: String? = null
        var versionApk: String? = null
        var firstApk: String? = null
        val assets = json.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name")
                if (!name.endsWith(".apk", ignoreCase = true)) continue
                val url = asset.optString("browser_download_url")
                if (url.isBlank()) continue
                if (firstApk == null) firstApk = url
                if (name.equals(expectedApkName, ignoreCase = true)) {
                    exactApk = url
                    break
                }
                if (versionApk == null && name.contains(version, ignoreCase = true)) {
                    versionApk = url
                }
            }
        }

        val releasePage = json.optString("html_url").ifBlank {
            "https://github.com/$OWNER/$REPO/releases/tag/$tag"
        }

        return Release(
            version = version,
            tag = tag,
            apkUrl = exactApk ?: versionApk ?: firstApk,
            releasePageUrl = releasePage,
            releaseNotes = json.optString("body"),
            publishedAt = json.optString("published_at")
        )
    }

    private fun readCached(prefs: SharedPreferences): Release? {
        val raw = prefs.getString(KEY_RAW_RELEASE, null) ?: return null
        return try {
            parseRelease(JSONObject(raw))
        } catch (e: Exception) {
            null
        }
    }
}
