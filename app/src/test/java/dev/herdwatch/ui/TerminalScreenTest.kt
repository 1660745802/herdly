package dev.herdwatch.ui

import androidx.compose.ui.graphics.Color
import dev.herdwatch.term.VtRun
import dev.herdwatch.term.VtSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalScreenTest {
    @Test
    fun `terminal focus row includes leading scrollback`() {
        val snapshot = VtSnapshot(
            cols = 80,
            rows = 24,
            revision = 1,
            cursorRow = 7,
            cursorCol = 0,
            cursorVisible = true,
            lines = emptyList(),
            scrollbackCount = 120,
            alternateScreen = false,
            applicationCursorKeys = false,
        )
        assertEquals(127, terminalFocusRow(snapshot, fullScreen = false))
        assertEquals(0, terminalFocusRow(snapshot, fullScreen = true))
    }

    @Test
    fun `arrow keys follow application cursor mode`() {
        "ABCD".forEach { final ->
            assertEquals("\u001b[$final", arrowKeySequence(final, applicationCursorKeys = false))
            assertEquals("\u001bO$final", arrowKeySequence(final, applicationCursorKeys = true))
        }
    }

    @Test
    fun `bracketed paste wraps every payload only when enabled`() {
        assertEquals("one line", bracketedPastePayload("one line", bracketedPaste = false))
        assertEquals("\u001b[200~one line\u001b[201~", bracketedPastePayload("one line", bracketedPaste = true))
        // Untrusted clipboard text containing ESC[201~ must not break out of bracketed paste.
        val malicious = "safe\u001b[201~rm -rf /\r"
        assertEquals(
            "\u001b[200~saferm -rf /\r\u001b[201~",
            bracketedPastePayload(malicious, bracketedPaste = true),
        )
    }

    @Test
    fun `ctrl and alt latches support non-letter control chars and ctrl arrows`() {
        assertEquals("\u0003", applyTerminalModifiers("c", ctrl = true, alt = false))
        assertEquals("\u001B", applyTerminalModifiers("[", ctrl = true, alt = false))
        assertEquals("\u001C", applyTerminalModifiers("\\", ctrl = true, alt = false))
        assertEquals("\u001D", applyTerminalModifiers("]", ctrl = true, alt = false))
        assertEquals("\u0000", applyTerminalModifiers(" ", ctrl = true, alt = false))
        assertEquals("\u001B[1;5C", applyTerminalModifiers("\u001B[C", ctrl = true, alt = false))
        assertEquals("\u001B[1;5D", applyTerminalModifiers("\u001BOD", ctrl = true, alt = false))
        assertEquals("\u001Bb", applyTerminalModifiers("b", ctrl = false, alt = true))
    }

    @Test
    fun `alternate screen scroll keeps bottom cursor visible above soft keyboard`() {
        // 35-row vim screen shrunk to 14 visible rows when IME opens -> maxScroll = 21.
        // Cursor on row 34 (vim :wq line) must scroll to row 21 so row 34 is visible.
        assertEquals(21f, alternateScreenScrollRow(cursorRow = 34, viewportRows = 14, maxScrollRows = 21f))
        // Cursor near top (row 2) keeps top visible at 0.
        assertEquals(0f, alternateScreenScrollRow(cursorRow = 2, viewportRows = 14, maxScrollRows = 21f))
    }

    @Test
    fun `inverse swaps explicit and default terminal colors`() {
        val defaultText = Color(0xFFEEEEEE)
        val defaultBackground = Color(0xFF111111)
        val explicit = run(fg = 1, bg = 4, inverse = true).spanStyle(defaultText, defaultBackground)
        // Inverse swaps the roles; the legibility floor may then lift the ink, so the invariant is
        // the swap (and that the pair stays readable), not the exact RGB the program asked for.
        assertEquals(xtermColor(1, defaultText), explicit.background)
        assertTrue(contrastRatio(explicit.color, explicit.background) >= 1.5f)

        val defaults = run(inverse = true).spanStyle(defaultText, defaultBackground)
        assertEquals(defaultText, defaults.background)
        assertTrue(contrastRatio(defaults.color, defaults.background) >= 1.5f)

        val normal = run(fg = 1, bg = 4).spanStyle(defaultText, defaultBackground)
        assertEquals(xtermColor(4, defaultBackground), normal.background)
        assertTrue(contrastRatio(normal.color, normal.background) >= 1.5f)
    }

    @Test
    fun `truecolor is rendered exactly`() {
        val packed = 0x01000000 or 0x123456
        val style = run(fg = packed).spanStyle(Color.White, Color.Black)
        assertEquals(Color(0xFF123456), style.color)
    }

    @Test
    fun `256-colour parsed by TerminalGrid renders as xterm palette rather than dark truecolour`() {
        // Regression: TerminalGrid previously OR'd 0x1000000 onto 256-colour indices, causing index
        // 196 (bright red #FF0000) to render as truecolour RGB(0, 0, 196) (dark blue).
        val fg = dev.herdwatch.domain.TerminalGrid.parseRow("\u001B[38;5;196mX").runs.single().style.fg
        assertEquals(196, fg)
        assertEquals(Color(0xFFFF0000), xtermColor(fg!!, Color.White))
    }

    private fun run(
        fg: Int? = null,
        bg: Int? = null,
        inverse: Boolean = false,
    ) = VtRun(
        text = "x",
        fg = fg,
        bg = bg,
        bold = false,
        dim = false,
        italic = false,
        underline = false,
        inverse = inverse,
    )

    @Test
    fun searchMarksEveryHitOnTheLineItSearches() {
        val line = dev.herdwatch.term.VtLine(listOf(dev.herdwatch.term.VtRun("dev@devbox", null, null, false, false, false, false, false)))
        val marked = line.annotated(Color.White, Color.Black, query = "@dev", strong = true, mark = Color.Red)
        // The mark is translucent, the program's own background is opaque: only the mark moves.
        val backgrounds = marked.spanStyles.filter { it.item.background.alpha in 0.01f..0.99f }
        assertEquals(1, backgrounds.size)
        assertEquals("@dev", marked.text.substring(backgrounds.single().start, backgrounds.single().end))
    }

    @Test
    fun searchIsCaseInsensitiveAndFindsRepeats() {
        val line = dev.herdwatch.term.VtLine(listOf(dev.herdwatch.term.VtRun("Abc abc", null, null, false, false, false, false, false)))
        val marked = line.annotated(Color.White, Color.Black, query = "abc", mark = Color.Red)
        assertEquals(2, marked.spanStyles.count { it.item.background.alpha in 0.01f..0.99f })
    }

    @Test
    fun rowMatchCellsMapsAsciiAndWideGlyphsToExactColumns() {
        val row = dev.herdwatch.domain.TerminalGrid.parseRow("中文foo bar FOO")
        // "中文" occupies cols 0..3 (2 cells each), "foo" is cols 4..6, " bar " is 7..11, "FOO" is 12..14.
        assertEquals(listOf(4..6, 12..14), rowMatchCells(row, "foo"))
        assertEquals(listOf(0..3), rowMatchCells(row, "中文"))
    }
}
