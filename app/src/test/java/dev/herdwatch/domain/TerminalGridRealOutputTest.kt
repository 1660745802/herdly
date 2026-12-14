package dev.herdwatch.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The grid parser against output a real agent actually printed.
 *
 * `pi-pane-visible.ansi` is `herdr pane read <pane> --source visible --format ansi` captured from a
 * live host: 47 lines, 111 columns at the widest, truecolour background padding, CJK prose, fenced
 * tool results, and a full-width rule. Synthetic rows cover the SGR grammar; this file is about the
 * shape a real TUI arrives in, which is what the phone has to lay out.
 */
class TerminalGridRealOutputTest {
    private val text: String = checkNotNull(
        javaClass.classLoader?.getResourceAsStream("snapshots/pi-pane-visible.ansi"),
    ).bufferedReader().use { it.readText() }

    @Test
    fun `every line the host sent becomes exactly one row`() {
        val expected = text.removeSuffix("\n").split('\n').size
        assertEquals(expected, TerminalGrid.parse(text).size)
    }

    @Test
    fun `no row comes back wider than the widest thing the host printed`() {
        // 111 columns is the recording's maximum. A row wider than that means a wide glyph was
        // counted as one cell, which is what pushes the grid out of alignment for CJK prose.
        val widest = TerminalGrid.parse(text).maxOfOrNull { it.cells } ?: 0
        assertTrue("widest row was $widest cells", widest <= 112)
        assertTrue("widest row was $widest cells", widest >= 100)
    }

    @Test
    fun `truecolour backgrounds survive as extended colours, not as palette indexes`() {
        // The host pads with `ESC[48;2;r;g;b m`; dropping that leaves the pane's own dark theme
        // showing through, which on a phone reads as a blank line where the agent printed one.
        val styled = TerminalGrid.parse(text)
            .flatMap { it.runs }
            .mapNotNull { it.style.bg }
            .filter { it and 0x1000000 != 0 }
        assertTrue("no extended background colours were parsed", styled.isNotEmpty())
        assertEquals(setOf(styled.first()), styled.distinct().drop(1).toSet().ifEmpty { setOf(styled.first()) })
    }

    @Test
    fun `the full width rule the agent draws is recognised as a frame`() {
        // Framed rows are the ones that must keep their original width instead of being re-wrapped.
        // A 111-cell rule of box-drawing characters is the clearest possible instance.
        val rules = TerminalGrid.parse(text).filter { row ->
            row.cells >= 100 && row.runs.all { run -> run.text.all { glyph -> glyph in BOX } }
        }
        assertTrue("no full-width rule row was found", rules.isNotEmpty())
        assertTrue("the rule row was not framed", rules.any { it.framed })
    }

    @Test
    fun `CJK prose costs two cells per glyph`() {
        val cjk = TerminalGrid.parse(text)
            .flatMap { it.runs }
            .first { run -> run.text.any { it.code in 0x4E00..0x9FFF } }
        val glyphs = cjk.text.count { it.code in 0x4E00..0x9FFF }
        assertTrue("expected a run with CJK", glyphs > 0)
        // The run's cells must be at least the double-width sum for its CJK part.
        assertTrue(cjk.cells >= glyphs * 2)
    }

    @Test
    fun `parsing the same recording twice gives the same rows`() {
        // Repainting the pane must never reflow it.
        assertEquals(TerminalGrid.parse(text), TerminalGrid.parse(text))
    }

    private companion object {
        val BOX = ('─'..'╿').toSet() + ('▀'..'▟').toSet()
    }
}
