package dev.herdwatch.data

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Checks GitHub Releases for a newer build.
 *
 * Two paths, because the cheap one is the one that keeps working: the REST API is limited to 60
 * requests an hour per IP for anonymous callers, and once that runs out the app used to be unable
 * to tell anyone that a new build existed. `github.com/<repo>/releases/latest` is an ordinary web
 * redirect with no such quota, so when the API refuses, the tag from that redirect still gives the
 * version and the asset URL follows from our own naming (`Herdly-<version>.apk`).
 *
 * Deliberately dependency-free: the project has no JSON library and pulling one in for four
 * fields would be a poor trade. The parser below is a strict, escape-aware reader for a single
 * key, not a general JSON parser — it is unit tested against real payload shapes (escaped
 * newlines in release notes, extra keys, absent assets).
 *
 * The check is manual and opt-in. Herdly makes exactly one outbound request when the user asks,
 * never at launch, and never sends anything about the device or the hosts.
 */
class UpdateChecker(
    private val currentVersion: String,
    private val fetch: suspend () -> String = ::fetchLatestRelease,
    private val fetchTag: suspend () -> LatestTag? = ::fetchLatestTag,
    private val apkExists: suspend (String) -> Boolean = ::apkExistsAt,
) {

    sealed interface Result {
        /** The published release is newer than this build. */
        data class Newer(val release: Release) : Result

        /** This build is current (or ahead, e.g. a local build). */
        data class Current(val version: String) : Result

        /** The check itself failed; [reason] is already user-facing. */
        data class Failed(val reason: String) : Result
    }

    data class Release(
        val version: String,
        val notes: String,
        val pageUrl: String,
        val apkUrl: String?,
        val publishedAt: String,
    )

    /** A tag read from the release redirect; no metadata, but no quota either. */
    data class LatestTag(val tag: String, val pageUrl: String)

    suspend fun check(): Result {
        // Preferred: the API document, because it carries the release notes.
        var apiFailure: Exception? = null
        try {
            val release = ReleaseParser.parse(fetch()) ?: return Result.Failed("no release")
            return verdict(release)
        } catch (e: Exception) {
            apiFailure = e
        }

        // Fallback: the web redirect. Rate limiting is the reason this exists, and it also covers
        // networks that block api.github.com but allow github.com.
        val tag = try {
            fetchTag()
        } catch (e: Exception) {
            null
        }
        if (tag != null) {
            val version = tag.tag.removePrefix("v")
            if (version.isNotBlank()) {
                val apk = assetUrl(tag.tag, version).takeIf { url -> runCatching { apkExists(url) }.getOrDefault(false) }
                return verdict(Release(version, notes = "", pageUrl = tag.pageUrl, apkUrl = apk, publishedAt = ""))
            }
        }
        return Result.Failed(apiFailure?.message ?: "network")
    }

    private fun verdict(release: Release): Result =
        if (ReleaseParser.isNewer(release.version, currentVersion)) Result.Newer(release)
        else Result.Current(currentVersion)

    private fun assetUrl(tag: String, version: String): String = "$RELEASES_PAGE/$tag/Herdly-$version.apk"

    companion object {
        const val RELEASES_API = "https://api.github.com/repos/1660745802/herdly/releases/latest"
        private const val REPO = "1660745802/herdly"
        const val RELEASES_LATEST = "https://github.com/$REPO/releases/latest"
        private const val RELEASES_PAGE = "https://github.com/$REPO/releases/download"
        private const val TIMEOUT_MS = 12_000
        private const val MAX_RELEASE_BYTES = 1024 * 1024

        /**
         * Fetches the latest release document. Uses the platform HTTP stack so proxied or
         * corporate networks behave the same as the SSH transport does.
         */
        /**
         * Reads the tag from `releases/latest` by not following the redirect.
         *
         * A 302 with `/releases/tag/<tag>` in `Location` is the answer; 200 means GitHub served the
         * page instead of redirecting (no releases at all), which is not an error worth showing
         * beyond "no release".
         */
        suspend fun fetchLatestTag(): LatestTag? = withContext(Dispatchers.IO) {
            val connection = (URL(RELEASES_LATEST).openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                requestMethod = "GET"
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Herdly")
            }
            try {
                when (val code = connection.responseCode) {
                    HttpURLConnection.HTTP_MOVED_PERM, HttpURLConnection.HTTP_MOVED_TEMP, 307, 308 -> {
                        val location = connection.getHeaderField("Location").orEmpty()
                        val tag = location.substringAfter("/releases/tag/", "").trim('/').substringBefore('?')
                        if (tag.isBlank()) null
                        else LatestTag(tag = tag, pageUrl = "https://github.com/$REPO/releases/tag/$tag")
                    }
                    HttpURLConnection.HTTP_NOT_FOUND -> throw IOException("no release")
                    in 200..299 -> null
                    else -> throw IOException("http $code")
                }
            } finally {
                connection.disconnect()
            }
        }

        /**
         * Whether the conventional asset name exists for [url].
         *
         * A HEAD request follows GitHub's redirect to the object store; 200 and 302 both mean the
         * file is there. Anything else (403 from a CDN, a 404 for a differently named asset) is
         * reported as "not found" rather than as a failed check: the version is still valid news.
         */
        suspend fun apkExistsAt(url: String): Boolean = withContext(Dispatchers.IO) {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                requestMethod = "HEAD"
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Herdly")
            }
            try {
                val code = connection.responseCode
                code in 200..399
            } finally {
                connection.disconnect()
            }
        }

        suspend fun fetchLatestRelease(): String = withContext(Dispatchers.IO) {
            val connection = (URL(RELEASES_API).openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "Herdly")
            }
            try {
                val code = connection.responseCode
                if (code == HttpURLConnection.HTTP_NOT_FOUND) throw IOException("no release")
                if (code == 403) throw IOException("rate limited")
                if (code !in 200..299) throw IOException("http $code")
                val declared = connection.contentLengthLong
                if (declared > MAX_RELEASE_BYTES) throw IOException("release metadata too large")
                connection.inputStream.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8 * 1024)
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_RELEASE_BYTES) throw IOException("release metadata too large")
                        output.write(buffer, 0, read)
                    }
                    output.toString(Charsets.UTF_8.name())
                }
            } finally {
                connection.disconnect()
            }
        }
    }
}

