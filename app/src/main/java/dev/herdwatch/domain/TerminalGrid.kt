package dev.herdwatch.domain

/**
 * One row of a pane's screen, cut into the cells it actually occupies.
 *
 * A terminal row is a row of cells, not a line of text: a double-width glyph owns two of them, a
 * combining mark owns none, and a break in styling starts a new run. Everything that needs the
 * grid's real geometry goes through here so there is exactly one place that decides what a cell is.
 */
data class GridRow(
    /** Visible width in cells, counting a double-width glyph as two. */
    val cells: Int,
    /** Styled spans in reading order; consecutive cells with the same style are one span. */
    val runs: List<GridRun>,
    /** True when the row is drawing (rule, box, table) and must not be re-flowed as prose. */
    val framed: Boolean,
)

/**
 * A styled span: [text] occupies [cells] cells starting at column [col].
 *
 * [col] is carried rather than accumulated at draw time because the painter needs each span's
 * starting x position, and computing it twice (once for width, once for paint) is how the two
 * disagree.
 */
data class GridRun(
    val col: Int,
    val cells: Int,
    val text: String,
    val style: CellStyle,
)

/** The parts of a cell's look that this grid cares about. */
data class CellStyle(
    val fg: Int?,
    val bg: Int?,
    val bold: Boolean,
    val dim: Boolean,
    val italic: Boolean,
    val underline: Boolean,
    val inverse: Boolean,
) {
    companion object {
        val PLAIN = CellStyle(
            fg = null,
            bg = null,
            bold = false,
            dim = false,
            italic = false,
            underline = false,
            inverse = false,
        )
    }
}

/**
 * Turns rendered pane rows into a cell grid.
 *
 * Input is what the bridge gives us — `pane.read` text, already rendered by the host — so this is
 * a *parser*, not a terminal emulator: it handles SGR colour and attribute runs, and it measures
 * cell widths the same way the terminal does. It deliberately does not interpret cursor movement,
 * erase sequences or scroll regions; those have already happened on the host, and re-running them
 * on a snapshot would be a second, wrong terminal.
 */
object TerminalGrid {
    private const val TAB_STOP = 8

    /** Max rows kept: a screenful is a few hundred; this bounds memory for a 12k-line history. */
    const val MAX_ROWS = 48_000

    fun parse(text: String): List<GridRow> {
        if (text.isEmpty()) return emptyList()
        val rows = ArrayList<GridRow>(64)
        // split() would turn a trailing newline into a phantom empty row: the last row on screen is
        // the one the newline ended, and an extra blank line moves the cursor's row.
        // The newest rows are the ones that matter, so a longer history drops its oldest lines.
        val lines = text.removeSuffix("\n").split('\n')
        for (line in if (lines.size > MAX_ROWS) lines.subList(lines.size - MAX_ROWS, lines.size) else lines) {
            rows += parseRow(line)
        }
        return rows
    }

