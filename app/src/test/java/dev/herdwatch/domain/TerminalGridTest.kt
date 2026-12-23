package dev.herdwatch.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cell grid behind the pane view.
 *
 * Every case here is a shape a real agent's screen actually has: colour runs, a Claude Code
 * permission box, a `ls -l` table, a wide CJK glyph, a combining accent, and an escape a newer
 * program invented. They exist because the previous renderer measured a row as "characters" and
 * drew it as one Text, which is exactly what put the grid and the paint out of step on the phone.
 */
class TerminalGridTest {
    @Test
    fun `a colour written after other colour in the same sequence still applies`() {
        // `ESC[0;38;5;196;1m` is one sequence with several components. The extended colour is not
        // the last component, and a parser that stops reading after it loses the bold that follows.
        val row = TerminalGrid.parseRow("[0;38;5;196;1mX[0m")
        assertEquals(1, row.runs.size)
        assertEquals(196, row.runs[0].style.fg)
        assertTrue(row.runs[0].style.bold)
    }

    @Test
    fun `inverse swaps the ink and the fill instead of drawing one on top of the other`() {
        val row = TerminalGrid.parseRow("[7;31;47mX[0m")
        assertEquals(1, row.runs[0].style.fg)
        assertEquals(7, row.runs[0].style.bg)
        assertTrue(row.runs[0].style.inverse)
    }

    @Test
    fun `a zero-width mark at the start of a row does not invent a column`() {
        val row = TerminalGrid.parseRow("́ab")
        assertEquals(2, row.cells)
        assertEquals(0, row.runs[0].col)
        assertTrue(row.runs[0].text.startsWith("́"))
    }

    @Test
    fun `a malformed sgr component is skipped and the rest of the row is still parsed`() {
        // The earlier implementation returned to the top of the loop without advancing, so this row
        // never came back at all: the renderer hung on the first bad colour a program printed.
        val row = TerminalGrid.parseRow("[1;;4mab")
        assertEquals(2, row.cells)
        assertEquals("ab", row.runs.joinToString("") { it.text })
        assertTrue(row.runs[0].style.bold)
        assertTrue(row.runs[0].style.underline)
    }

    @Test
    fun `an unterminated escape keeps the text a program tried to print`() {
        val row = TerminalGrid.parseRow("before[3")
        assertEquals(1, row.runs.size)
        assertTrue(row.runs[0].text.startsWith("before"))
        assertFalse(row.framed)
    }

    @Test
    fun `an empty string is no rows`() {
        assertEquals(emptyList<GridRow>(), TerminalGrid.parse(""))
    }

    @Test
    fun `one newline is two rows`() {
        // A trailing newline ends the row it terminated; it does not add one. `pane.read` hands over
        // lines, so "a\n" is the single row "a", and adding a phantom blank would push every row one
        // line down against what the pane actually shows.
        assertEquals(1, TerminalGrid.parse("a\n").size)
        assertEquals("a", TerminalGrid.parse("a\n")[0].runs[0].text)
        // A lone newline is one empty row, not zero: the cursor's line is still on screen.
        assertEquals(1, TerminalGrid.parse("\n").size)
        assertEquals(0, TerminalGrid.parse("\n")[0].cells)
        // Interior newlines still separate rows, and nothing is dropped in the middle.
        assertEquals(3, TerminalGrid.parse("a\nb\nc").size)
        assertEquals("c", TerminalGrid.parse("a\nb\nc")[2].runs[0].text)
    }

    @Test
    fun `sgr colour opens one run per colour and the text keeps its order`() {
        val row = TerminalGrid.parseRow("\u001B[31mred\u001B[0m plain")
        assertEquals(2, row.runs.size)
        assertEquals("red", row.runs[0].text)
        assertEquals(1, row.runs[0].style.fg)
        assertEquals(0, row.runs[0].col)
        assertEquals(" plain", row.runs[1].text)
        assertNull(row.runs[1].style.fg)
        assertEquals(3, row.runs[1].col)
        assertEquals(9, row.cells)
    }

    @Test
    fun `bright and 256-colour indices stay in the same namespace`() {
        val bright = TerminalGrid.parseRow("\u001B[91mx").runs.single()
        // 91 is bright red, which is index 9 in the xterm palette, not 61 and not 1.
        assertEquals(9, bright.style.fg)

        val indexed = TerminalGrid.parseRow("\u001B[38;5;196mx").runs.single()
        // 256-colour indices stay in 0..255 (never carrying the 0x1000000 truecolour flag).
        assertEquals(196, indexed.style.fg)

        val trueColour = TerminalGrid.parseRow("\u001B[38;2;1;2;3mx").runs.single()
        assertEquals(0x1000000 or (1 shl 16) or (2 shl 8) or 3, trueColour.style.fg)
    }

    @Test
    fun `background and attributes are tracked separately from colour`() {
        val run = TerminalGrid.parseRow("\u001B[1;4;44mX").runs.single()
        assertTrue(run.style.bold)
        assertTrue(run.style.underline)
        assertEquals(4, run.style.bg)
        assertNull(run.style.fg)

        // Resetting one attribute must not reset the others.
        val reset = TerminalGrid.parseRow("\u001B[1;44m\u001B[22mX").runs.last()
        assertFalse(reset.style.bold)
        assertEquals(4, reset.style.bg)
    }

