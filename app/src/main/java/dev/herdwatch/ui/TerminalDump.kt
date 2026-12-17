package dev.herdwatch.ui

/**
 * Visible cells in one row, ignoring colour escapes.
 *
 * Uses the same width heuristic as the renderer: a wide rune painted with a single advance would
 * otherwise make the grid too narrow and clip the last columns it occupies.
 */
internal fun ansiCells(line: String): Int = terminalCells(stripAnsi(line))

/**
 * Whether a row is a drawing rather than prose: a rule (`─────`, `━━━━`, `████`), a box edge,
 * or a table row. Such a row keeps the pane's own width and pans sideways, never wraps.
 *
 * Two tests, because proportion alone misses half the frames:
 * - Proportion: at least 8 box-drawing cells and at least half of the visible cells being one.
 *   Catches rules and borders; a sentence that happens to contain a dash is still a sentence.
 * - Table shape: the trimmed row opens and closes with a vertical box glyph (`│ name │ value │`).
 *   A table body row is mostly text, so proportion would wrap it and break the columns; prose
 *   with one incidental `│` fails the opens-and-closes check and still re-flows.
 */
internal fun isBoxRule(line: String): Boolean {
    val plain = stripAnsi(line).trim()
    if (plain.isEmpty()) return false
    var box = 0
    var cells = 0
    var verticals = 0
    var index = 0
    while (index < plain.length) {
        val cp = plain.codePointAt(index)
        val width = terminalCellWidth(cp)
        if (width > 0) {
            cells += width
            if (isBoxGlyph(cp)) box += width
            if (isVerticalBoxGlyph(cp)) verticals++
        }
        index += Character.charCount(cp)
    }
    if (box >= BOX_RULE_MIN_CELLS && box * 2 >= cells) return true
    return verticals >= 2 &&
        isVerticalBoxGlyph(plain.codePointAt(0)) &&
        isVerticalBoxGlyph(plain.codePointBefore(plain.length))
}

private const val BOX_RULE_MIN_CELLS = 8

/** Box-drawing and heavy/horizontal bar glyphs a UI or a shell draws rules with. */
private fun isBoxGlyph(cp: Int): Boolean = when (cp) {
    in 0x2500..0x257F -> true          // box drawing
    in 0x2580..0x259F -> true          // block elements (▀▄█) used as bars
    0x2E3A, 0x2E3B -> true             // two/three-em dash
    0x2014, 0x2015 -> true             // em dash / horizontal bar
    else -> false
}

/** Vertical box glyphs a table draws its column separators with: │ ┃ ║ and dashed variants. */
private fun isVerticalBoxGlyph(cp: Int): Boolean = when (cp) {
    0x2502, 0x2503, 0x2551, 0x2506, 0x2507, 0x250A, 0x250B -> true
    else -> false
}

/**
 * Terminal cells in plain text, counting code points (not UTF-16 units) with East-Asian width:
 * CJK/fullwidth/emoji occupy 2 cells, combining marks and zero-width characters 0, everything
 * else 1. Counting UTF-16 units mis-sized every CJK or emoji row and misaligned the grid.
 *
 * A tab advances to the next multiple of 8, the terminal convention. [terminalCellWidth] alone
 * scores it 0 like any control character, but expansion depends on the current column, so it
 * happens here: counting a tab as 0 measured tabbed rows narrower than they paint and left the
 * horizontal pan short of the last columns.
 *
 * Limitation (deliberate): rows are still rendered as one Text each, not as a positioned cell
 * grid, so column alignment ultimately depends on the monospace font painting wide glyphs at
 * exactly twice the ASCII advance. This function makes the measured grid width correct; a full
 * cell-grid renderer is out of scope here.
 */
internal fun terminalCells(text: String): Int {
    var cells = 0
    var index = 0
    while (index < text.length) {
        val cp = text.codePointAt(index)
        cells += if (cp == 0x09) TAB_STOP - cells % TAB_STOP else terminalCellWidth(cp)
        index += Character.charCount(cp)
    }
    return cells
}

private const val TAB_STOP = 8

/**
 * Cell width of one code point. Mirrors the live renderer's heuristic in
 * `dev.herdwatch.term.VtScreen.charWidth` (private there); keep the two in sync, except that
 * the dump additionally sizes BMP dingbats as wide because the monospace font paints them at
 * double advance. A tab is 0 here as a lone code point; [terminalCells] expands it to the next
 * tab stop because the expansion depends on the column, not the glyph.
 */