    fun parseRow(line: String): GridRow {
        if (line.isEmpty()) return GridRow(cells = 0, runs = emptyList(), framed = false)
        val runs = ArrayList<GridRun>(4)
        var col = 0
        var index = 0
        var style = CellStyle.PLAIN
        var spanStart = 0
        val plain = StringBuilder(line.length)

        fun flush(endExclusive: Int) {
            if (endExclusive <= spanStart) return
            val text = plain.substring(spanStart, endExclusive)
            if (text.isEmpty()) return
            val cells = cellSpan(text)
            if (cells <= 0) {
                // A run that occupies no cells (only zero-width marks) still belongs to the span
                // before it; folding it in keeps the painter's column arithmetic exact.
                if (runs.isNotEmpty()) {
                    val last = runs.removeAt(runs.lastIndex)
                    runs += last.copy(text = last.text + text, cells = last.cells + cells)
                }
                return
            }
            runs += GridRun(col = col, cells = cells, text = text, style = style)
            col += cells
        }

        while (index < line.length) {
            val ch = line[index]
            if (ch == '\u001B' && index + 1 < line.length && line[index + 1] == ']') {
                // Skip OSC sequences (e.g. OSC 8 hyperlinks, window titles) cleanly.
                val end = oscEnd(line, index)
                index = if (end < 0) line.length else end
                continue
            }
            if (ch == '\u001B' && index + 1 < line.length && line[index + 1] == '[') {
                val end = sgrEnd(line, index)
                if (end < 0) {
                    // Unterminated escape: the rest of the row is not trustable as styling. Keep it
                    // as plain text so the reader still sees what the program tried to print.
                    plain.append(line, index, line.length)
                    index = line.length
                    continue
                }
                if (line[end] != 'm') {
                    // Only SGR ends with 'm'. `ESC[K`, `ESC[?25l`, `ESC[2J` and friends are not
                    // style changes; passing them through applySgr reset the span to PLAIN and
                    // corrupted every colour after them on the row.
                    index = end + 1
                    continue
                }
                flush(plain.length)
                spanStart = plain.length
                style = applySgr(style, line, index + 2, end)
                index = end + 1
                continue
            }
            val cp = line.codePointAt(index)
            if (cp == 0x09) {
                // The pad width comes from the column the row has reached, not from the span being
                // built, and the padding is a run of its own: folding it into the previous span
                // would rewrite that span's text and quietly change its measured width.
                flush(plain.length)
                spanStart = plain.length
                val pad = TAB_STOP - col % TAB_STOP
                runs += GridRun(col = col, cells = pad, text = " ".repeat(pad), style = style)
                col += pad
            } else if (isControl(cp)) {
                // Drop C0 controls other than the ones handled above: they are not cells.
            } else {
                plain.appendCodePoint(cp)
            }
            index += Character.charCount(cp)
        }
        flush(plain.length)
        return GridRow(
            cells = runs.sumOf { it.cells }.coerceAtLeast(0),
            runs = runs,
            framed = guessFramed(plain.toString()),
        )
    }

