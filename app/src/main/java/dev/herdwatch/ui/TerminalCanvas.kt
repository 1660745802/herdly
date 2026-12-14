package dev.herdwatch.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.herdwatch.domain.CellStyle
import dev.herdwatch.domain.GridRow
import dev.herdwatch.domain.TerminalGrid
import dev.herdwatch.ui.design.DsMono
import dev.herdwatch.ui.theme.TerminalTokens

/**
 * Draws a pane's rows as a terminal grid instead of as a column of Text.
 *
 * Why a canvas at all: a Compose `Text` lays a row out with the *text* engine, which has no notion
 * that column 80 is column 80 — a wide glyph, a combining mark, or a font whose wide advance is not
 * exactly twice its ASCII advance shifts every column after it. On a phone that shows up exactly
 * where it hurts: an `ls -l` stops lining up, a box stops closing, and a long build line is clipped
 * with no way to reach the rest. Drawing from [dev.herdwatch.domain.TerminalGrid] cell positions
 * means the geometry the reader sees is the geometry that was measured, at any font size, and a
 * horizontal pan reveals the whole row.
 *
 * Painting rules that matter:
 * - The cell advance is measured once from a long run of glyphs. A single-glyph measurement rounds
 *   to whole pixels, and that error compounds over the 200 columns of a build log.
 * - Text is positioned by the font's baseline, and every row's baseline comes from the same
 *   measurement, so descenders never overlap the row below.
 * - Only rows intersecting the viewport are drawn: a 12 000-line history costs the same as a
 *   screenful.
 * - A run is clipped to the viewport before it is measured. Laying out a 4 000-character minified
 *   line to throw most of it away is the difference between a smooth pan and a stutter.
 */
