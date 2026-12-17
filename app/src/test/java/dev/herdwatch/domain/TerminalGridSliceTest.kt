package dev.herdwatch.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wrapping a row must not lose the characters it cut into.
 *
 * The width a row is measured with and the width the slicer walks it with have to be the same
 * function. They were not: the slicer counted code units and called every astral glyph one cell,
 * while the measurement counted code points and called the same glyph two. A line of emoji or a
 * mathematical symbol therefore occupied fewer columns than it was measured to, the wrap came out
 * shorter than the row, and the tail of each continuation line went missing — the reader saw the
 * line start one character in, with no way to tell that a character had ever been there.
 */
class TerminalGridSliceTest {

    @Test
    fun `a wrapped row keeps every one of its characters`() {
        val line = "0123456789abcde😀fghijklmnopqrstuvwxyz"
        val rows = TerminalGrid.reflow(TerminalGrid.parse(line), 12)
        val joined = rows.joinToString("") { row -> row.runs.joinToString("") { it.text } }
        assertEquals(line.replace(" ", ""), joined.replace(" ", ""))
    }

    @Test
    fun `an astral glyph is measured and sliced as two cells`() {
        // One astral glyph plus eight letters is ten cells, so a ten-cell wrap fits on one row.
        val line = "😀abcdefgh"
        assertEquals(10, TerminalGrid.cellSpan(line))
        assertEquals(1, TerminalGrid.reflow(TerminalGrid.parse(line), 10).size)
    }

    @Test
    fun `no continuation row starts mid-glyph`() {
        val line = "😀".repeat(20)
        val rows = TerminalGrid.reflow(TerminalGrid.parse(line), 7)
        for (row in rows) {
            for (run in row.runs) {
                assertTrue(
                    "a run may not begin with a low surrogate: ${run.text}",
                    run.text.isEmpty() || !Character.isLowSurrogate(run.text[0]),
                )
            }
        }
    }

    @Test
    fun `a wide glyph at width one is kept whole`() {
        val rows = TerminalGrid.reflow(TerminalGrid.parse("中A"), 1)
        val joined = rows.joinToString("") { row -> row.runs.joinToString("") { it.text } }
        assertEquals("中A", joined)
        assertTrue(rows.all { row -> row.runs.isNotEmpty() })
    }

    @Test
    fun `a narrow line is left whole`() {
        val rows = TerminalGrid.reflow(TerminalGrid.parse("short line"), 40)
        assertEquals(1, rows.size)
        assertEquals("short line", rows[0].runs.joinToString("") { it.text })
    }
}
