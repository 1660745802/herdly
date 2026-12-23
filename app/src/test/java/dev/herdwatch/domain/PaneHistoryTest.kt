package dev.herdwatch.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaneHistoryTest {
    private fun lines(range: IntRange) = range.joinToString("\n") { "line $it" }

    @Test
    fun `a tail poll keeps the older rows already loaded`() {
        val old = lines(0..5999)
        val tail = lines(3000..5999)
        val merged = PaneHistory.merge(old, tail)
        assertEquals(old, merged)
    }

    @Test
    fun `a tail poll with new output appends it to the loaded history`() {
        val old = lines(0..5999)
        val tail = lines(3005..6004)
        val merged = PaneHistory.merge(old, tail).lines()
        assertEquals(6005, merged.size)
        assertEquals("line 0", merged.first())
        assertEquals("line 6004", merged.last())
    }

    @Test
    fun `a completely new screen does not keep stale history`() {
        val old = lines(0..5999)
        val fresh = "a brand new screen\nsecond row\nthird row"
        assertEquals(fresh, PaneHistory.merge(old, fresh))
    }

    @Test
    fun `a wider history read replaces the narrow window`() {
        val old = lines(3000..5999)
        val wider = lines(0..5999)
        assertEquals(wider, PaneHistory.merge(old, wider))
    }

    @Test
    fun `one shared prompt line is not enough to splice unrelated screens`() {
        val old = "a\nb\n\$\nc\nd"
        val fresh = "x\ny\n\$\nz"
        assertEquals(fresh, PaneHistory.merge(old, fresh))
    }

    @Test
    fun `a blank poll leaves the loaded history alone`() {
        val old = lines(0..5999)
        assertEquals(old, PaneHistory.merge(old, ""))
    }

    @Test
    fun `a longer fresh read sharing only the suffix keeps the old prefix`() {
        val old = "A\nB\nC\nx\ny\nz"
        val fresh = "N1\nN2\nN3\nN4\nN5\nN6\nx\ny\nz"
        val merged = PaneHistory.merge(old, fresh).lines()
        assertEquals(listOf("A", "B", "C"), merged.take(3))
        assertEquals("z", merged.last())
    }

    @Test
    fun `merged history is capped to the newest rows`() {
        val old = lines(0..99)
        val fresh = lines(80..110)
        val merged = PaneHistory.merge(old, fresh, maxLines = 50).lines()
        assertEquals(50, merged.size)
        assertTrue(merged.last() == "line 110")
    }

    @Test
    fun `a wider history read with a repainted header replaces instead of duplicating lines`() {
        val old = (listOf("header-v1") + (10..25).map { "row $it" } + listOf("footer-1", "footer-2", "footer-3"))
            .joinToString("\n")
        val wider = ((0..9).map { "row $it" } + listOf("header-v2") + (10..25).map { "row $it" } + listOf("footer-1", "footer-2", "footer-3"))
            .joinToString("\n")
        val merged = PaneHistory.merge(old, wider).lines()
        assertEquals(wider.lines(), merged)
        assertEquals(1, merged.count { it == "row 15" })
    }
}