/**
 * Just enough JSON to read the four fields of a release document.
 *
 * A full parser would be more code than the feature it serves, and a regex over the whole body
 * breaks as soon as release notes contain quotes — which they do. This scans for a key at object
 * level and then decodes one JSON string properly, escapes included.
 */
internal object ReleaseParser {

    fun parse(json: String): UpdateChecker.Release? {
        val version = stringValue(json, "tag_name")?.removePrefix("v").orEmpty().ifBlank { return null }
        val pageUrl = stringValue(json, "html_url").orEmpty()
        val notes = stringValue(json, "body").orEmpty()
        val published = stringValue(json, "published_at").orEmpty()
        val apk = firstApkAssetUrl(json)
        return UpdateChecker.Release(
            version = version,
            notes = notes,
            pageUrl = pageUrl,
            apkUrl = apk,
            publishedAt = published,
        )
    }

    /** Reads the first JSON string value for [key], or null when the key is absent. */
    fun stringValue(json: String, key: String): String? {
        var index = 0
        val needle = "\"$key\""
        while (true) {
            val at = json.indexOf(needle, index)
            if (at < 0) return null
            index = at + needle.length
            var cursor = index
            while (cursor < json.length && json[cursor].isWhitespace()) cursor++
            if (cursor >= json.length || json[cursor] != ':') continue
            cursor++
            while (cursor < json.length && json[cursor].isWhitespace()) cursor++
            if (cursor >= json.length || json[cursor] != '"') continue
            return readString(json, cursor)
        }
    }

    /** Decodes a JSON string starting at the opening quote [start]. */
    private fun readString(json: String, start: Int): String? {
        val out = StringBuilder()
        var i = start + 1
        while (i < json.length) {
            when (val c = json[i]) {
                '"' -> return out.toString()
                '\\' -> {
                    i++
                    if (i >= json.length) return null
                    when (val e = json[i]) {
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'u' -> {
                            if (i + 4 >= json.length) return null
                            val hex = json.substring(i + 1, i + 5)
                            out.append(hex.toIntOrNull(16)?.toChar() ?: return null)
                            i += 4
                        }
                        '"', '\\', '/' -> out.append(e)
                        else -> out.append(e)
                    }
                }
                else -> out.append(c)
            }
            i++
        }
        return null
    }

