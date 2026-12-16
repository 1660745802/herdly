package dev.herdwatch.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a marked range of a terminal stands for as text.
 *
 * A selection is a rectangle of cells, and the text behind it is not: a CJK glyph is two cells wide,
 * and the pane pads every row out to its own width with blanks. Getting either wrong pastes
 * mojibake or a wall of trailing spaces into whatever the reader is pasting into, so both are
 * pinned here.
 */
class GridSelectionTest {

    private val rows = TerminalGrid.parse(
        listOf(
            "hello world",
            "第二行 mixed",
            "first",
            "second",
        ).joinToString("\n"),
    )

    @Test
    fun `a single-row selection takes the cells between the two points`() {
        val sel = GridSelection(anchor = 0 to 0, focus = 4 to 0)
        assertEquals("hello", sel.text(rows))
    }

    @Test
    fun `a selection dragged backwards reads forwards`() {
        val forwards = GridSelection(anchor = 0 to 0, focus = 4 to 0).text(rows)
        val backwards = GridSelection(anchor = 4 to 0, focus = 0 to 0).text(rows)
        assertEquals(forwards, backwards)
    }

    @Test
    fun `a multi-row selection takes the tail of the first row, whole rows, then the head`() {
        // Row 0 from column 6 to its end, then row 1 from column 0 up to column 5. 第 and 二 each
        // take two cells, so column 5 is the last cell of 二 and all three glyphs are inside.
        val sel = GridSelection(anchor = 6 to 0, focus = 5 to 1)
        assertEquals("world\n第二行", sel.text(rows))
    }

    @Test
    fun `a wide glyph is kept whole or left out, never split`() {
        // Column 1 of row 1 is the second cell of 第, a two-cell glyph. Starting the selection there
        // must not emit half of it.
        val sel = GridSelection(anchor = 1 to 1, focus = 3 to 1)
        assertEquals("二", sel.text(rows))
    }

    @Test
    fun `the pane's padding is not part of the text`() {
        val padded = TerminalGrid.parse("short                    ")
        val sel = GridSelection(anchor = 0 to 0, focus = 23 to 0)
        assertEquals("short", sel.text(padded))
    }

    @Test
    fun `a row past the end of the reading contributes nothing`() {
        val sel = GridSelection(anchor = 0 to 0, focus = 2 to 9)
        val text = sel.text(rows)
        assertTrue("it must not throw and must keep what exists", text.startsWith("hello world"))
    }

    @Test
    fun `covers says which rows the highlight touches`() {
        val sel = GridSelection(anchor = 0 to 1, focus = 0 to 3)
        assertTrue(!sel.covers(0))
        assertTrue(sel.covers(1) && sel.covers(2) && sel.covers(3))
        assertTrue(!sel.covers(4))
    }
}
