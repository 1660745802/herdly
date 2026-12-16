package dev.herdwatch.domain

/**
 * A range of terminal cells the reader has marked, and the text it stands for.
 *
 * A terminal selection is anchored in cells, not characters: the grid is a rectangle of fixed-width
 * cells, and where a range begins is a column on a row. Turning it back into text is the step that
 * has to be careful — a wide glyph occupies two cells, so a range that ends in the middle of one
 * must keep the glyph whole rather than cut it in half, because half a character pastes as
 * mojibake and reads as corruption rather than as a crop.
 *
 * Rows are absolute: row 0 is the first row of the snapshot on screen, which is why a selection is
 * republished by the page on every new reading rather than kept inside the renderer.
 *
 * @param anchor the cell the gesture started on.
 * @param focus the cell it has reached. The range is always between the two, whichever way the
 *   finger went, so a selection dragged upwards reads the same as one dragged downwards.
 */
data class GridSelection(val anchor: Pair<Int, Int>, val focus: Pair<Int, Int>) {

    private val startRow get() = minOf(anchor.second, focus.second)
    private val endRow get() = maxOf(anchor.second, focus.second)

    /**
     * The columns selected on [row], as `[from, to)`.
     *
     * A single-row selection runs between the two columns in either direction. A multi-row one takes
     * the anchor's column to the end of its row, every whole row in between, and the beginning of
     * its row up to the focus — the shape every terminal on every desktop gives a drag.
     */
    fun cellsOn(row: Int): List<Pair<Int, Int>> {
        if (row < startRow || row > endRow) return emptyList()
        val anchorCol = anchor.first
        val focusCol = focus.first
        return when {
            startRow == endRow -> listOf(minOf(anchorCol, focusCol) to maxOf(anchorCol, focusCol) + 1)
            row == startRow && anchor.second <= focus.second -> listOf(anchorCol to Int.MAX_VALUE)
            row == endRow && anchor.second <= focus.second -> listOf(0 to focusCol + 1)
            row == startRow && anchor.second > focus.second -> listOf(0 to anchorCol + 1)
            row == endRow && anchor.second > focus.second -> listOf(focusCol to Int.MAX_VALUE)
            else -> listOf(0 to Int.MAX_VALUE)
        }
    }

    /** Whether any cell on [row] is selected, so the caller can skip whole rows cheaply. */
    fun covers(row: Int): Boolean = row in startRow..endRow

    /**
     * The selected text, one line per row, with trailing blanks removed.
     *
     * [rows] must be the grid that was on screen when the selection was made; a row index past its
     * end contributes nothing rather than throwing, because a poll between the gesture and the copy
     * can legitimately shrink the buffer.
     */
    fun text(rows: List<GridRow>): String {
        val out = StringBuilder()
        for (row in startRow..endRow) {
            if (out.isNotEmpty()) out.append('\n')
            val gridRow = rows.getOrNull(row) ?: continue
            for ((from, to) in cellsOn(row)) {
                out.append(cellsText(gridRow, from, to))
            }
        }
        // Trailing spaces on every line are the pane's padding, not the reader's selection.
        return out.lineSequence().joinToString("\n") { it.trimEnd() }.trimEnd('\n')
    }

    private fun cellsText(row: GridRow, from: Int, to: Int): String {
        val sb = StringBuilder()
        for (run in row.runs) {
            val runEnd = run.col + run.cells
            if (runEnd <= from || run.col >= to) continue
            var col = run.col
            var i = 0
            while (i < run.text.length) {
                val cp = run.text.codePointAt(i)
                val width = TerminalGrid.cellWidth(cp)
                // A glyph counts only when it lies wholly inside the range: a half-selected wide
                // glyph would be pasted as one broken character.
                if (col >= from && col + width <= to) sb.appendCodePoint(cp)
                col += width
                i += Character.charCount(cp)
            }
        }
        return sb.toString()
    }
}