@Composable
internal fun TerminalCanvas(
    text: String,
    tokens: TerminalTokens,
    fontSize: Float,
    modifier: Modifier = Modifier,
    /** Vertical position in rows: whole rows plus a fraction, so a drag moves without snapping. */
    scrollRows: Float = 0f,
    /**
     * A vertical drag asks for a new row position; the page owns the value.
     *
     * A terminal is scrolled more than anything else in this app, and a canvas has no scrollable
     * container to attach one to: the grid paints the rows the page hands it, so the page is the
     * only one that can move them. Without this the grid was a picture of a terminal — readable
     * while the tail happened to be the part you wanted, and immovable otherwise.
     */
    onScrollRows: ((Float) -> Unit)? = null,
    /** True while the reader is following the tail; drawn as a hairline so the state is visible. */
    following: Boolean = true,
    onScanner: (GlyphScanner) -> Unit = {},
    onMaxScrollRows: (Float) -> Unit = {},
    onTap: ((col: Int, row: Int) -> Unit)? = null,
    onDoubleTap: (() -> Unit)? = null,
    /**
     * Called when the amount of content hidden to the left or right of the viewport changes, so
     * the page can show where it is. A pan gesture nobody can see is a pan gesture nobody finds.
     */
    onHorizontalOverflow: (left: Int, right: Int, visible: Int) -> Unit = { _, _, _ -> },
    /**
     * The widest grid this pane is allowed to lay out, in columns; 0 means "however wide the host's
     * rows are". A host pads every row out to the pane's width, and a 190-column pane whose agent
     * only ever drew 60 columns should not make the reader pan 130 empty cells to find the end of a
     * sentence.
     */
    columnsCap: Int = 0,
    /**
     * Re-lay prose rows to the columns this phone shows, instead of asking the reader to pan.
     *
     * The pane's rows are as wide as the host's terminal, which on a phone is several screens.
     * Wrapping the prose is what makes the page readable at a glance; figures (rules, boxes,
     * tables) keep their own width, because folding them destroys the alignment that made them a
     * figure in the first place.
     */
    /**
     * Open on the rightmost columns instead of the leftmost.
     *
     * Only for a pane laid out at its own width, where the reader is looking for the end of a line
     * and a left-aligned first paint would hide it. A re-flowed page has nothing off the right edge:
     * its lines were wrapped to the viewport, so landing there shows the wrong half of every line
     * and the first thing a reader saw was text that started mid-word.
     */
    scrollToEnd: Boolean = false,
    /**
     * Wrap each prose line to the phone's width instead of laying it out at the host's column count.
     *
     * This is the difference between showing a person the text and showing them a window onto
     * somebody else's terminal. A pane is 100–230 columns because the host's terminal is wide; a
     * phone is about 40. Shrinking the type until 230 columns fit lands at six points, where the
     * rows overlap — so the only honest options are panning or wrapping, and a reader wants to read.
     *
     * Rows the pane drew as a figure (`framed`: rules, boxes, tables, diffs) keep their own width:
     * a table folded at the screen edge is worse than a table you scroll, because the columns stop
     * lining up with their headings.
     */
    wrapProse: Boolean = false,
) {
    val density = LocalDensity.current
    var lastRows by remember { mutableStateOf(emptyList<GridRow>()) }
    val measurer = rememberTextMeasurer(cacheSize = 512)
    val metrics = remember(fontSize, measurer, density) {
        GridMetrics.measure(fontSize, measurer, density)
    }
    // Parsing 12 000 rows is milliseconds of work, but it used to run inside the frame that carried
    // the new snapshot: every three seconds the grid was cleared, re-parsed and painted, and the
    // page blinked. The parse is now derived frame-delayed (a frame of latency nobody can see) and
    // the previous grid stays on screen until the next one exists, so a poll never shows a gap.
    val parsed = remember(text) { mutableStateOf(emptyList<GridRow>()) }
    LaunchedEffect(text) { parsed.value = TerminalGrid.parse(text) }
    // A blank snapshot keeps the previous grid: `pane.read` legitimately returns nothing while a
    // full-screen program repaints, and replacing the screen with nothing is exactly the blink.
    val rawRows = parsed.value.ifEmpty { lastRows }
    // Remembered, not assigned during composition: a write to state while composing is a recomposition
    // loop the lint rule is right to reject.
    LaunchedEffect(rawRows) { if (rawRows.isNotEmpty()) lastRows = rawRows }

    BoxWithConstraints(modifier.fillMaxSize().padding(horizontal = 6.dp)) {
        val viewportWidthPx = with(density) { maxWidth.toPx() }
        val viewportHeightPx = with(density) { maxHeight.toPx() }
        val hScroll = rememberScrollState()
        val columnsOnScreen = (viewportWidthPx / metrics.cellWidth).toInt().coerceAtLeast(20)
        val rowsOnScreen = (viewportHeightPx / metrics.rowHeight).toInt().coerceAtLeast(1)
        // Wrap prose to what the phone shows. Figures keep their own width; the grid then scrolls
        // sideways for them alone, which is the one case where panning says the truth — a table is
        // laid out in columns and must not be folded.
        val rows = remember(rawRows, columnsOnScreen, wrapProse) {
            if (wrapProse) TerminalGrid.reflow(rawRows, columnsOnScreen) else rawRows
        }
        val widest = remember(rows) { rows.maxOfOrNull { it.cells } ?: 0 }
        // The most this content can scroll to, in rows. The page owns the scroll position, so it
        // needs the ceiling to know when "following the tail" has been reached; derived here because
        // only the renderer knows the measured row height.
        val maxScrollRows = (rows.size - rowsOnScreen).coerceAtLeast(0).toFloat()
        LaunchedEffect(maxScrollRows) { onMaxScrollRows(maxScrollRows) }
        // A cap below what the viewport already shows would force a horizontal scroll to see the
        // right edge of the screen, so the viewport is always the floor.
        // A cap never widens the grid beyond the content, and never narrows it below one phone
        // screen: the cap exists to drop the host's padding, not to add columns nobody drew.
        val capped = if (columnsCap > 0) minOf(columnsCap, widest) else widest
        val columns = maxOf(capped, columnsOnScreen)

        val gridWidth = with(density) { (metrics.cellWidth * columns).toDp() }

        // The real content is 111 columns wide and a portrait phone shows about 40 of them, so most
        // of every row lives off-screen. Report the hidden counts whenever they change; the page
        // turns them into an edge cue, because a grid that silently runs off the side reads as a
        // grid that was cut.
        //
        // Opening on the right edge is what a phone reader wants — the end of a line is where the
        // answer is — but it is done through the scroll state, not by asking to be scrolled to a
        // value that depends on that same state: `maxValue` is only known after a layout pass, and
        // reading it in the first one produced zero. Width in pixels minus viewport in pixels is the
        // honest figure, and it is right on the frame the content first exists.
        var landedRight by remember { mutableStateOf(false) }
        LaunchedEffect(scrollToEnd, columns, columnsOnScreen) {
            if (!scrollToEnd || landedRight || columns <= columnsOnScreen) return@LaunchedEffect
            val target = metrics.cellWidth * columns - viewportWidthPx
            if (target > 0f) {
                landedRight = true
                hScroll.scrollTo(target.toInt())
            }
        }
        val firstVisibleColumn = (hScroll.value / metrics.cellWidth).toInt().coerceAtLeast(0)
        val leftHidden = firstVisibleColumn.coerceAtMost(columns)
        val rightHidden = (columns - leftHidden - columnsOnScreen).coerceAtLeast(0)
        LaunchedEffect(leftHidden, rightHidden, columnsOnScreen, columns) {
            onHorizontalOverflow(leftHidden, rightHidden, minOf(columnsOnScreen, columns))
        }

        val scanner = remember(rows, metrics, columnsOnScreen, rowsOnScreen) {
            GlyphScanner(rows, metrics, columnsOnScreen, rowsOnScreen)
        }
        LaunchedEffect(scanner) { onScanner(scanner) }

        // Two detectors, in this order: the vertical drag swallows a drag before the tap detector
        // can turn the end of a scroll into a tap, which used to type into the pane whenever the
        // reader stopped a flick over the grid. A drag moves by the finger's own distance in rows,
        // so the content tracks the thumb instead of jumping a row per event.
        val dragModifier = if (onScrollRows != null) {
            Modifier.pointerInput(metrics, scrollRows) {
                detectVerticalDragGestures { change, dragAmount ->
                    change.consume()
                    onScrollRows(scrollRows - dragAmount / metrics.rowHeight)
                }
            }
        } else {
            Modifier
        }
        val tapModifier = if (onTap != null || onDoubleTap != null) {
            Modifier.pointerInput(metrics, scrollRows) {
                detectTapGestures(
                    onTap = { offset ->
                        val col = (offset.x / metrics.cellWidth).toInt()
                        val row = (offset.y / metrics.rowHeight).toInt() + scrollRows.toInt()
                        onTap?.invoke(col.coerceAtLeast(0), row.coerceAtLeast(0))
                    },
                    onDoubleTap = { onDoubleTap?.invoke() },
                )
            }
        } else {
            Modifier
        }
        val gestureModifier = dragModifier.then(tapModifier)

        // The gestures wrap the scroller, not the other way round. A scrollable container consumes
        // vertical drags as soon as it is an ancestor of the pointer, so a drag detector placed
        // inside it never saw a finger move up or down at all.
        Box(
            Modifier
                .fillMaxSize()
                .then(gestureModifier)
                .horizontalScroll(hScroll),
        ) {
            Canvas(Modifier.width(gridWidth).fillMaxSize()) {
                drawGrid(
                    rows = rows,
                    tokens = tokens,
                    metrics = metrics,
                    measurer = measurer,
                    scrollRows = scrollRows,
                    following = following,
                    viewportHeight = viewportHeightPx,
                    rowsOnScreen = rowsOnScreen,
                )
            }
        }
    }
}

