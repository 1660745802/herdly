package dev.herdwatch.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class PaneHistoryCacheTest {

    @Test
    fun `encrypted entries round-trip on disk and never store plaintext`() {
        val dir = Files.createTempDirectory("pane-history-enc").toFile()
        try {
            val encode: (String) -> String = { "CIPHER:" + it.reversed() }
            val decode: (String) -> String = {
                require(it.startsWith("CIPHER:"))
                it.removePrefix("CIPHER:").reversed()
            }
            val secretLine = "SECRET_TOKEN_XYZ_987654"
            val writer = PaneHistoryCache(dir = dir, encrypt = encode, decrypt = decode)
            writer.put("h1:p1", PaneHistoryCache.Entry("line1\n$secretLine", historyEnded = true, historyLines = 2))

            val files = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".hist") }.toList()
            assertEquals(1, files.size)
            val raw = files.single().readText(Charsets.UTF_8)
            assertTrue(raw.startsWith("enc1\n"))
            assertFalse("plaintext must not appear on disk", raw.contains(secretLine))

            val reader = PaneHistoryCache(dir = dir, encrypt = encode, decrypt = decode)
            val loaded = reader.load("h1:p1")
            assertNotNull(loaded)
            assertEquals("line1\n$secretLine", loaded!!.text)
            assertTrue(loaded.historyEnded)
            assertEquals(2, loaded.historyLines)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `encrypted cache rejects and deletes legacy plaintext file`() {
        val dir = Files.createTempDirectory("pane-history-legacy").toFile()
        try {
            val plainWriter = PaneHistoryCache(dir = dir)
            plainWriter.put("h1:p1", PaneHistoryCache.Entry("legacy plain text", historyLines = 1))
            val filesBefore = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".hist") }.toList()
            assertEquals(1, filesBefore.size)

            val encReader = PaneHistoryCache(dir = dir, encrypt = { it }, decrypt = { it })
            assertNull(encReader.load("h1:p1"))
            assertFalse("legacy plaintext file should be purged", filesBefore.single().exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `character cap bounds minified single-line output`() {
        val cache = PaneHistoryCache(maxLines = 48_000, maxChars = 100)
        val huge = "a".repeat(250)
        cache.put("h1:p1", PaneHistoryCache.Entry(huge))
        val stored = cache.peek("h1:p1")!!
        assertEquals(100, stored.text.length)
    }

    @Test
    fun `removeHost deletes both shell and pane histories for that host only`() {
        val dir = Files.createTempDirectory("pane-history-rm").toFile()
        try {
            val cache = PaneHistoryCache(dir = dir)
            cache.put("h1", PaneHistoryCache.Entry("shell-h1"))
            cache.put("h1:p1", PaneHistoryCache.Entry("pane-h1-1"))
            cache.put("h1:p2", PaneHistoryCache.Entry("pane-h1-2"))
            cache.put("h2", PaneHistoryCache.Entry("shell-h2"))
            cache.put("h2:p1", PaneHistoryCache.Entry("pane-h2-1"))

            cache.removeHost("h1")

            assertNull(cache.load("h1"))
            assertNull(cache.load("h1:p1"))
            assertNull(cache.load("h1:p2"))
            assertEquals("shell-h2", cache.load("h2")?.text)
            assertEquals("pane-h2-1", cache.load("h2:p1")?.text)
        } finally {
            dir.deleteRecursively()
        }
    }
}