    /** Width of [text] in cells, with wide glyphs as two and combining marks as none. */
    fun cellSpan(text: String): Int {
        var cells = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (cp != 0x09) cells += cellWidth(cp)
            i += Character.charCount(cp)
        }
        return cells
    }

    /** True when [row] should pan instead of being re-flowed as prose. */
    fun framed(row: GridRow): Boolean = row.framed

    private fun isControl(cp: Int): Boolean =
        cp == 0 || (cp < 0x20) || cp in 0x7F..0x9F

    /**
     * Whether a row is a drawing rather than prose.
     *
     * Same two tests as the dump renderer used, for the same reason: a rule is mostly box glyphs,
     * and a table row opens and closes with a vertical rule. Proportion alone misses table bodies;
     * mere presence misclassifies a sentence containing one dash.
     */
    private fun guessFramed(plain: String): Boolean {
        val trimmed = plain.trim()
        if (trimmed.isEmpty()) return false
        var box = 0
        var drawn = 0
        for (ch in trimmed) {
            if (ch.isWhitespace()) continue
            drawn++
            if (ch in BOX_GLYPHS) box++
        }
        if (box >= 8 && box * 2 >= drawn) return true
        val opens = trimmed.first() in VERTICAL_GLYPHS
        val closes = trimmed.last() in VERTICAL_GLYPHS
        return opens && closes && drawn >= 3
    }

    private val BOX_GLYPHS: Set<Char> = buildSet {
        addAll("─━═┄┈┉┊┋┌┍┎┏┐┑┒┓└┕┖┗┘┙┚┛├┝┞┟┠┡┢┣┤┥┦┧┨┩┪┫┬┭┮┯┰┱┲┳┴┵┶┷┸┹┺┻┼┽┾┿╀╁╂╃╄╅╆╇╈╉╊╋╭╮╯╰╱╲╳".toList())
        addAll("▀▁▂▃▄▅▆▇█░▒▓".toList())
    }

    private val VERTICAL_GLYPHS: Set<Char> = setOf('│', '┃', '║', '|', '╎', '┆', '┇')

    /** Returns index immediately after an OSC terminator (BEL or ST `ESC \`), or -1 if unterminated. */
    private fun oscEnd(s: String, start: Int): Int {
        var i = start + 2
        while (i < s.length) {
            val c = s[i]
            if (c == '\u0007') return i + 1
            if (c == '\u001B' && i + 1 < s.length && s[i + 1] == '\\') return i + 2
            i++
        }
        return -1
    }

    private fun sgrEnd(s: String, start: Int): Int {
        var i = start + 2
        while (i < s.length) {
            val c = s[i]
            if (c in '@'..'~') return i
            i++
        }
        return -1
    }

    /**
     * Applies one SGR sequence.
     *
     * Only attributes that change how a cell looks are tracked; anything unrecognised is ignored so
     * a newer escape a program emits cannot make the row render in a wrong style. `38/48` extended
     * colours are read (256-colour and truecolour) because agents use them for their UI.
     */
    private fun applySgr(style: CellStyle, s: String, from: Int, to: Int): CellStyle {
        val body = s.substring(from, to)
        if (body.isEmpty()) return CellStyle.PLAIN
        val parts = body.split(';')
        var current = style
        var i = 0
        while (i < parts.size) {
            val raw = parts[i]
            if (':' in raw) {
                current = applyColonSgr(current, raw)
                i++
                continue
            }
            // A component that is not a number is skipped, index and all. `continue` inside this
            // `when` subject used to return to the loop head without advancing `i`, which spun
            // forever on the first malformed sequence a program emitted; the increment is hoisted
            // out of the subject so no branch can forget it.
            val code = raw.toIntOrNull()
            if (code == null) {
                i++
                continue
            }
            when (code) {
                0 -> current = CellStyle.PLAIN
                1 -> current = current.copy(bold = true)
                2 -> current = current.copy(dim = true)
                3 -> current = current.copy(italic = true)
                4 -> current = current.copy(underline = true)
                7 -> current = current.copy(inverse = true)
                22 -> current = current.copy(bold = false, dim = false)
                23 -> current = current.copy(italic = false)
                24 -> current = current.copy(underline = false)
                27 -> current = current.copy(inverse = false)
                in 30..37 -> current = current.copy(fg = code - 30)
                39 -> current = current.copy(fg = null)
                in 40..47 -> current = current.copy(bg = code - 40)
                49 -> current = current.copy(bg = null)
                in 90..97 -> current = current.copy(fg = code - 90 + 8)
                in 100..107 -> current = current.copy(bg = code - 100 + 8)
                38, 48 -> {
                    val (next, colour) = extendedColour(parts, i)
                    if (colour != null) {
                        current = if (code == 38) current.copy(fg = colour) else current.copy(bg = colour)
                    }
                    i = next
                    continue
                }
            }
            i++
        }
        return current
    }

    /** Parses colon-delimited SGR subparameters (`4:3`, `4:0`, `38:5:n`, `38:2::r:g:b`, `48:...`). */
    private fun applyColonSgr(style: CellStyle, token: String): CellStyle {
        val subs = token.split(':')
        val code = subs.firstOrNull()?.toIntOrNull() ?: return style
        return when (code) {
            4 -> {
                val variant = subs.getOrNull(1)?.toIntOrNull() ?: 0
                style.copy(underline = variant > 0)
            }
            38, 48 -> {
                val mode = subs.getOrNull(1)?.toIntOrNull() ?: return style
                val colour = when (mode) {
                    5 -> subs.getOrNull(2)?.toIntOrNull()?.let { it and 0xFF }
                    2 -> {
                        val off = if (subs.size >= 6) 3 else 2
                        val r = subs.getOrNull(off)?.toIntOrNull()
                        val g = subs.getOrNull(off + 1)?.toIntOrNull()
                        val b = subs.getOrNull(off + 2)?.toIntOrNull()
                        if (r != null && g != null && b != null) {
                            0x1000000 or (r.coerceIn(0, 255) shl 16) or
                                (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
                        } else null
                    }
                    else -> null
                } ?: return style
                if (code == 38) style.copy(fg = colour) else style.copy(bg = colour)
            }
            else -> style
        }
    }

    /** Reads `38;5;n` / `38;2;r;g;b`, returning the next part index to read. */
    private fun extendedColour(parts: List<String>, at: Int): Pair<Int, Int?> {
        val mode = parts.getOrNull(at + 1)?.toIntOrNull() ?: return at + 1 to null
        return when (mode) {
            5 -> {
                val n = parts.getOrNull(at + 2)?.toIntOrNull() ?: return at + 1 to null
                // 256-colour palette index lives in 0..255; only 24-bit truecolour sets 0x1000000.
                (at + 3) to (n and 0xFF)
            }
            2 -> {
                val r = parts.getOrNull(at + 2)?.toIntOrNull() ?: return at + 1 to null
                val g = parts.getOrNull(at + 3)?.toIntOrNull() ?: return at + 1 to null
                val b = parts.getOrNull(at + 4)?.toIntOrNull() ?: return at + 1 to null
                (at + 5) to (0x1000000 or (r.coerceIn(0, 255) shl 16) or
                    (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255))
            }
            else -> at + 1 to null
        }
    }

    /** Single source of truth for terminal cell width, shared with [dev.herdwatch.term.VtScreen]. */
    fun cellWidth(cp: Int): Int = dev.herdwatch.term.VtScreen.charWidth(cp)
/**
 * Re-lays prose rows to a width, leaving figures alone.
 *
 * A host writes one row per terminal line, as wide as its pane. On a phone that width is not
 * available, and the two ways to present it are equally bad on their own: showing the row at its
 * own width means the reader drags sideways through every sentence, and shrinking the type until
 * the row fits lands at a size where lines overlap.
 *
 * Wrapping is what a person does with a long line on narrow paper — so prose rows break at their
 * width, and rows the pane drew as a figure (rules, boxes, tables, diffs) are left whole. A table
 * folded at the screen edge is worse than a table you scroll: its columns no longer line up under
 * their headings, and the picture it was drawing is gone.
 */
fun reflow(rows: List<GridRow>, width: Int): List<GridRow> {
    if (width <= 0) return rows
    val out = ArrayList<GridRow>(rows.size + rows.size / 4)
    for (row in rows) {
        if (row.framed || row.cells <= width) {
            out.add(row)
            continue
        }
        // Measure every glyph once. The old implementation rescanned all runs from column zero
        // for every chunk, making a long prose row quadratic in its cell count, and its boundary
        // fallback cut a wide glyph in half when the row was narrower than the glyph.
        val glyphs = ArrayList<Glyph>(row.cells)
        for (run in row.runs) {
            var col = run.col
            var i = 0
            while (i < run.text.length) {
                val cp = run.text.codePointAt(i)
                val chars = Character.charCount(cp)
                val cells = cellWidth(cp)
                val text = run.text.substring(i, i + chars)
                if (cells == 0 && glyphs.isNotEmpty()) {
                    // A zero-width mark belongs to the preceding glyph, even across a style run.
                    val last = glyphs[glyphs.lastIndex]
                    glyphs[glyphs.lastIndex] = last.copy(text = last.text + text)
                } else {
                    glyphs.add(Glyph(col, cells, run.style, text))
                    col += cells
                }
                i += chars
            }
        }
        if (glyphs.isEmpty()) {
            out.add(row)
            continue
        }
        var g = 0
        while (g < glyphs.size) {
            val offset = glyphs[g].col
            val limit = offset + width
            // The first glyph is always taken whole, even when it is wider than the target
            // width (a CJK glyph at width 1). Following glyphs must fit inside this row.
            var end = g + 1
            while (end < glyphs.size && glyphs[end].col + glyphs[end].cells <= limit) end++

            val runs = ArrayList<GridRun>(2)
            var curCol = glyphs[g].col - offset
            var curStyle = glyphs[g].style
            var curCells = 0
            var lastCol = curCol
            val sb = StringBuilder()
            fun flush() {
                if (sb.isEmpty()) return
                runs.add(GridRun(col = curCol, cells = curCells, text = sb.toString(), style = curStyle))
                sb.setLength(0)
                curCells = 0
            }
            for (idx in g until end) {
                val glyph = glyphs[idx]
                if (glyph.style != curStyle) {
                    flush()
                    curCol = glyph.col - offset
                    curStyle = glyph.style
                }
                sb.append(glyph.text)
                curCells += glyph.cells
                lastCol = glyph.col - offset + glyph.cells
            }
            flush()
            out.add(GridRow(cells = lastCol, runs = runs, framed = false))
            g = end
        }
    }
    return out
}

private data class Glyph(val col: Int, val cells: Int, val style: CellStyle, val text: String)
}