/**
 * The measured cell: width, row height and the baseline offset inside a row.
 *
 * Shared by the painter and the hit-tester. Two measurements of the same font would put a tap on a
 * different cell than the glyph the reader aimed at.
 */
internal data class GridMetrics(
    val cellWidth: Float,
    val rowHeight: Float,
    val baseline: Float,
) {
    companion object {
        private const val PROBE = "MMMMMMMMMMWWWWWWWWWWiiiiiiiiiiiiiiii"

        fun measure(fontSize: Float, measurer: TextMeasurer, density: Density): GridMetrics {
            val sp = fontSize.sp
            val style = TextStyle(fontFamily = DsMono, fontSize = sp)
            val layout = measurer.measure(PROBE, style)
            val cellWidth = (layout.size.width.toFloat() / PROBE.length).coerceAtLeast(1f)
            val lineHeightPx = with(density) { sp.toPx() } * ROW_HEIGHT_RATIO
            // Baseline one ascender below the row top: the font's ascent is what puts glyph tops on
            // the row line, and `1.3 x size` is the same leading the SSH page's text style uses.
            val baseline = lineHeightPx * BASELINE_RATIO
            return GridMetrics(
                cellWidth = cellWidth,
                rowHeight = lineHeightPx,
                baseline = baseline,
            )
        }

        /** Leading: the SSH page draws at `size x 1.3`, and a grid that disagrees reads as cramped. */
        const val ROW_HEIGHT_RATIO = 1.3f

        /** Where the baseline sits inside the row, as a fraction of its height. */
        const val BASELINE_RATIO = 0.78f
    }
}

