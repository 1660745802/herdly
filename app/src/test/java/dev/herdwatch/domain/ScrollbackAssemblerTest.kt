package dev.herdwatch.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScrollbackAssemblerTest {
    private fun row(n: Int) = "line-$n"

    @Test
    fun `older rows are prepended and overlapping rows are dropped`() {
        // held = distances 9..0 (top to bottom)
        val held = (9 downTo 0).map(::row)
        // visible at offset 5 covers distances 5..14, top to bottom
        val page = (14 downTo 5).map(::row)
        val merged = ScrollbackAssembler.prepend(held, page, offset = 5)!!
        assertEquals((14 downTo 0).map(::row), merged)
    }

    @Test
    fun `a page that already lies inside held changes nothing`() {
        val held = (20 downTo 0).map(::row)
        val page = (14 downTo 5).map(::row)
        assertEquals(held, ScrollbackAssembler.prepend(held, page, offset = 5))
    }

    @Test
    fun `mismatched overlap is rejected when the pane moved`() {
        val held = (9 downTo 0).map(::row)
        val page = listOf(row(114), row(113), row(112), row(111), row(110), "different", "105", "104", "103", "102")
        assertNull(ScrollbackAssembler.prepend(held, page, offset = 5))
    }
}