    /**
     * First `.apk` download URL among the release assets.
     *
     * Scans raw string tokens rather than searching the document for each decoded value: GitHub
     * escapes `/` as `\/` in some responses, so the decoded URL is not a substring of the body and
     * the old lookup reported "no APK asset" for a perfectly good release. One pass, no substring
     * copies of the whole document per asset.
     */
    private fun firstApkAssetUrl(json: String): String? {
        val key = "\"browser_download_url\""
        var i = json.indexOf(key)
        while (i >= 0) {
            var cursor = i + key.length
            while (cursor < json.length && json[cursor].isWhitespace()) cursor++
            if (cursor < json.length && json[cursor] == ':') {
                cursor++
                while (cursor < json.length && json[cursor].isWhitespace()) cursor++
                if (cursor < json.length && json[cursor] == '"') {
                    val url = readString(json, cursor)
                    if (url != null && url.endsWith(".apk", ignoreCase = true)) return url
                    // Continue after this value, not after the key: the next asset's key follows.
                    val end = stringEnd(json, cursor)
                    i = json.indexOf(key, if (end < 0) cursor + 1 else end + 1)
                    continue
                }
            }
            i = json.indexOf(key, i + key.length)
        }
        return null
    }

    /** Index of the closing quote of the JSON string that starts at [start], or -1. */
    private fun stringEnd(json: String, start: Int): Int {
        var i = start + 1
        while (i < json.length) {
            when (json[i]) {
                '\\' -> i++
                '"' -> return i
            }
            i++
        }
        return -1
    }

    /**
     * Compares dotted versions numerically. A pre-release tag (`1.2.0-rc1`) sorts below its
     * release, and a build without a version sorts lowest so a fresh install never nags.
     */
    fun isNewer(remote: String, local: String): Boolean {
        val r = parseVersion(remote) ?: return false
        val l = parseVersion(local) ?: return remote.isNotBlank()
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }
            val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        // Equal numbers: a plain release beats any pre-release, and pre-releases are ordered
        // among themselves (`rc2` after `rc1`, `rc10` after `rc9`). Without the second rule a
        // tester on rc1 was never offered rc2 and had to install by hand.
        val remotePre = preRelease(remote)
        val localPre = preRelease(local)
        return when {
            remotePre == null && localPre != null -> true
            remotePre != null && localPre == null -> false
            remotePre == null && localPre == null -> false
            else -> comparePreRelease(remotePre!!, localPre!!) > 0
        }
    }

    private fun preRelease(value: String): String? {
        val body = value.removePrefix("v").substringBefore('+')
        val at = body.indexOf('-')
        return if (at < 0) null else body.substring(at + 1).takeIf { it.isNotEmpty() }
    }

    /**
     * SemVer pre-release ordering: dot-separated identifiers, numeric ones compare numerically and
     * sort below alphanumeric ones, and a longer identifier list wins when the prefix is equal.
     */
    private fun comparePreRelease(a: String, b: String): Int {
        val left = a.split('.')
        val right = b.split('.')
        for (i in 0 until minOf(left.size, right.size)) {
            val x = left[i]
            val y = right[i]
            // `rc10` is one identifier: letters then digits. Splitting only on dots would compare
            // "rc10" with "rc9" as text and put rc9 first.
            val xn = identifierNumber(x)
            val yn = identifierNumber(y)
            val sameStem = x.takeWhile(Char::isLetter) == y.takeWhile(Char::isLetter)
            val cmp = when {
                xn != null && yn != null && sameStem -> xn.compareTo(yn)
                xn != null && yn == null -> -1
                xn == null && yn != null -> 1
                else -> x.compareTo(y)
            }
            if (cmp != 0) return cmp
        }
        return left.size.compareTo(right.size)
    }

    /** The numeric tail of an identifier such as `rc10`, or null when it is not purely numeric. */
    private fun identifierNumber(value: String): Long? {
        val digits = value.takeLastWhile(Char::isDigit)
        if (digits.isEmpty()) return null
        val prefix = value.dropLast(digits.length)
        // Only a bare number or a single alphabetic stem counts; anything else compares as text.
        if (prefix.isNotEmpty() && !prefix.all(Char::isLetter)) return null
        return digits.toLongOrNull()
    }

    private fun parseVersion(value: String): List<Int>? {
        val core = value.removePrefix("v").substringBefore('-').substringBefore('+')
        if (core.isBlank()) return null
        val parts = core.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: return null }
        return if (parts.isEmpty()) null else parts
    }
}