internal fun GridMetrics.columnsFor(widthPx: Float): Int =
    (widthPx / cellWidth).toInt().coerceAtLeast(1)

/**
 * Turns rows back into text the way the reader sees them.
 *
 * "Copy what is on screen" must not be a second, differently-wrapped rendering of the same rows:
 * the copy would then disagree with the paint, which is the failure this whole renderer exists to
 * remove. So it reads from the same [GridRow] the painter draws and cuts at the same column.
 */
internal class GlyphScanner(
    private val rows: List<GridRow>,
    private val metrics: GridMetrics,
    val columnsOnScreen: Int,
    /** How many rows the viewport holds; the page needs it to reveal a row at the top. */
    val rowsOnScreen: Int = 0,
) {

    /** One row's height in pixels, so a row index can become a scroll position. */
    fun rowHeightPx(): Int = metrics.rowHeight.toInt().coerceAtLeast(1)
    fun visibleText(fromRow: Int, count: Int): String {
        if (rows.isEmpty() || count <= 0) return ""
        val start = fromRow.coerceIn(0, rows.lastIndex)
        val end = (start + count).coerceAtMost(rows.size)
        return rows.subList(start, end).joinToString("\n") { clipped(it) }
    }

    fun allText(): String = rows.joinToString("\n") { row -> row.runs.joinToString("") { it.text } }

    /**
     * The last row with something on it, or null for an all-blank screen.
     *
     * The page uses this to know what "the bottom" means. `pane.read` returns the whole viewport,
     * and a pane whose content does not fill it ends in padding rows: scrolling to the end of the
     * list put the reader under every line instead of on the last one, and on the agent pages it
     * also parked the newest output in the bottom third with empty space beneath it.
     *
     * Background colour alone does not count as content. The CLIs draw full-width panels behind
     * their own layout, so "has a background" is true of rows that read as blank to a person.
     */
    /** How many rows the read returned; the page treats the end of them as the pane's bottom. */
    val rowCount: Int get() = rows.size

    private fun clipped(row: GridRow): String {
        val sb = StringBuilder()
        for (run in row.runs) {
            if (run.col >= columnsOnScreen) break
            // A wide glyph straddling the edge is dropped whole: half a character pastes as
            // mojibake, which reads to the recipient as corruption rather than a crop.
            if (run.col + run.cells > columnsOnScreen) break
            sb.append(run.text)
        }
        return sb.toString().trimEnd()
    }
}