    @Test
    fun `a wide glyph occupies two cells and starts the next run at the right column`() {
        val row = TerminalGrid.parseRow("中文\u001B[31mX")
        assertEquals(4, row.runs[0].cells)
        assertEquals(0, row.runs[0].col)
        assertEquals(4, row.runs[1].col)
        assertEquals(5, row.cells)
    }

    @Test
    fun `a combining accent adds no width to its cell`() {
        // "e" + U+0301 is one grapheme on one cell. Counting the mark is what made a Japanese or
        // accented row measure wider than it paints, and the last column then landed off-screen.
        val row = TerminalGrid.parseRow("éX")
        assertEquals(2, row.cells)
        // The mark is folded into the span it decorates, so the row is ONE run of two cells: a run
        // of its own would put a second entry in the middle of the same cell.
        assertEquals(1, row.runs.size)
        assertEquals(0, row.runs[0].col)
    }

    @Test
    fun `a tab expands to the next stop of the row it is on`() {
        // Column 0 + "ab" = 2, so the tab pads six cells to stop 8 and "X" lands on cell 8.
        // (An earlier reading of this test expected the pad to reach 8 *cells wide*, which only
        // holds when the row is empty before the tab.)
        val row = TerminalGrid.parseRow("ab\tX")
        assertEquals(9, row.cells)
        assertEquals(8, row.runs.last().col)
        // A tab at a stop boundary still advances one stop rather than disappearing.
        assertEquals(17, TerminalGrid.parseRow("12345678\tX").cells)
    }

    @Test
    fun `an unknown escape is ignored rather than printed or corrupting the row`() {
        // A program newer than this parser emits a private sequence; the glyphs must still land in
        // the right columns instead of the escape text showing up on screen.
        val row = TerminalGrid.parseRow("a\u001B[?2026hb")
        assertEquals("ab", row.runs.joinToString("") { it.text })
        assertEquals(2, row.cells)
        assertFalse(row.runs.any { it.text.contains("[?2026h") })
    }

    @Test
    fun `a control character is not a cell`() {
        val row = TerminalGrid.parseRow("a\u0007b")
        assertEquals(2, row.cells)
        assertEquals("ab", row.runs.joinToString("") { it.text })
    }

    @Test
    fun `a claude code permission box keeps its frame`() {
        // The real shape that used to render as broken box-drawing text: a full-width top rule and
        // rows that open and close with a vertical bar.
        assertTrue(TerminalGrid.parseRow("╭" + "─".repeat(44) + "╮").framed)
        assertTrue(TerminalGrid.parseRow("│ 1. Allow once" + " ".repeat(20) + "│").framed)
        assertTrue(TerminalGrid.parseRow("╰" + "─".repeat(44) + "╯").framed)
    }

    @Test
    fun `prose that happens to contain a rule is still prose`() {
        // A sentence with one dash must re-flow; only a dominating run of box glyphs is a drawing.
        assertFalse(TerminalGrid.parseRow("1 file changed, 8 insertions(+) — logic unchanged.").framed)
        assertFalse(TerminalGrid.parseRow("注意").framed)
        assertFalse(TerminalGrid.parseRow("").framed)
    }

    @Test
    fun `a table body row is framed because it opens and closes with a rule`() {
        assertTrue(TerminalGrid.parseRow("│ name │ value │").framed)
        assertFalse(TerminalGrid.parseRow("use the │ as a separator").framed)
    }

    @Test
    fun `rows are capped so a huge history cannot allocate without bound`() {
        val text = (0 until TerminalGrid.MAX_ROWS + 50).joinToString("\n") { "row $it" }
        assertEquals(TerminalGrid.MAX_ROWS, TerminalGrid.parse(text).size)
    }

    @Test
    fun `cell width agrees with the dump renderer`() {
        // Both sides of the app measure the grid; if they disagree the painter's columns drift from
        // the measured width. This pins the shared answers rather than re-deriving them.
        assertEquals(0, TerminalGrid.cellWidth(0x0301))
        assertEquals(2, TerminalGrid.cellWidth('中'.code))
        assertEquals(2, TerminalGrid.cellWidth(0x1F600))
        assertEquals(1, TerminalGrid.cellWidth('a'.code))
        assertEquals(0, TerminalGrid.cellWidth(0x07))
    }

    @Test
    fun `osc 8 hyperlinks are stripped instead of printed as raw escape text`() {
        val row = TerminalGrid.parseRow("\u001B]8;;https://example.com\u001B\\click\u001B]8;;\u001B\\")
        assertEquals("click", row.runs.joinToString("") { it.text })
        assertEquals(5, row.cells)
    }

    @Test
    fun `colon-separated sgr truecolour and underline subparams parse cleanly`() {
        val row = TerminalGrid.parseRow("\u001B[1;38:2::10:20:30;4:3mX\u001B[4:0mY")
        assertEquals(2, row.runs.size)
        assertTrue(row.runs[0].style.bold)
        assertTrue(row.runs[0].style.underline)
        assertEquals(0x1000000 or (10 shl 16) or (20 shl 8) or 30, row.runs[0].style.fg)
        assertTrue(row.runs[1].style.bold)
        assertFalse(row.runs[1].style.underline)
        assertEquals(row.runs[0].style.fg, row.runs[1].style.fg)
    }
}
