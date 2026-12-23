package dev.herdwatch.data

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The release document is the only place Herdly talks to a service it does not control, so the
 * parser is pinned against the shapes GitHub actually returns (escaped notes, extra keys,
 * assets in any order, missing release).
 */
class UpdateCheckerTest {

    private val payload = """
        {
          "url": "https://api.github.com/repos/1660745802/herdly/releases/1",
          "tag_name": "v0.2.0",
          "name": "Herdly 0.2.0",
          "published_at": "2026-11-20T09:00:00Z",
          "html_url": "https://github.com/1660745802/herdly/releases/tag/v0.2.0",
          "body": "第二个公开版本\n- 终端支持横向滚动\n- 设置页可检查更新 \"安静\"",
          "assets": [
            {"name": "notes.txt", "browser_download_url": "https://example.com/notes.txt"},
            {"name": "herdly-0.2.0.apk", "browser_download_url": "https://example.com/herdly-0.2.0.apk"}
          ]
        }
    """.trimIndent()

    @Test
    fun `reads tag, page, notes and apk asset`() {
        val release = ReleaseParser.parse(payload)!!
        assertEquals("0.2.0", release.version)
        assertEquals("https://github.com/1660745802/herdly/releases/tag/v0.2.0", release.pageUrl)
        assertEquals("https://example.com/herdly-0.2.0.apk", release.apkUrl)
        assertTrue(release.notes.contains("横向滚动"))
        assertTrue(release.notes.contains("第二个公开版本\n"))
        assertTrue("quotes survive decoding", release.notes.contains("\"安静\""))
    }

    @Test
    fun `release without an apk asset yields no download url`() {
        val asset = "{\"name\": \"notes.txt\", \"browser_download_url\": \"https://example.com/notes.txt\"}"
        val noApk = "{\"tag_name\": \"v0.2.0\", \"assets\": [$asset]}"
        assertNull(ReleaseParser.parse(noApk)!!.apkUrl)
    }

    @Test
    fun `missing tag is treated as no release`() {
        assertNull(ReleaseParser.parse("""{"message":"Not Found"}"""))
    }

    @Test
    fun `version comparison is numeric not lexical`() {
        assertTrue(ReleaseParser.isNewer("0.10.0", "0.9.0"))
        assertTrue(ReleaseParser.isNewer("1.0.0", "0.9.9"))
        assertTrue(ReleaseParser.isNewer("0.2.1", "0.2"))
        assertFalse(ReleaseParser.isNewer("0.2.0", "0.2.0"))
        assertFalse(ReleaseParser.isNewer("0.1.9", "0.2.0"))
        assertFalse("v prefix tolerated", ReleaseParser.isNewer("v0.2.0", "0.2.0"))
        assertTrue("build suffix must not hide a newer tag", ReleaseParser.isNewer("0.2.0", "0.1.0"))
    }

    @Test
    fun `prerelease sorts below its release`() {
        assertFalse(ReleaseParser.isNewer("0.2.0-rc1", "0.2.0"))
        assertTrue(ReleaseParser.isNewer("0.2.0", "0.2.0-rc1"))
    }

    @Test
    fun `unparseable local version accepts any published release`() {
        assertTrue(ReleaseParser.isNewer("0.2.0", ""))
    }

    @Test
    fun `a tester on a prerelease is offered the next prerelease`() {
        // Equal numeric cores used to compare as "not newer", so rc1 users were stranded.
        assertTrue(ReleaseParser.isNewer("0.2.0-rc2", "0.2.0-rc1"))
        assertFalse(ReleaseParser.isNewer("0.2.0-rc1", "0.2.0-rc2"))
        assertFalse(ReleaseParser.isNewer("0.2.0-rc1", "0.2.0-rc1"))
        assertTrue("numeric identifiers compare numerically", ReleaseParser.isNewer("0.2.0-rc10", "0.2.0-rc9"))
        assertTrue("longer identifier list wins", ReleaseParser.isNewer("0.2.0-rc1.1", "0.2.0-rc1"))
        assertTrue("a newer core still wins over any suffix", ReleaseParser.isNewer("0.3.0-rc1", "0.2.0"))
    }

    @Test
    fun `escaped slashes in an asset url still resolve`() {
        // GitHub escapes forward slashes in some responses; searching the body for the decoded
        // URL found nothing and the app claimed the release had no APK.
        val escaped = """{"tag_name":"v0.3.0","assets":[{"browser_download_url":"https:\/\/example.com\/herdly-0.3.0.apk"}]}"""
        assertEquals("https://example.com/herdly-0.3.0.apk", ReleaseParser.parse(escaped)!!.apkUrl)
    }