internal fun terminalCellWidth(cp: Int): Int {
    if (cp == 0 || cp < 0x20 || cp in 0x7F..0x9F) return 0
    if (cp in 0x200B..0x200F || cp == 0x2060 || cp == 0xFEFF) return 0
    if (cp in 0xFE00..0xFE0F || cp in 0x1F3FB..0x1F3FF) return 0
    when (Character.getType(cp)) {
        Character.NON_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt(),
        Character.COMBINING_SPACING_MARK.toInt(),
        -> return 0
    }
    return when (cp) {
        in 0x1100..0x115F -> 2
        in 0x2E80..0x303E -> 2
        in 0x3041..0x33FF -> 2
        in 0x3400..0x4DBF -> 2
        in 0x4E00..0x9FFF -> 2
        in 0xA000..0xA4CF -> 2
        in 0xA960..0xA97F -> 2
        in 0xAC00..0xD7A3 -> 2
        in 0xF900..0xFAFF -> 2
        in 0xFE10..0xFE19 -> 2
        in 0xFE30..0xFE6F -> 2
        in 0xFF00..0xFF60 -> 2
        in 0xFFE0..0xFFE6 -> 2
        in 0x2600..0x27BF -> 2         // BMP dingbats the mono font paints double-width
        in 0x1F300..0x1FAFF -> 2
        in 0x20000..0x3FFFD -> 2
        else -> 1
    }
}

/**
 * Stable identities for a window of terminal lines.
 *
 * [keys] holds one absolute ordinal per line in [lines]; ordinals come from a monotonic counter
 * ([nextOrdinal]) and are never reused, so a line keeps its identity when older lines are
 * prepended or newer ones appended — which is what lets LazyColumn anchor scrolling by content
 * instead of by shifting index.
 */
internal data class LineIndex<T>(
    val lines: List<T>,
    val keys: List<Long>,
    val nextOrdinal: Long,
)

internal fun <T> emptyLineIndex(): LineIndex<T> = LineIndex(emptyList(), emptyList(), 0L)

/**
 * Re-keys [lines] against the previous window, preserving ordinals wherever content overlaps.
 *
 * Two overlap shapes cover every terminal update: appending/scrolling forward (the old window's
 * tail is the new window's head) and prepending history (the old window's head is the new
 * window's tail). The larger overlap wins; unrelated content gets fresh ordinals. Duplicate
 * lines are handled because the match is positional over the whole region, not per-line content.
 */
internal fun <T> advanceLineIndex(previous: LineIndex<T>, lines: List<T>): LineIndex<T> {
    if (lines === previous.lines) return previous
    if (lines == previous.lines) return previous.copy(lines = lines)
    val max = minOf(previous.lines.size, lines.size)
    val oldHash = prefixHash(previous.lines)
    val newHash = prefixHash(lines)
    val powers = LongArray(max + 1)
    powers[0] = 1L
    for (i in 1..max) powers[i] = powers[i - 1] * LINE_HASH_BASE
    // Overlap lengths are found with O(1) rolling-hash comparisons and verified by full equality,
    // so a frame with no overlap does not compare every offset cell by cell (O(n^2) on long
    // scrollbacks). The verification keeps a hash collision from silently aliasing lines.
    // Old tail == new head: append, or the visible window sliding forward over scrollback.
    var head = max
    while (head > 0 && !(
            hashOf(oldHash, powers, previous.lines.size - head, previous.lines.size) ==
                hashOf(newHash, powers, 0, head) &&
                regionEquals(previous.lines, previous.lines.size - head, lines, 0, head)
            )
    ) head--
    // Old head == new tail: older history prepended above the rows already on screen.
    var tail = max
    while (tail > 0 && !(
            hashOf(oldHash, powers, 0, tail) ==
                hashOf(newHash, powers, lines.size - tail, lines.size) &&
                regionEquals(previous.lines, 0, lines, lines.size - tail, tail)
            )
    ) tail--
    var next = previous.nextOrdinal
    val keys = when {
        head >= tail && head > 0 ->
            previous.keys.takeLast(head) + List(lines.size - head) { next++ }
        tail > 0 ->
            List(lines.size - tail) { next++ } + previous.keys.take(tail)
        else -> List(lines.size) { next++ }
    }
    return LineIndex(lines, keys, next)
}

private const val LINE_HASH_BASE = 1_000_003L

private fun <T> prefixHash(lines: List<T>): LongArray {
    val out = LongArray(lines.size + 1)
    for (i in lines.indices) {
        val value = lines[i]?.hashCode() ?: 0
        out[i + 1] = out[i] * LINE_HASH_BASE + (value.toLong() and 0xFFFF_FFFFL) + 1L
    }
    return out
}

private fun hashOf(prefix: LongArray, powers: LongArray, from: Int, to: Int): Long =
    prefix[to] - prefix[from] * powers[to - from]

private fun <T> regionEquals(a: List<T>, aFrom: Int, b: List<T>, bFrom: Int, count: Int): Boolean {
    for (i in 0 until count) {
        if (a[aFrom + i] != b[bFrom + i]) return false
    }
    return true
}

/**
 * Edge trigger for "the reader reached the top": fires once per visit, and only when the content
 * actually scrolls. A level trigger re-requested history on every layout pass while parked at the
 * top, and fired on initial content too short to scroll at all.
 */
internal class TopReachTrigger {
    private var fired = false

    fun update(atTop: Boolean, scrollable: Boolean): Boolean {
        if (!atTop || !scrollable) {
            fired = false
            return false
        }
        if (fired) return false
        fired = true
        return true
    }
}

private const val PROBE_COLUMNS = 40