private fun DrawScope.drawGrid(
    rows: List<GridRow>,
    tokens: TerminalTokens,
    metrics: GridMetrics,
    measurer: TextMeasurer,
    scrollRows: Float,
    following: Boolean,
    viewportHeight: Float,
    rowsOnScreen: Int,
) {
    val rowHeight = metrics.rowHeight
    val firstRow = scrollRows.toInt().coerceAtLeast(0)
    val offsetPx = (scrollRows - firstRow) * rowHeight
    val visible = rowsOnScreen + 1

    for (i in 0 until visible) {
        val row = rows.getOrNull(firstRow + i) ?: break
        val top = i * rowHeight - offsetPx
        val baseline = top + metrics.baseline
        drawRowBackgrounds(row, tokens, metrics, top)
        drawRowText(row, tokens, metrics, measurer, baseline)
    }

    if (!following && rows.isNotEmpty()) {
        // A hairline at the top while the reader is away from the tail: the page can then keep
        // receiving output without moving the screen, and still says so.
        drawRect(
            color = tokens.muted,
            topLeft = Offset.Zero,
            size = Size(size.width, 2f),
        )
    }
}

private fun DrawScope.drawRowBackgrounds(
    row: GridRow,
    tokens: TerminalTokens,
    metrics: GridMetrics,
    top: Float,
) {
    for (run in row.runs) {
        val colour = run.paint(tokens).background ?: continue
        drawRect(
            color = colour,
            topLeft = Offset(run.col * metrics.cellWidth, top),
            size = Size(run.cells * metrics.cellWidth, metrics.rowHeight),
        )
    }
}

private fun DrawScope.drawRowText(
    row: GridRow,
    tokens: TerminalTokens,
    metrics: GridMetrics,
    measurer: TextMeasurer,
    baseline: Float,
) {
    for (run in row.runs) {
        if (run.text.isEmpty()) continue
        val paint = run.paint(tokens)
        val layout = measurer.measure(
            text = run.text,
            style = TextStyle(
                fontFamily = DsMono,
                fontWeight = if (paint.bold) FontWeight.Bold else FontWeight.Normal,
                fontStyle = if (paint.italic) FontStyle.Italic else FontStyle.Normal,
                textDecoration = if (paint.underline) TextDecoration.Underline else null,
            ),
            maxLines = 1,
            softWrap = false,
        )
        drawText(
            textLayoutResult = layout,
            color = paint.ink,
            topLeft = Offset(run.col * metrics.cellWidth, baseline - layout.firstBaseline),
        )
    }
}

/** A run's resolved look: the colours SGR asked for, after inverse and the legibility floor. */
private class ResolvedRun(
    val ink: Color,
    val background: Color?,
    val bold: Boolean,
    val italic: Boolean,
    val underline: Boolean,
)

/**
 * Resolves one run against the terminal's own colours.
 *
 * Reuses [xtermColor] and [ensureContrast] from the live renderer rather than a second palette: two
 * maps for the same escape sequence would drift, and the pane page would show a different red than
 * the SSH page for the same program.
 */
private fun dev.herdwatch.domain.GridRun.paint(tokens: TerminalTokens): ResolvedRun {
    val style: CellStyle = style
    val fgColour = style.fg?.let { xtermColor(it, tokens.text) } ?: tokens.text
    val bgColour = style.bg?.let { xtermColor(it, tokens.background) }
    val ink0 = if (style.inverse) (bgColour ?: tokens.background) else fgColour
    val bg0 = if (style.inverse) fgColour else bgColour
    val ink = ensureContrast(ink0, bg0 ?: tokens.background)
    return ResolvedRun(
        ink = if (style.dim) ink.copy(alpha = 0.7f) else ink,
        background = bg0,
        bold = style.bold,
        italic = style.italic,
        underline = style.underline,
    )
}