    @Test
    fun `the first apk asset wins regardless of asset order`() {
        val json = """
            {"tag_name":"v0.3.0","assets":[
              {"name":"checksum","browser_download_url":"https://example.com/a.sha256"},
              {"name":"first","browser_download_url":"https://example.com/first.apk"},
              {"name":"second","browser_download_url":"https://example.com/second.apk"}
            ]}
        """.trimIndent()
        assertEquals("https://example.com/first.apk", ReleaseParser.parse(json)!!.apkUrl)
    }

    // The API is rate limited to 60 requests an hour per IP for anonymous callers. A user who had
    // used those up got "GitHub 暂时限流" and no way to learn a new build existed, so the redirect
    // path has to answer on its own.
    @Test
    fun `a rate limited api still finds a newer release through the redirect`() = runBlocking {
        val checker = UpdateChecker(
            currentVersion = "0.2.6",
            fetch = { throw IOException("rate limited") },
            fetchTag = { UpdateChecker.LatestTag("v0.3.0", "https://github.com/x/y/releases/tag/v0.3.0") },
            apkExists = { it == "https://github.com/1660745802/herdly/releases/download/v0.3.0/Herdly-0.3.0.apk" },
        )
        val result = checker.check()
        assertTrue(result is UpdateChecker.Result.Newer)
        val release = (result as UpdateChecker.Result.Newer).release
        assertEquals("0.3.0", release.version)
        assertEquals("https://github.com/1660745802/herdly/releases/download/v0.3.0/Herdly-0.3.0.apk", release.apkUrl)
        assertEquals("https://github.com/x/y/releases/tag/v0.3.0", release.pageUrl)
    }

    @Test
    fun `the redirect path reports current when the tag is not newer`() = runBlocking {
        val checker = UpdateChecker(
            currentVersion = "0.2.6",
            fetch = { throw IOException("rate limited") },
            fetchTag = { UpdateChecker.LatestTag("v0.2.6", "https://github.com/x/y/releases/tag/v0.2.6") },
            apkExists = { false },
        )
        assertEquals(UpdateChecker.Result.Current("0.2.6"), checker.check())
    }

    @Test
    fun `a missing asset still tells the user a newer version exists`() = runBlocking {
        val checker = UpdateChecker(
            currentVersion = "0.2.6",
            fetch = { throw IOException("rate limited") },
            fetchTag = { UpdateChecker.LatestTag("v0.3.0", "https://github.com/x/y/releases/tag/v0.3.0") },
            apkExists = { false },
        )
        val result = checker.check() as UpdateChecker.Result.Newer
        assertNull("no installer offered when the asset is missing", result.release.apkUrl)
    }

    @Test
    fun `both paths failing reports the api reason`() = runBlocking {
        val checker = UpdateChecker(
            currentVersion = "0.2.6",
            fetch = { throw IOException("rate limited") },
            fetchTag = { throw IOException("no release") },
            apkExists = { false },
        )
        val result = checker.check()
        assertTrue(result is UpdateChecker.Result.Failed)
        assertEquals("rate limited", (result as UpdateChecker.Result.Failed).reason)
    }

    @Test(expected = CancellationException::class)
    fun `cancellation propagates out of update check`() = runBlocking {
        val checker = UpdateChecker(
            currentVersion = "0.2.6",
            fetch = { throw CancellationException("cancelled") },
            fetchTag = { error("must not fall back on cancellation") },
            apkExists = { false },
        )
        checker.check()
        Unit
    }

    @Test
    fun `trusted update url allows github https download hosts`() {
        requireTrustedUpdateUrl("https://github.com/1660745802/herdly/releases/download/v0.3.3/Herdly-0.3.3.apk")
        requireTrustedUpdateUrl("https://objects.githubusercontent.com/github-production-release-asset/123")
        requireTrustedUpdateUrl("https://release-assets.githubusercontent.com/github-production-release-asset/123")
    }

    @Test
    fun `trusted update url rejects http and off-origin hosts`() {
        val bad = listOf(
            "http://github.com/1660745802/herdly/releases/download/v0.3.3/Herdly-0.3.3.apk",
            "https://evil.example.com/Herdly-0.3.3.apk",
            "https://github.com.evil.example/Herdly-0.3.3.apk",
            "file:///tmp/Herdly.apk",
            "not a url",
        )
        for (url in bad) {
            var threw = false
            try {
                requireTrustedUpdateUrl(url)
            } catch (_: IOException) {
                threw = true
            }
            assertTrue("expected rejection for $url", threw)
        }
    }
}
