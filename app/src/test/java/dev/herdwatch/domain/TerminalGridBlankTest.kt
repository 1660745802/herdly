package dev.herdwatch.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The grid against a pane that is mostly ink-free.
 *
 * The fixture combines blank rows, visible text, and a full-width rule so geometry can be checked
 * without a device. If every row comes back with no runs, the painter has nothing to draw; if rows
 * do have runs, the defect is downstream of the parser.
 */
class TerminalGridBlankTest {
    private val text: String = checkNotNull(
        javaClass.classLoader?.getResourceAsStream("snapshots/pi-pane-blank.txt"),
    ).bufferedReader().use { it.readText() }

    @Test
    fun `the recording is mostly content, not padding`() {
        val rows = TerminalGrid.parse(text)
        assertEquals(text.removeSuffix("\n").split('\n').size, rows.size)
        val inked = rows.count { row -> row.runs.any { it.text.isNotBlank() } }
        assertTrue("a pane read with only $inked inked rows cannot explain a black grid", inked >= 6)
    }

    @Test
    fun `re-flowing to a phone width keeps every inked row inked`() {
        // 40 columns is roughly what a portrait phone shows at the legible font floor. A row that
        // loses its runs in the rewrite is a row the painter draws as background.
        val rows = TerminalGrid.parse(text)
        val reflowed = TerminalGrid.reflow(rows, 40)
        val inked = reflowed.count { row -> row.runs.any { it.text.isNotBlank() } }
        val before = rows.count { row -> row.runs.any { it.text.isNotBlank() } }
        assertTrue("reflow turned $before inked rows into $inked", inked >= before)
        assertTrue(reflowed.all { row -> row.runs.all { it.cells > 0 } })
    }
}
